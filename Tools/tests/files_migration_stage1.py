#!/usr/bin/env python3
"""Host regression test for FilesMigrationService's dependency-free mover."""

from pathlib import Path
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[2]
SERVICE = ROOT / "TMessagesProj/src/main/java/org/telegram/messenger/FilesMigrationService.java"
MARKER = "/** Pure Java tree-move logic kept alongside the Android service for host tests. */"

FIXTURE = r'''package org.telegram.messenger;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

public final class FileMigrationStage1HostTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        Path source = root.resolve("source");
        Path target = root.resolve("target");
        Files.createDirectories(source.resolve("nested"));
        Files.writeString(source.resolve("a.txt"), "first");
        Files.writeString(source.resolve("nested/b.txt"), "second");
        boolean[] markedSuccessful = { false };
        int[] reportedMoves = { 0 };
        FileMigrationStage1.Listener listener = new FileMigrationStage1.Listener() {
            public void onFileMoved() { reportedMoves[0]++; }
            public void onError(Exception error) { }
        };

        FileMigrationStage1.Result failed = FileMigrationStage1.migrate(source.toFile(), target.toFile(), listener,
                (from, to) -> {
                    if (from.getFileName().toString().equals("b.txt")) {
                        throw new IOException("injected move failure");
                    }
                    Files.move(from, to);
                    if (Files.exists(from) || !Files.exists(to)) throw new IOException("move not confirmed");
                }, () -> markedSuccessful[0] = true);
        check(!failed.successful, "failed move was reported successful");
        check(failed.movedFiles == 1 && reportedMoves[0] == 1, "failed item counted as moved");
        check(!markedSuccessful[0], "success marker set after partial failure");
        check(Files.exists(source.resolve("nested/b.txt")), "failed source file was lost");
        check(Files.readString(target.resolve("a.txt")).equals("first"), "successful partial move missing");
        check(Files.exists(source), "source root removed after partial failure");
        check(Files.exists(source.resolve("nested")), "source subdirectory removed after partial failure");

        FileMigrationStage1.Result retried = FileMigrationStage1.migrate(source.toFile(), target.toFile(), listener,
                Files::move, () -> markedSuccessful[0] = true);
        check(retried.successful, "retry did not complete");
        check(retried.movedFiles == 1, "retry did not move only remaining file");
        check(markedSuccessful[0], "successful retry did not set success marker");
        check(!Files.exists(source), "source tree remains after successful retry");
        check(Files.readString(target.resolve("nested/b.txt")).equals("second"), "retried data missing");
        check(Files.readString(target.resolve("a.txt")).equals("first"), "already moved data changed");

        Path conflictSource = root.resolve("conflict-source");
        Path conflictTarget = root.resolve("conflict-target");
        Files.createDirectories(conflictSource);
        Files.createDirectories(conflictTarget);
        Files.writeString(conflictSource.resolve("same.txt"), "source");
        Files.writeString(conflictTarget.resolve("same.txt"), "target");
        boolean[] conflictSuccess = { false };
        FileMigrationStage1.Result conflict = FileMigrationStage1.migrate(conflictSource.toFile(), conflictTarget.toFile(), listener,
                Files::move, () -> conflictSuccess[0] = true);
        check(!conflict.successful && !conflictSuccess[0], "name conflict marked successful");
        check(Files.readString(conflictSource.resolve("same.txt")).equals("source"), "conflict deleted source");
        check(Files.readString(conflictTarget.resolve("same.txt")).equals("target"), "conflict overwrote target");
    }
}
'''


def main() -> None:
    service = SERVICE.read_text(encoding="utf-8")
    helper_at = service.find(MARKER)
    if helper_at < 0:
        raise AssertionError("production migration helper marker not found")
    helper = service[helper_at + len(MARKER):]
    imports = """package org.telegram.messenger;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
"""
    if "path.toFile().delete()" in service or "private void moveDirectory" in service:
        raise AssertionError("unsafe unconditional delete/move helper remains")
    with tempfile.TemporaryDirectory(prefix="files-migration-stage1-") as tmp:
        temp = Path(tmp)
        generated = temp / "FileMigrationStage1.java"
        fixture = temp / "FileMigrationStage1HostTest.java"
        classes = temp / "classes"
        classes.mkdir()
        generated.write_text(imports + helper, encoding="utf-8")
        fixture.write_text(FIXTURE, encoding="utf-8")
        subprocess.run(["javac", "-encoding", "UTF-8", "-d", str(classes), str(generated), str(fixture)], check=True)
        subprocess.run(["java", "-cp", str(classes), "org.telegram.messenger.FileMigrationStage1HostTest", str(temp)], check=True)
    print("FilesMigrationService host migration regressions passed")


if __name__ == "__main__":
    main()
