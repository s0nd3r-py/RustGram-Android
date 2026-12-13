#!/usr/bin/env python3
"""CI-only host regression for the production dispatcher's identity boundary.

Compiles the exact lifecycle/vault/cache methods, Java IdentityStorageQueue,
request/queue adapters, update entry points and remap gate with synthetic services.
The Java fixture substitutes TL/primary-SQLite work but extracts the production
edit, user/chat cache and FTS writer calls. Native isolation/failures are covered by
vault::identity_tests and storage::persistence_tests in the locked Rust suite.
No accounts, Android device, network, or existing database files are used.
Requires a CI-provided Kotlin compiler (KOTLINC or --kotlinc) and JDK 17.
"""
import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
FIXTURES = Path(__file__).with_suffix("")
DISPATCHER = ROOT / "TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustEventDispatcher.kt"
MESSENGER = ROOT / "TMessagesProj/src/main/java/org/telegram/messenger"


def production_region(source, name):
    begin = f"// BEGIN {name}"
    end = f"// END {name}"
    if source.count(begin) != 1 or source.count(end) != 1:
        raise ValueError(f"Expected one production region: {name}")
    return source.split(begin, 1)[1].split(end, 1)[0]


def java_block(source, start):
    first = source.index("{", start)
    depth = 0
    for token in re.finditer(r'"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|//[^\n]*|/\*[\s\S]*?\*/|[{}]', source[first:]):
        if token.group() == "{":
            depth += 1
        elif token.group() == "}":
            depth -= 1
            if depth == 0:
                return source[start:first + token.end()]
    raise ValueError("Unterminated production Java block")


def java_method(source, name):
    declarations = list(re.finditer(r'(?m)^    (?:public|private|protected)[^\n]*\b' + re.escape(name) + r'\([^\n]*\)\s*(?:throws [^{]+)?\{', source))
    if not declarations:
        raise ValueError(f"Missing production method: {name}")
    return "\n".join(java_block(source, match.start()) for match in declarations)


def writer_call(source, name):
    matches = list(re.finditer(r'me\.s0nd3r\.rustgram\.core\.RustEventDispatcher\.' + name + r'\([\s\S]*?\);', source))
    if len(matches) != 1 or "storageGeneration" not in matches[0].group():
        raise ValueError(f"Expected one generation-bearing production writer: {name}")
    return matches[0].group()


def java_sources(temp):
    storage = (MESSENGER / "MessagesStorage.java").read_text(encoding="utf-8")
    controller = (MESSENGER / "MessagesController.java").read_text(encoding="utf-8")
    remap_start = controller.index("        if (updates instanceof TLRPC.TL_updates || updates instanceof TLRPC.TL_updatesCombined)", controller.index("private void processUpdatesForGeneration("))
    remap = java_block(controller, remap_start)
    edit_start = controller.index("                    if (!oldText.equals(newText)")
    edit = java_block(controller, edit_start)
    admin_start = controller.index("            RequestDelegate requestDelegate =", controller.index("public void setUserAdminRole("))
    admin_success = controller.index("                if (error == null)", admin_start)
    # Keep the production delegate initializer and success branch; Android error
    # presentation is outside this synthetic successful-response regression.
    admin_delegate = controller[admin_start:admin_success] + java_block(controller, admin_success) + "\n});\n"
    capture = "final long storageGeneration = me.s0nd3r.rustgram.core.RustEventDispatcher.captureStorageGeneration(currentAccount);\n"
    # Only the primary SQL/TL work is adapted. These entry/queue/callback methods,
    # remap branch and generation-bearing writer expressions are production text.
    bodies = {
        "MessagesStorage": production_region(storage, "STORAGE QUEUE IDENTITY") + "\n" +
            java_method(storage, "postStorageStageTask") + "\n" +
            java_method(storage, "putUsersAndChats") + "\n" + java_method(storage, "cleanup") + "\n" + """
        void putUsersInternal(java.util.List<TLRPC.User> users) {
        """ + capture + """
            if (users == null) return;
            for (TLRPC.User user : users) {
                FixtureBuffer data = new FixtureBuffer(user.bytes);
                int statusExpires = 777;
        """ + writer_call(storage, "cacheUserBuffer") + """
                data.reuse();
            }
        }
        void putChatsInternal(java.util.List<TLRPC.Chat> chats) {
        """ + capture + """
            if (chats == null) return;
            for (TLRPC.Chat chat : chats) {
                FixtureBuffer data = new FixtureBuffer(chat.bytes);
        """ + writer_call(storage, "cacheChatBuffer") + """
                data.reuse();
            }
        }
        void putMessage(TLRPC.Message message) {
        """ + capture + "int messageId = message.id;\n" + writer_call(storage, "indexMessageFts") + "\n}\n",
        "MessagesController": production_region(controller, "UPDATE CALLBACK IDENTITY") + "\n" +
            java_method(controller, "processUpdates") + "\n" + java_method(controller, "processUpdateArray") + "\n" +
            java_method(controller, "deleteReactionsFromMessage") + "\n" + """
        int adminRequest(Runnable onSuccess) {
            long chatId = 42;
            TLObject req = new TLObject();
        """ + admin_delegate + """
            return getConnectionsManager().sendRequest(req, requestDelegate);
        }
        private void processUpdatesForGeneration(TLRPC.Updates updates, boolean fromQueue, long storageGeneration) {
        """ + remap + """
            processUpdateArray(updates.updates, updates.users, updates.chats, false, 0);
        }
        private boolean processUpdateArrayForGeneration(java.util.ArrayList<TLRPC.Update> updates,
                java.util.ArrayList<TLRPC.User> usersArr, java.util.ArrayList<TLRPC.Chat> chatsArr,
                boolean fromGetDifference, int date, long storageGeneration) {
            for (TLRPC.Update update : updates) {
                if (update instanceof TL_update.TL_updateMessageID) continue;
                TLRPC.Message message = update.message;
                String oldText = "before";
                String newText = message.message;
        """ + edit + """
                getMessagesStorage().getStorageQueue().postRunnable(() -> getMessagesStorage().putMessage(message));
            }
            getMessagesStorage().putUsersAndChats(usersArr, chatsArr, true, true);
            return true;
        }
        """,
    }
    sources = []
    for name, body in bodies.items():
        template = (FIXTURES / f"{name}.java.in").read_text(encoding="utf-8")
        if template.count("// PRODUCTION") != 1:
            raise ValueError(f"Missing fixture insertion point: {name}")
        path = temp / f"{name}.java"
        path.write_text(template.replace("// PRODUCTION", body), encoding="utf-8")
        sources.append(path)
    return sources + sorted(FIXTURES.glob("*.java"))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--kotlinc", default=os.environ.get("KOTLINC") or shutil.which("kotlinc"))
    args = parser.parse_args()
    if not args.kotlinc:
        parser.error("Provide the CI Kotlin compiler with KOTLINC or --kotlinc")
    source = DISPATCHER.read_text(encoding="utf-8")
    regions = "\n".join(production_region(source, name) for name in (
        "ACCOUNT STORAGE IDENTITY", "VAULT IDENTITY", "STORAGE FLUSH",
        "CACHE IDENTITY WRITES", "CACHE IDENTITY ACCESS", "COLD START IDENTITY",
        "DIRECT CACHE IDENTITY",
    ))
    with tempfile.TemporaryDirectory(prefix="rustgram-vault-identity-") as scratch:
        temp = Path(scratch)
        production = temp / "Dispatcher.kt"
        production.write_text("""package me.s0nd3r.rustgram.core
import android.util.LruCache
import org.telegram.messenger.UserConfig
import org.telegram.messenger.FileLog
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
object RustEventDispatcher {
    private val initialized = AtomicBoolean(true)
    private fun ensureInitialized() = true
""" + regions + "\n}\n", encoding="utf-8")
        jar = temp / "vault-identity.jar"
        subprocess.run([args.kotlinc, "-jvm-target", "17", str(production),
                        *map(str, sorted(FIXTURES.glob("*.kt"))),
                        "-include-runtime", "-d", str(jar)], check=True)
        subprocess.run(["java", "-ea", "-jar", str(jar)], check=True)
        classes = temp / "classes"
        classes.mkdir()
        subprocess.run(["javac", "--release", "17", "-cp", str(jar), "-d", str(classes),
                        *map(str, java_sources(temp))], check=True)
        subprocess.run(["java", "-ea", "-cp", os.pathsep.join((str(classes), str(jar))),
                        "org.telegram.messenger.QueueIdentityTest"], check=True)


if __name__ == "__main__":
    main()
