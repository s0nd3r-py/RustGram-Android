#!/usr/bin/env python3
"""Differential host test for the Java DialogFilter rules and Rust batch evaluator."""
from pathlib import Path
import re
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[3]
SOURCE = ROOT / "rustgram-core/src/dialog_rules_stage.rs"
CONTROLLER = ROOT / "TMessagesProj/src/main/java/org/telegram/messenger/MessagesController.java"
JAVA = Path(__file__).with_name("DialogRulesJavaReferenceTest.java")
CANONICAL_JAVA = Path(__file__).with_name("DialogRulesCanonicalTest.java")
RUST_DIR = ROOT / "rustgram-core"

controller = CONTROLLER.read_text()
rust = SOURCE.read_text()
assert "DIALOG_FILTER_FLAG_CONTACTS = 0x00000001" in controller
assert "DIALOG_FILTER_FLAG_NON_CONTACTS = 0x00000002" in controller
assert "DIALOG_FILTER_FLAG_GROUPS = 0x00000004" in controller
assert "DIALOG_FILTER_FLAG_CHANNELS = 0x00000008" in controller
assert "DIALOG_FILTER_FLAG_BOTS = 0x00000010" in controller
assert "DIALOG_FILTER_FLAG_EXCLUDE_MUTED = 0x00000020" in controller
assert "DIALOG_FILTER_FLAG_EXCLUDE_READ = 0x00000040" in controller
assert "DIALOG_FILTER_FLAG_EXCLUDE_ARCHIVED = 0x00000080" in controller
legacy_never = rust.find("never_show.contains")
legacy_always = rust.find("always_show.contains")
if legacy_never >= 0 or legacy_always >= 0:
    assert legacy_never >= 0 and legacy_always >= 0
    assert legacy_never < legacy_always
else:
    # The optimized implementation keeps the never/always precedence in
    # includes_dialog while dispatching membership through one helper.
    never_call = rust.index("contains_exception(&filter.never_show")
    always_call = rust.index("contains_exception(&filter.always_show")
    assert never_call < always_call
    assert "binary_search" in rust
assert "filter_count > input.len().checked_sub(filters_offset)? / FILTER_HEADER_BYTES" in rust
assert "let mut offset = HEADER_BYTES;" in rust
assert "input, output, eligible.size(), filters.size()" in controller
assert controller.count("filter.includesDialog(getAccountInstance(), dialogId, dialog, kept)") == 2
assert controller.count("boolean kept = filterHidesRead(filter) && isKeptInUnreadList(dialog, dialogId);") == 2
assert re.search(r"\(filter.flags & DIALOG_FILTER_FLAG_EXCLUDE_READ\) != 0\s*"
                 r"\? filter.includesDialog\(getAccountInstance\(\), dialogId, dialog, kept\)\s*"
                 r": !isNewsOnlyDialog\(dialogId\) && output.get", controller)
assert controller.count("RustDialogRules.nativeEvaluate(") == 1
assert "sortDialogArrayViaRust(allDialogs, true)" in controller
assert "sortDialogArrayViaRust(allDialogs, false)" in controller
assert "sortTopics(long chatId, boolean notify)" in (ROOT / "TMessagesProj/src/main/java/org/telegram/messenger/TopicsController.java").read_text()


def method(signature):
    start = controller.index(signature)
    body = controller.index("{", start)
    depth = 1
    end = body + 1
    while depth:
        depth += (controller[end] == "{") - (controller[end] == "}")
        end += 1
    return controller[start:end]


# Compile the current canonical predicates, rather than duplicate the new
# retained-read/forum rules in the snapshot-compatible Rust reference.
canonical = CANONICAL_JAVA.read_text().replace("// __UNREAD__", method(
    "public boolean isDialogUnreadForList(TLRPC.Dialog d)"))
canonical = canonical.replace("// __FILTER__", method(
    "private static boolean isReadForFilter(MessagesController messagesController, TLRPC.Dialog d)") + "\n" + method(
    "public boolean includesDialog(AccountInstance accountInstance, long dialogId, TLRPC.Dialog d, boolean ignoreRead)"))
constants = re.findall(r"public static (?:final )?int DIALOG_FILTER_FLAG_\w+\s*=\s*[^;]+;", controller)
assert len(constants) >= 8
canonical = canonical.replace("// __CONSTANTS__", "\n".join(constants))

with tempfile.TemporaryDirectory(prefix="rustgram-stage3-") as tmp:
    tmp = Path(tmp)
    java_classes = tmp / "classes"
    java_classes.mkdir()
    rust_out = subprocess.run(
        ["cargo", "test", "dialog_rules_stage", "--lib", "--no-default-features", "--", "--nocapture"],
        cwd=RUST_DIR, check=True, text=True, capture_output=True,
    ).stdout
    subprocess.run(["javac", "-d", str(java_classes), str(JAVA)], check=True)
    java_out = subprocess.run(["java", "-ea", "-cp", str(java_classes), "DialogRulesJavaReferenceTest"], check=True, text=True, capture_output=True).stdout
    canonical_source = tmp / CANONICAL_JAVA.name
    canonical_source.write_text(canonical)
    subprocess.run(["javac", "-d", str(java_classes), str(canonical_source)], check=True)
    subprocess.run(["java", "-ea", "-cp", str(java_classes), "DialogRulesCanonicalTest"], check=True)

rust_mask = re.search(r"STAGE3_MASK=([01]+)", rust_out)
java_mask = re.search(r"STAGE3_MASK=([01]+)", java_out)
assert rust_mask and java_mask, (rust_out, java_out)
assert rust_mask.group(1) == java_mask.group(1), "Rust mask differs from Java reference"
assert len(rust_mask.group(1)) == 2048 * 7
print(f"Stage 3 dialog rules differential passed: {2048} flag combinations x 7 rows; Rust/Java mask length {len(rust_mask.group(1))}")
