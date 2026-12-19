"""CI-only recovery regression with production selection, install and SQL ownership.

Run: python3 Tools/tests/database_recovery.py
Requires the locked dependency cache, JDK 17, Linux and the host Rust toolchain.
Reuses the real SQLite JNI builder; all DBs are disposable synthetic fixtures.
Android services and POSIX calls have host adapters. Message tests extract all
four production transaction boundaries, substituting only two SQL writes for
TL serialization/controller work. They do not cover the full Android method.
Recovery executes the real reset/clear, params reload and auxiliary-open methods;
host UI/controller adapters expose the persisted and reloaded state separately.
Explicit child termination tests process interruption, not power-loss durability.
"""

from pathlib import Path
import re
import subprocess
import tempfile

from native_buffer_ownership import JAVA, build


FIXTURES = Path(__file__).with_suffix("")


def block(source, start):
    first = source.index("{", start)
    depth = 0
    tokens = re.finditer(r'"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|//[^\n]*|/\*[\s\S]*?\*/|[{}]', source[first:])
    for token in tokens:
        if token.group() == "{":
            depth += 1
        elif token.group() == "}":
            depth -= 1
            if depth == 0:
                return source[start:first + token.end()]
    raise AssertionError("unterminated production Java block")


def method(source, name, *, all_overloads=False):
    declarations = list(re.finditer(r'(?m)^    (?:public|private|protected|static)[^\n]*\b' + re.escape(name) + r'\([^\n]*\)\s*(?:throws [^{]+)?\{', source))
    if not declarations:
        raise AssertionError(f"missing production method {name}")
    return "\n".join(block(source, declaration.start()) for declaration in
                     (declarations if all_overloads else declarations[:1]))


def write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")
    return path


def extracted_sources(root):
    messenger = JAVA / "org/telegram/messenger"
    storage = (messenger / "MessagesStorage.java").read_text(encoding="utf-8")
    migration = (messenger / "DatabaseMigrationHelper.java").read_text(encoding="utf-8")
    version = re.search(r'\bLAST_DB_VERSION\s*=\s*(\d+)\s*;', storage).group(1)
    tables_start = storage.index("public final static String[] DATABASE_TABLES")
    tables = storage[tables_start:storage.index(";", tables_start) + 1]
    recovery_start = migration.index("    public static boolean recoverDatabase(")
    imports = """
        import java.io.*;
        import java.util.*;
        import android.system.Os;
        import android.system.OsConstants;
        import org.telegram.SQLite.*;
    """
    sources = [write(root / "extracted/org/telegram/messenger/DatabaseMigrationHelper.java",
                     "package org.telegram.messenger;\n" + imports +
                     "public class DatabaseMigrationHelper {\n" + migration[recovery_start:])]
    body = method(storage, "putMessagesInternal")
    boundaries = [block(body, m.start()) for m in re.finditer(r'if \(withTransaction\)\s*\{', body)]
    if len(boundaries) != 8:
        raise AssertionError("review harness: expected four owned BEGIN/COMMIT paths")
    caught = re.search(r'\n        } catch \(Exception e\) \{', body)
    catch_block = block(body, caught.start() + len("\n        } "))
    finally_start = body.index("\n        } finally {", caught.start())
    finally_block = block(body, finally_start + len("\n        } "))
    owner = block(finally_block, finally_block.index("if (databaseInTransaction)"))
    handoff = ""
    match = re.search(r'if \(transactionException != null\)', finally_block)
    if match:
        handoff = block(finally_block, match.start())
    batches = []
    for branch in range(4):
        batches.append(f"public void runBatch{branch}(boolean withTransaction, boolean fail) throws Exception {{\n" + """
            boolean databaseInTransaction = false;
            final SQLiteDatabase transactionDatabase = database;
            Exception transactionException = null;
            try {
        """ + boundaries[branch * 2] + """
                writeBatchRow(1);
                writeBatchRow(fail ? 2 : 3);
        """ + boundaries[branch * 2 + 1] + "\n} " + catch_block +
                       " finally {\n" + owner + "\n" + handoff + "\n}\n}")
    storage_parts = [method(storage, name, all_overloads=name == "recoverDatabase") for name in (
        "createTables", "createFirstHoles", "recoverDatabase", "openDatabaseAfterRecovery",
        "clearDatabaseValues", "reset", "openAuxiliaryStorage", "reloadDatabaseParams",
        "stepMessageStatement", "executeMessageStatement")]
    sources.append(write(root / "extracted/org/telegram/messenger/MessagesStorage.java",
                         "package org.telegram.messenger;\n" + imports +
                         "public class MessagesStorage extends RecoveryStorageFixture {\n" +
                         f"public static final int LAST_DB_VERSION = {version};\n" + tables + "\n" +
                         "\n".join(storage_parts + batches) + "\n}"))
    dialog = (messenger / "DialogObject.java").read_text(encoding="utf-8")
    sources.append(write(root / "extracted/org/telegram/messenger/DialogObject.java",
                         "package org.telegram.messenger; public class DialogObject {\n" +
                         method(dialog, "isEncryptedDialog") + "\n}"))
    media = (messenger / "MediaDataController.java").read_text(encoding="utf-8")
    count = re.search(r'\bMEDIA_TYPES_COUNT\s*=\s*(\d+)\s*;', media).group(1)
    sources.append(write(root / "extracted/org/telegram/messenger/MediaDataController.java",
                         "package org.telegram.messenger; public class MediaDataController {" +
                         f"public static final int MEDIA_TYPES_COUNT = {count};" +
                         "public void loadAttachMenuBots(boolean first, boolean second) {}" + "}"))
    return sources


def invoke(root, classes, library, case, *, expected=0):
    result = subprocess.run([
        "java", "-Xcheck:jni", f"-XX:ErrorFile={root}/hs_err_pid%p.log", "-cp", str(classes),
        "org.telegram.messenger.DatabaseRecoveryTest", str(library), case, str(root), str(FIXTURES)
    ], timeout=60, check=False)
    if result.returncode != expected:
        raise AssertionError(f"{case}: expected child exit {expected}, got {result.returncode}")


def main():
    with tempfile.TemporaryDirectory(prefix="rustgram-database-recovery-") as temp:
        root = Path(temp)
        sources = extracted_sources(root) + list(FIXTURES.rglob("*.java"))
        sources.append(Path(__file__).with_name("native_buffer_ownership") / "NativeBufferOwnershipTest.java")
        classes, library = build(root, sources)
        for case in ("sync-path-type", "fresh-schema", "recover", "params-reopen", "corrupt-cache", "version", "missing-params",
                     "corrupt-source", "outer-install-failure", "outer-reopen-failure",
                     "invalid-stage", "invalid-stage-version", "invalid-stage-schema", "checkpoint-busy", "backup-copy-false", "backup-short-copy",
                     "restore-copy-false", "restore-short-copy"):
            invoke(root, classes, library, case)
        for branch in range(4):
            for case in ("failure", "success", "unowned", "nested", "busy-write", "busy-commit"):
                invoke(root, classes, library, f"batch-{branch}-{case}")
        invoke(root, classes, library, "protocol-trace")
        events = (root / "protocol-trace/events.txt").read_text().splitlines()
        if not events:
            raise AssertionError("production protocol emitted no POSIX boundaries")
        for index, event in enumerate(events):
            print(f"Interrupt production install at {index}: {event}", flush=True)
            invoke(root, classes, library, f"crash-{index}", expected=86)
            invoke(root, classes, library, f"resume-{index}")
        invoke(root, classes, library, "restore-trace")
        events = (root / "restore-trace/events.txt").read_text().splitlines()
        for index, event in enumerate(events):
            print(f"Interrupt production restore at {index}: {event}", flush=True)
            invoke(root, classes, library, f"restore-crash-{index}", expected=86)
            invoke(root, classes, library, f"restore-resume-{index}")
    print("Production recovery and message transaction regressions passed.")


if __name__ == "__main__":
    main()
