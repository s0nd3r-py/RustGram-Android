#!/usr/bin/env python3
"""Check effect labels in generator inputs and, when supplied, real APK assets."""
import argparse
from pathlib import Path
import re
import struct
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[2]
RES = ROOT / "TMessagesProj/src/main/res-cherrygram"
SCREEN = ROOT / "TMessagesProj/src/main/java/uz/unnarsx/cherrygram/preferences/RustChatEffectsEntry.java"


def java_hash(name):
    value = 0
    for char in name:
        value = (31 * value + ord(char)) & 0xffffffff
    return value


def source_labels():
    keys = set(re.findall(r"R\.string\.(RG_\w+)", SCREEN.read_text()))
    assert keys, "No effect label references found"
    labels = {}
    for language, directory in (("en", "values"), ("ru", "values-ru")):
        # These are the existing custom-string inputs of TelegramBuildAppPlugin.
        path = RES / directory / "cg_strings.xml"
        entries = ET.parse(path).getroot().findall("string")
        names = [entry.attrib["name"] for entry in entries]
        assert len(names) == len(set(names)), f"Duplicate string in {path}"
        strings = {entry.attrib["name"]: "".join(entry.itertext()) for entry in entries}
        assert keys <= strings.keys(), f"{language}: absent from generator input: {sorted(keys - strings.keys())}"
        labels[language] = {key: strings[key].replace("\\n", "\n").replace("\\", "").replace("&lt;", "<") for key in keys}
        assert all(labels[language].values()), f"{language}: empty effect label"
    return labels


def localization_entries(data):
    count, = struct.unpack_from("<I", data)
    offset = 4
    entries = {}
    for _ in range(count):
        key, = struct.unpack_from("<I", data, offset)
        offset += 4
        length = data[offset]
        header = 1
        if length == 254:
            length = int.from_bytes(data[offset + 1:offset + 4], "little")
            header = 4
        value_start = offset + header
        value_end = value_start + length
        entries[key] = data[value_start:value_end].decode("utf-8")
        offset += (header + length + 3) & ~3
    assert offset == len(data), "Unexpected localization asset length"
    return entries


def check_apk(path, labels):
    with zipfile.ZipFile(path) as apk:
        bindings = apk.read("assets/string_resource_ids.bin")
        count, = struct.unpack_from("<I", bindings)
        assert len(bindings) == 4 + 8 * count, "Invalid resource ID bindings"
        hashes = {struct.unpack_from("<II", bindings, 4 + 8 * i)[1] for i in range(count)}
        for language, strings in labels.items():
            entries = localization_entries(apk.read(f"assets/localization_{language}.bin"))
            for key, expected in strings.items():
                hashed = java_hash(key)
                assert hashed in hashes, f"{path.name}: missing resource binding for {key}"
                assert entries.get(hashed) == expected, f"{path.name}: missing/wrong {language} label {key}"
    print(f"{path.name}: English/Russian effect labels and resource bindings passed")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk-dir", type=Path, help="Check every APK under this build output directory")
    args = parser.parse_args()
    labels = source_labels()
    print(f"Generator inputs: {len(labels['en'])} effect labels present in English and Russian")
    if args.apk_dir:
        apks = sorted(args.apk_dir.rglob("*.apk"))
        assert apks, f"No APKs found under {args.apk_dir}"
        for apk in apks:
            check_apk(apk, labels)


if __name__ == "__main__":
    main()
