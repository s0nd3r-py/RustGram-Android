#!/usr/bin/env python3
"""CI-only JVM regression of production ghost/read and send-confirmation boundaries.

Run in Actions with Python 3 and JDK 17:
    python3 Tools/tests/ghost_read_on_send.py

This compiles unchanged production ReadTask, markDialogAsRead* overloads,
completeReadTask overloads, checkReadTasks and the messageReceivedByServer branch.
The existing game_send_replay extractor ignores braces in Java literals/comments.
No source-spelling assertion substitutes for executing those production bodies.

Storage, queues, notification delivery, TL carriers and transport are host fakes.
The independent inbox ledger applies the emitted read boundary to synthetic
incoming messages. Assertions cover RPC kind/scope, local unread, queue barriers,
duplicate callbacks and unchanged account/dialog/settings/pending-send sentinels.
SendMessagesHelper/SecretChatHelper callbacks themselves are NOT executed here;
CI Android/emulator acceptance must additionally establish their reachability.
No account, credential, Android runtime, JNI or network access occurs.

Baseline RED: run these new test files against production source from
cee371d28c971578e41d5905b29a7db856242cc4. Expected behavioral failures include
passive-global (local unread cleared) and send-private (no read RPC).
Compilation/setup failures are not RED evidence. Each scenario gets a fresh JVM.
"""

from pathlib import Path
import re
import subprocess
import tempfile

from game_send_replay import java_block


ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "TMessagesProj/src/main/java/org/telegram/messenger/MessagesController.java"
FIXTURE = Path(__file__).with_suffix("") / "GhostReadOnSendTest.java"
CASES = (
    "normal-private", "normal-group", "normal-channel", "normal-secret",
    "normal-thread", "normal-mono", "normal-delayed",
    "passive-global", "passive-now", "passive-override", "vanilla",
    "send-private", "send-group", "send-channel", "send-secret",
    "send-media", "send-notification-reply", "send-override", "send-vanilla",
    "send-tracked", "send-retry", "send-known-incoming",
    "send-failed", "send-ack", "send-scheduled", "send-incoming",
    "send-service", "send-untracked", "send-duplicate", "send-race",
    "send-accounts",
)


def production(source):
    task = java_block(source, r"^    private static (?:final )?class ReadTask\b")
    declarations = re.finditer(
        r"^    (?:public|private|protected) (?:static )?(?:void|boolean|int) "
        r"(?:markDialogAsRead\w*|completeReadTask|checkReadTasks)\([^{};]*?\)\s*(?=\{)",
        source, re.M,
    )
    methods = [java_block(source, "^" + re.escape(match[0])) for match in declarations]
    if not methods:
        raise AssertionError("Production read boundary was not found")
    event = java_block(source, r"if \(id == NotificationCenter.messageReceivedByServer\)")
    return task + "\n" + "\n".join(methods) + "\n" + """
    public void didReceivedNotification(int id, int account, Object... args) {
    """ + event + "\n    }\n"


def write(root, name, text):
    path = root / name
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")


def main():
    source = SOURCE.read_text(encoding="utf-8")
    fixture = FIXTURE.read_text(encoding="utf-8")
    marker = "/* @PRODUCTION_READ_BOUNDARY@ */"
    if fixture.count(marker) != 1:
        raise AssertionError("Missing/duplicate production fixture marker")
    fixture = fixture.replace(marker, production(source))
    secret_source = SOURCE.with_name("SecretChatHelper.java").read_text(encoding="utf-8")
    fixture = fixture.replace("/* @PRODUCTION_SECRET_VISIBILITY@ */", "\n".join(
        java_block(secret_source, rf"^    public static boolean {name}\(")
        for name in ("isSecretVisibleMessage", "isSecretInvisibleMessage")
    ))
    with tempfile.TemporaryDirectory(prefix="rustgram-ghost-read-") as directory:
        root = Path(directory)
        write(root, "GhostReadOnSendTest.java", fixture)
        write(root, "uz/unnarsx/cherrygram/core/configs/CherrygramPrivacyConfig.java", """
package uz.unnarsx.cherrygram.core.configs;
public final class CherrygramPrivacyConfig {
    public static final CherrygramPrivacyConfig INSTANCE = new CherrygramPrivacyConfig();
    public boolean dontRead, dontType = true, dontOnline = true;
    public boolean getGhostDontReadMessages() { return dontRead; }
    public boolean isGhostModeEnabled() { return dontRead || dontType || dontOnline; }
}
""")
        write(root, "me/s0nd3r/rustgram/features/RustControlCenterConfig.java", """
package me.s0nd3r.rustgram.features;
public final class RustControlCenterConfig {
    public static boolean vanilla;
    public static final java.util.Set<Long> hidden = new java.util.HashSet<>();
    public static boolean isVanillaMode() { return vanilla; }
    public static Override getChatOverride(long did) { return new Override(did); }
    public static final class Override {
        private final long did;
        Override(long did) { this.did = did; }
        public boolean getDontRead() { return hidden.contains(did); }
    }
}
""")
        classes = root / "classes"
        classes.mkdir()
        subprocess.run(
            ["javac", "--release", "17", "-encoding", "UTF-8", "-d", str(classes),
             *map(str, sorted(root.rglob("*.java")))],
            cwd=ROOT, check=True, timeout=120,
        )
        failed = []
        for case in CASES:
            print(f"ghost read scenario: {case}", flush=True)
            result = subprocess.run(
                ["java", "-ea", "-cp", str(classes), "GhostReadOnSendTest", case],
                cwd=ROOT, timeout=30,
            )
            if result.returncode:
                failed.append(case)
        if failed:
            raise SystemExit("FAILED ghost read scenarios: " + ", ".join(failed))
        print(f"PASS: {len(CASES)} production ghost/read scenarios", flush=True)


if __name__ == "__main__":
    main()
