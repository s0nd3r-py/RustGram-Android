#!/usr/bin/env python3
"""Check RustGram settings and effect labels in generator inputs and, when supplied, real APK assets."""
import argparse
from pathlib import Path
import re
import struct
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[2]
RES = ROOT / "TMessagesProj/src/main/res-cherrygram"
SCREEN = ROOT / "TMessagesProj/src/main/java/uz/unnarsx/cherrygram/preferences/RustChatEffectsEntry.java"
EFFECT_NAMES = {
    "RG_EffectOff", "RG_TypeSoftFade", "RG_TypeGentle", "RG_TypeSubtle",
    "RG_SendTypewriter", "RG_SendReveal", "RG_SendReverse", "RG_SendTerminal",
    "RG_SendHeartbeat", "RG_SendSparkle", "RG_SendOrbit", "RG_SendFocus",
    "RG_SendSoftPulse", "RG_SendSpotlight",
}


def java_hash(name):
    value = 0
    for char in name:
        value = (31 * value + ord(char)) & 0xffffffff
    return value


def source_labels():
    keys = set(re.findall(r"R\.string\.(RG_\w+)", SCREEN.read_text()))
    assert keys, "No effect label references found"
    assert EFFECT_NAMES <= keys, "Effect selector lost a supported style label"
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
        for key, value in labels[language].items():
            assert value.strip() and not value.startswith(("RG_", "LOC_ERR")), f"{language}: unresolved effect label {key}"
    # AAPT can generate a resource ID even if the value never made it
    # into Telegram's binary dictionary. Check both inside the final APK.
    settings = RES.with_name("res")
    files = {path.name for path in (settings / "values").glob("rg_*.xml")}
    assert {"rg_compact.xml", "rg_cosmetics.xml", "rg_icons.xml", "rg_plugins.xml"} <= files
    expected = {}
    for language, directory in (("en", "values"), ("ru", "values-ru"), ("uk", "values-uk")):
        localized = labels.setdefault(language, {})
        for name in sorted(files):
            path = settings / directory / name
            seen = set()
            for entry in ET.parse(path).getroot().findall("string"):
                key = entry.attrib["name"]
                assert key not in localized, f"{path}: duplicate {key}"
                seen.add(key)
                value = "".join(entry.itertext()).replace("\\n", "\n").replace("\\", "").replace("&lt;", "<")
                assert value.strip() and not value.startswith("LOC_ERR"), f"{path}: empty {key}"
                localized[key] = value
            assert seen, f"{path}: missing strings"
            assert seen == expected.setdefault(name, seen), f"{path}: mismatched keys {seen ^ expected[name]}"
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
    print(f"{path.name}: RustGram labels and resource bindings passed (en, ru, uk)")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk-dir", type=Path, help="Check every APK under this build output directory")
    args = parser.parse_args()
    labels = source_labels()
    print("Labels per language:", {lang: len(values) for lang, values in labels.items()})
    if args.apk_dir:
        apks = sorted(args.apk_dir.rglob("*.apk"))
        assert apks, f"No APKs found under {args.apk_dir}"
        for apk in apks:
            check_apk(apk, labels)


if __name__ == "__main__":
    main()
