"""CI-only, deterministic JVM regression for SS-06; requires Python 3 and JDK 17.

Run from the repository root: python3 Tools/tests/game_send_replay.py
For baseline RED in CI: add --send-source-ref 1bc5a48a
That option selects only the old sendGame method; replay/codecs use the current tree.

The complete production sendGame method and loadPendingTasks case 3 are compiled
without rewriting their bodies. Relevant TL model classes, their dispatchers,
and SerializedData's byte codec also come from production. NativeByteBuffer is
a host adapter over that codec, with no JNI. Storage, transport, RNG, unrelated
TL variants and Android services are fakes. No network or account access occurs.

Queue barriers model insertion/removal separately from allocation/callbacks.
These tests establish replay identity for a persisted task, not successful SQL,
commit/power-loss durability, ART behavior or real server deduplication.
"""

import argparse
from pathlib import Path
import re
import subprocess
import tempfile


REPO = Path(__file__).resolve().parents[2]
JAVA = REPO / "TMessagesProj/src/main/java"
TGNET = JAVA / "org/telegram/tgnet"
FIXTURE = Path(__file__).with_suffix("") / "GameSendReplayTest.java"
SEND_PATH = "TMessagesProj/src/main/java/org/telegram/messenger/SendMessagesHelper.java"
JAVA_LITERALS = re.compile(r'//[^\n]*|/\*.*?\*/|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'', re.S)


def java_block(source, declaration):
    """Extract one complete declaration, preserving its production bytes."""
    matches = list(re.finditer(declaration, source, re.M))
    if len(matches) != 1:
        raise AssertionError(f"Expected one production declaration: {declaration}")
    start = matches[0].start()
    masked = JAVA_LITERALS.sub(lambda match: " " * len(match[0]), source)
    opening = masked.index("{", matches[0].end())
    depth = 0
    for index in range(opening, len(masked)):
        if masked[index] == "{":
            depth += 1
        elif masked[index] == "}":
            depth -= 1
            if depth == 0:
                return source[start:index + 1]
    raise AssertionError(f"Unclosed production declaration: {declaration}")


def model_class(source, name):
    return java_block(source, rf"^    public static (?:abstract )?class {re.escape(name)}\b")


def production_models(source):
    # Keep the real dispatchers, including InputMedia.fromConstructor. Only the
    # unused media variants are shells; accidentally exercising one fails closed.
    names = ["InputPeer", "InputUser", "InputGame", "InputMedia", "TL_inputMediaGame"]
    for base in ("InputPeer", "InputUser", "InputGame"):
        names.extend(re.findall(r"new (TL_\w+)\(\)", model_class(source, base)))
    classes = [model_class(source, name) for name in dict.fromkeys(names)]
    for name in re.findall(r"new (TL_\w+)\(\)", model_class(source, "InputMedia")):
        if name == "TL_inputMediaGame":
            continue
        variant = model_class(source, name)
        constructor = re.search(r"public static final int constructor\s*=\s*(0x[0-9a-fA-F]+);", variant)
        if constructor is None:
            raise AssertionError(f"Missing production constructor for unused {name}")
        classes.append(f"""
    public static class {name} extends InputMedia {{
        public static final int constructor = {constructor[1]};
        public void readParams(InputSerializedData stream, boolean exception) {{
            throw new AssertionError("Unexpected media variant: {name}");
        }}
        public void serializeToStream(OutputSerializedData stream) {{
            throw new AssertionError("Unexpected media variant: {name}");
        }}
    }}
""")
    for name in ("InputGeoPoint", "InputFile", "InputDocument", "InputPhoto", "DocumentAttribute"):
        classes.append(f"public static class {name} {{}}")
    return "\n".join(classes)


def write(root, name, source):
    path = root / name
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(source, encoding="utf-8")
    return path


def run(args, timeout):
    print("+", " ".join(map(str, args)), flush=True)
    subprocess.run(list(map(str, args)), check=True, timeout=timeout, cwd=REPO)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--send-source-ref", help="CI baseline commit SHA for sendGame only")
    args = parser.parse_args()
    if args.send_source_ref:
        if re.fullmatch(r"[0-9a-fA-F]{7,40}", args.send_source_ref) is None:
            parser.error("--send-source-ref requires a commit SHA")
        send_source = subprocess.check_output(
            ["git", "show", f"{args.send_source_ref}:{SEND_PATH}"], cwd=REPO, text=True
        )
    else:
        send_source = (REPO / SEND_PATH).read_text(encoding="utf-8")
    send = java_block(send_source, r"^    public void sendGame\(")
    storage_source = (JAVA / "org/telegram/messenger/MessagesStorage.java").read_text(encoding="utf-8")
    load_pending = java_block(storage_source, r"^    private void loadPendingTasks\(")
    replay = java_block(load_pending, r"^\s*case 3:\s*")
    tl_source = (TGNET / "TLRPC.java").read_text(encoding="utf-8")
    deserialize = java_block(
        (TGNET / "TLObject.java").read_text(encoding="utf-8"),
        r"^    protected static <T extends TLObject> T TLdeserialize\(",
    )
    fixture = FIXTURE.read_text(encoding="utf-8")
    for marker, body in (("/* @SEND_GAME@ */", send), ("/* @REPLAY_CASE_3@ */", replay)):
        if fixture.count(marker) != 1:
            raise AssertionError(f"Missing/duplicate fixture marker: {marker}")
        fixture = fixture.replace(marker, body)

    with tempfile.TemporaryDirectory(prefix="rustgram-game-replay-") as directory:
        root = Path(directory)
        write(root, "GameSendReplayTest.java", fixture)
        write(root, "org/telegram/tgnet/TLRPC.java", """
package org.telegram.tgnet;
import java.util.ArrayList;
public final class TLRPC {
    public static class Chat {}
    public static class ChatFull {}
    public static class Updates {}
    // Transport data carrier only. No fake TL serialization of the request.
    public static class TL_messages_sendMedia {
        public InputPeer peer, send_as;
        public InputMedia media;
        public boolean silent;
        public int flags;
        public long random_id, allow_paid_stars;
        public String message;
    }
""" + production_models(tl_source) + "\n}\n")
        write(root, "org/telegram/tgnet/TLObject.java", """
package org.telegram.tgnet;
public abstract class TLObject {
    public void readParams(InputSerializedData stream, boolean exception) {}
    public abstract void serializeToStream(OutputSerializedData stream);
    public int getObjectSize() {
        SerializedData size = new SerializedData(true);
        serializeToStream(size);
        return size.length();
    }
""" + deserialize + "\n}\n")
        write(root, "org/telegram/tgnet/TLParseException.java", """
package org.telegram.tgnet;
public final class TLParseException {
    public static void doThrowOrLog(InputSerializedData stream, String type, int id, boolean exception) {
        throw new AssertionError("Unexpected TL constructor for " + type + ": " + id);
    }
}
""")
        write(root, "org/telegram/tgnet/NativeByteBuffer.java", """
package org.telegram.tgnet;
// JNI-free adapter; all bytes are read/written by production SerializedData.
public final class NativeByteBuffer extends SerializedData {
    public NativeByteBuffer(int size) { super(size); }
    public NativeByteBuffer(byte[] data) { super(data); }
    public void reuse() { cleanup(); }
}
""")
        write(root, "org/telegram/messenger/BuildVars.java", """
package org.telegram.messenger;
public final class BuildVars { public static final boolean LOGS_ENABLED = true; }
""")
        write(root, "org/telegram/messenger/FileLog.java", """
package org.telegram.messenger;
public final class FileLog {
    public static void e(Object error) { throw new AssertionError("Codec error: " + error); }
}
""")
        sources = sorted(root.rglob("*.java")) + [TGNET / name for name in (
            "InputSerializedData.java", "OutputSerializedData.java", "AbstractSerializedData.java",
            "TLDataSourceType.java", "SerializedData.java",
        )]
        classes = root / "classes"
        classes.mkdir()
        run(["javac", "--release", "17", "-encoding", "UTF-8", "-d", classes, *sources], 120)
        run(["java", "-cp", classes, "GameSendReplayTest"], 30)


if __name__ == "__main__":
    main()
