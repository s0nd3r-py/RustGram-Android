#!/usr/bin/env python3
"""CI-only JVM regression of production ghost/read and send-confirmation boundaries.

Run in Actions with Python 3 and JDK 17:
    python3 Tools/tests/ghost_read_on_send.py

This compiles unchanged production ReadTask, markDialogAsRead* overloads,
isDialogReadBlocked, markAllTopicsAsRead, completeReadTask overloads,
checkReadTasks and the messageReceivedByServer branch.
The read-on-send identity field (when present), MessageObject ephemeral/topic
classification, peer IDs, forum type constants, BitwiseUtils, and loaded topic
counter updates also come directly from production.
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

Album P1 regression: send-album-duplicate and send-album-ghost-toggle execute the
production receiver with processMessageIDUpdate's seven-argument payload (null
message, grouped ID zero), backed by a real tracked outgoing fixture message.
After incoming ID 16 arrives, an album callback for the same accepted ID 15 must
not advance the boundary, consume unread state, or repeat local/RPC effects.
Each case checks the original object and a copied carrier resolved via tracking;
the toggle case enables ghost mode only after the first confirmation. A fresh
JVM/fixture is used for each carrier variant. The original message-only/album-only
identity comparison should fail until confirmation deduplication retains aliases.
Album RED/GREEN is unrun; parent CI owns its execution.

Forum expectations: normal-forum and normal-mono retain topic-specific RPCs;
passive-forum/passive-mono must leave unread state untouched under ghost mode.
topics-normal requires two exact topic storage/RPC boundaries; topics-ghost and
topics-override reject direct storage mutations; topics-race enables ghost mode
after load completion and before the UI callback. Without the bulk-read gates,
the rejection cases issue direct storage updates/reset even if read RPCs stop.
These added scenarios have no executed RED/GREEN evidence yet. Storage adapters
observe calls; SQLite and Android callback reachability remain outside this test.
Accepted forum/mono regressions (both families use the same independent inputs):
  send-*-loaded: loaded top 18 supplements stale dialog top 12; counters clear
    synchronously and RPCs use {first:18, second:18, stored-only:14}.
  send-*-unloaded: dialog top 18 freezes the inbox without a topics cache; outgoing
    topic plus delayed storage topics use {first:18, second:12, stored-only:14}.
  send-*-race: incoming 19 arrives after acceptance, before the storage callback;
    it stays unread with dialog/topic/mention counts 1 and every RPC <= 18.
  send-*-album: same/copy album confirmation after incoming 19 repeats no read,
    topic lookup or notification, preserving counters and snapshot boundary.
  send-*-scheduled / send-*-ack: loaded state, inbox and storage admission remain
    untouched. Forum keys are 7/8/9; mono peer keys exceed signed 32-bit range,
    include negative channel/chat IDs and differ from the TL_forumTopic.id values.
Early forum rejection should fail positive cases; a fresh callback snapshot or
absolute counter reset should fail race cases. These new cases are CI-unrun.
The storage lookup response is independently scripted, without reproducing its
topics/messages_topics SQL. This fixture tests the actual MC consumer and the
actual loaded-topic counter setter, not SQLite selection/persistence. Parent
storage verification and Android callback reachability remain PENDING.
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
    "send-ephemeral-id", "send-ephemeral-bot",
    "normal-forum", "passive-forum", "passive-mono",
    "topics-normal", "topics-ghost", "topics-override", "topics-race",
    "send-album-duplicate", "send-album-ghost-toggle",
    "send-forum-loaded", "send-mono-loaded",
    "send-forum-unloaded", "send-mono-unloaded",
    "send-forum-race", "send-mono-race",
    "send-forum-album", "send-mono-album",
    "send-forum-scheduled", "send-mono-scheduled",
    "send-forum-ack", "send-mono-ack",
)


def production(source):
    task = java_block(source, r"^    private static (?:final )?class ReadTask\b")
    declarations = re.finditer(
        r"^    (?:public|private|protected) (?:static )?(?:void|boolean|int) "
        r"(?:markDialogAsRead\w*|isDialogReadBlocked|markAllTopicsAsRead|completeReadTask|checkReadTasks)\([^{};]*?\)\s*(?=\{)",
        source, re.M,
    )
    methods = [java_block(source, "^" + re.escape(match[0])) for match in declarations]
    if not methods:
        raise AssertionError("Production read boundary was not found")
    identity_fields = re.findall(
        r"^    private final Map<TLRPC\.Message, (?:String|java\.util\.Set<String>)> readOnSendMessages\s*=[^;]+;",
        source, re.M,
    )
    if len(identity_fields) > 1:
        raise AssertionError("Duplicate production read-on-send identity field")
    event = java_block(source, r"if \(id == NotificationCenter.messageReceivedByServer\)")
    return task + "\n" + "\n".join(identity_fields + methods) + "\n" + """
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
    message_source = SOURCE.with_name("MessageObject.java").read_text(encoding="utf-8")
    constants = []
    for name in ("MESSAGE_ID_RESERVED_BITS_MASK", "MESSAGE_ID_EPHEMERAL_BITS_MASK"):
        matches = re.findall(r"^    private static final int " + name + r"\s*=[^;]+;",
                             message_source, re.M)
        if len(matches) != 1:
            raise AssertionError(f"Expected one production ephemeral constant: {name}")
        constants.extend(matches)
    ephemeral = [java_block(message_source, rf"^    public static boolean {name}\(")
                 for name in ("isEphemeral", "isEphemeralMessageId")]
    marker = "/* @PRODUCTION_EPHEMERAL_CLASSIFICATION@ */"
    if fixture.count(marker) != 1:
        raise AssertionError("Missing/duplicate ephemeral fixture marker")
    fixture = fixture.replace(marker, "\n".join(constants + ephemeral))
    topic_methods = [
        r"^    public static long getTopicId\(int currentAccount, TLRPC\.Message message, int sureIsForumTypeFlags\)",
        r"^    private static long getTopicId\(int currentAccount, TLRPC\.Message message, boolean sureIsForum, boolean sureIsMonoForum\)",
        r"^    public static long getMonoForumTopicId\(",
        r"^    public static long getSavedDialogId\(",
    ]
    replacements = {
        "/* @PRODUCTION_TOPIC_ID@ */": "\n".join(java_block(message_source, pattern) for pattern in topic_methods),
        "/* @PRODUCTION_PEER_DIALOG_ID@ */": java_block(
            SOURCE.with_name("DialogObject.java").read_text(encoding="utf-8"),
            r"^    public static long getPeerDialogId\(TLRPC\.Peer peer\)",
        ),
        "/* @PRODUCTION_TOPIC_COUNTER_UPDATE@ */": java_block(
            SOURCE.with_name("TopicsController.java").read_text(encoding="utf-8"),
            r"^    public void updateMaxReadId\(",
        ),
    }
    storage_source = SOURCE.with_name("MessagesStorage.java").read_text(encoding="utf-8")
    forum_constants = []
    for name in ("FORUM_TYPE_CHAT", "FORUM_TYPE_DIRECT", "FORUM_TYPE_BOT"):
        matches = re.findall(r"^    public static final int " + name + r"\s*=[^;]+;", storage_source, re.M)
        if len(matches) != 1:
            raise AssertionError(f"Expected one production forum type: {name}")
        forum_constants.extend(matches)
    replacements["/* @PRODUCTION_FORUM_TYPES@ */"] = "\n".join(forum_constants)
    user_source = SOURCE.with_name("UserObject.java").read_text(encoding="utf-8")
    anonymous = re.findall(r"^    public static final long ANONYMOUS\s*=[^;]+;", user_source, re.M)
    if len(anonymous) != 1:
        raise AssertionError("Expected one production anonymous saved peer ID")
    replacements["/* @PRODUCTION_ANONYMOUS_ID@ */"] = anonymous[0]
    for marker, body in replacements.items():
        if fixture.count(marker) != 1:
            raise AssertionError(f"Missing/duplicate fixture marker: {marker}")
        fixture = fixture.replace(marker, body)
    with tempfile.TemporaryDirectory(prefix="rustgram-ghost-read-") as directory:
        root = Path(directory)
        write(root, "GhostReadOnSendTest.java", fixture)
        write(root, "me/vkryl/core/BitwiseUtils.java", (
            ROOT / "TMessagesProj/src/main/java/me/vkryl/core/BitwiseUtils.java"
        ).read_text(encoding="utf-8"))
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
            variants = ("same", "copy") if case in (
                "send-album-duplicate", "send-album-ghost-toggle",
                "send-forum-album", "send-mono-album",
            ) else ("same",)
            for variant in variants:
                label = f"{case} ({variant} carrier)" if len(variants) > 1 else case
                print(f"ghost read scenario: {label}", flush=True)
                result = subprocess.run(
                    ["java", "-ea", "-cp", str(classes), "GhostReadOnSendTest", case, variant],
                    cwd=ROOT, timeout=30,
                )
                if result.returncode:
                    failed.append(label)
        if failed:
            raise SystemExit("FAILED ghost read scenarios: " + ", ".join(failed))
        print(f"PASS: {len(CASES)} production ghost/read scenarios", flush=True)
        print("LIMIT: SQLite topic selection/persistence and Android callback reachability "
              "are not executed by this JVM fixture", flush=True)


if __name__ == "__main__":
    main()
