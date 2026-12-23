#!/usr/bin/env python3
"""Generate the iOS language key map from the two bundled English dictionaries.

Only dictionary discovery normalizes text. Runtime translations never pass through
this script and must retain their exact Unicode content. No third-party packages.
"""
from __future__ import annotations

import argparse
from collections import defaultdict
import hashlib
import json
from pathlib import Path
import re
import tempfile
import unicodedata
import urllib.request
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
IOS_REVISION = "4334a025cfdfcbf10ed5d98d5f07914797e7c19f"
IOS_SHA256 = "d6518e437e0e6ae69fce4c8b843c81b3e019879229475603d9c4a6741f616f1a"
IOS_URL = (f"https://raw.githubusercontent.com/TelegramMessenger/Telegram-iOS/{IOS_REVISION}/"
           "Telegram/Telegram-iOS/en.lproj/Localizable.strings")
ANDROID_PATH = "TMessagesProj/src/main/res/values/strings.xml"
IOS_PLURALS = {"0": "zero", "1": "one", "2": "two", "3_10": "few",
               "many": "many", "any": "other",
               **{x: x for x in ("zero", "one", "two", "few", "other")}}
ANDROID_PLURALS = {x: x for x in ("zero", "one", "two", "few", "many", "other")}
FORMAT = re.compile(r"%(?:(?P<position>[1-9][0-9]*)\$)?(?P<flags>[-+# 0,(]*)(?P<width>[0-9]*)(?P<precision>\.[0-9]+)?(?P<length>ll|l|h|hh|z|t|j|L)?(?P<type>[@sdiufFeEgG])")
STRINGS_TOKEN = re.compile(r'\s+|//[^\n]*(?:\n|$)|/\*.*?\*/|"(?:\\.|[^"\\])*"|[=;]', re.DOTALL)
GENERIC_KEY_WORDS = {"title", "text", "label", "button", "menu", "header", "tab"}
OVERRIDES_PATH = ROOT / "Tools/ios_lang_map_overrides.json"


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def decode_openstep(token: str) -> str:
    """Decode quoted .strings text without a lossy unicode_escape round trip."""
    result = []
    index = 1
    escapes = {"n": "\n", "r": "\r", "t": "\t", "b": "\b", "f": "\f",
               '"': '"', "'": "'", "\\": "\\"}
    while index < len(token) - 1:
        char = token[index]
        index += 1
        if char != "\\":
            result.append(char)
            continue
        escape = token[index]
        index += 1
        if escape in ("u", "U"):
            code = token[index:index + 4]
            if len(code) != 4 or not re.fullmatch("[0-9a-fA-F]{4}", code):
                raise ValueError("Invalid .strings Unicode escape")
            result.append(chr(int(code, 16)))
            index += 4
        elif escape in "01234567":
            octal = escape
            while len(octal) < 3 and index < len(token) - 1 and token[index] in "01234567":
                octal += token[index]
                index += 1
            result.append(chr(int(octal, 8)))
        elif escape == "\n":
            pass
        elif escape in escapes:
            result.append(escapes[escape])
        else:
            # Keep unknown escapes visible so they cannot accidentally match an
            # unrelated Android string. The pinned source contains literal \%.
            result.extend(("\\", escape))
    # OpenStep encodes supplementary characters as pairs of UTF-16 escapes.
    return "".join(result).encode("utf-16", "surrogatepass").decode("utf-16")


def read_ios(data: bytes) -> tuple[dict[str, str], int]:
    text = data.decode("utf-8-sig")
    tokens = []
    end = 0
    for match in STRINGS_TOKEN.finditer(text):
        if text[end:match.start()].strip():
            raise ValueError(f"Unparsed .strings input at offset {end}")
        token = match.group()
        if not token.isspace() and not token.startswith(("//", "/*")):
            tokens.append(token)
        end = match.end()
    if text[end:].strip() or len(tokens) % 4:
        raise ValueError("Truncated .strings input")
    result = {}
    duplicates = 0
    for index in range(0, len(tokens), 4):
        key, equals, value, semicolon = tokens[index:index + 4]
        if not key.startswith('"') or equals != "=" or not value.startswith('"') or semicolon != ";":
            raise ValueError(f"Invalid .strings assignment {index // 4}")
        key, value = decode_openstep(key), decode_openstep(value)
        duplicates += key in result
        result[key] = value
    return result, duplicates


def read_android(data: bytes) -> dict[str, str]:
    # Match TelegramStringsTask.normalizeXmlString, which produces the English
    # localization_en.bin trusted by Android at runtime. XML entities decode first.
    result = {}
    for node in ET.fromstring(data).findall("string"):
        result[node.attrib["name"]] = ("".join(node.itertext()).replace("\\n", "\n")
                                          .replace("\\", "").replace("&lt;", "<"))
    return result


def normalized(value: str) -> str | None:
    """Canonical English text including argument identity and format type.

    %@/%s and %ld/%d have the same contract. Integer and string arguments stay
    different, as do explicit argument reordering, width and precision.
    """
    result = []
    index = 0
    argument = 0
    while index < len(value):
        char = value[index]
        if char != "%":
            result.append(char)
            index += 1
        elif value.startswith("%%", index):
            result.append("%%")
            index += 2
        else:
            match = FORMAT.match(value, index)
            if match is None:
                return None
            if match["position"] is None:
                argument += 1
                position = argument
            else:
                position = int(match["position"])
            kind = match["type"]
            kind = "s" if kind in ("@", "s") else "d" if kind in ("d", "i", "u") else kind.lower()
            result.append(f"{{arg{position}:{match['flags']}{match['width']}{match['precision'] or ''}{kind}}}")
            index = match.end()
    text = unicodedata.normalize("NFC", "".join(result))
    # Cosmetic casing/whitespace differs between platform dictionaries. Keep
    # punctuation, markup, symbols and placeholder positions significant.
    return " ".join(text.split()).casefold() or None


def split_plural(key: str, suffixes: dict[str, str]) -> tuple[str, str | None]:
    for suffix in sorted(suffixes, key=len, reverse=True):
        if key.endswith("_" + suffix):
            return key[:-len(suffix) - 1], suffixes[suffix]
    return key, None


def key_words(key: str) -> tuple[str, ...]:
    separated = re.sub(r"([a-z0-9])([A-Z])", r"\1 \2", key)
    return tuple(word for word in re.findall(r"[a-z0-9]+", separated.casefold())
                 if word not in GENERIC_KEY_WORDS)


def choose(candidates: list[str], target: str) -> str | None:
    if len(candidates) == 1:
        return candidates[0]
    # Resolve duplicate English labels only if the actual dictionary key words
    # identify exactly one source. No hand-written semantic aliases or guesses.
    words = key_words(target)
    exact = [key for key in candidates if key_words(key) == words]
    if len(exact) == 1:
        return exact[0]
    common = [key for key in candidates if key.startswith("Common.")
              and key_words(key.removeprefix("Common.")) == words]
    if len(common) == 1:
        return common[0]
    suffix = [key for key in candidates if len(words) > 0 and key_words(key)[-len(words):] == words]
    return suffix[0] if len(suffix) == 1 else None


def generate(ios: dict[str, str], android: dict[str, str], overrides: list[dict]):
    index = defaultdict(list)
    for key, value in ios.items():
        _, category = split_plural(key, IOS_PLURALS)
        text = normalized(value)
        if text is not None:
            index[(category, text)].append(key)
    pairs = set()
    ambiguous = []
    unmatched = []
    for target, value in sorted(android.items()):
        target_base, category = split_plural(target, ANDROID_PLURALS)
        text = normalized(value)
        candidates = sorted(index.get((category, text), [])) if text else []
        source = choose(candidates, target_base)
        if source is None:
            (ambiguous if candidates else unmatched).append({"android": target, "ios": candidates})
        else:
            pairs.add((source, target))
    # Small, source-reviewed UI aliases resolve English duplicates and a single
    # typing indicator punctuation difference. Exact source values are pinned
    # beside each alias so upstream changes require another explicit review.
    overridden = set()
    for entry in overrides:
        source, target = entry["ios"], entry["android"]
        if target in overridden:
            raise ValueError(f"Duplicate reviewed target {target}")
        if ios.get(source) != entry["ios_english"] or android.get(target) != entry["android_english"]:
            raise ValueError(f"Reviewed alias source changed for {source} -> {target}")
        source_text, target_text = normalized(ios[source]), normalized(android[target])
        if source_text is None or target_text is None or source_text.removesuffix("...") != target_text.removesuffix("..."):
            raise ValueError(f"Reviewed alias text or format contract differs for {source}")
        if not entry.get("reason"):
            raise ValueError(f"Missing alias rationale for {source}")
        pairs = {pair for pair in pairs if pair[1] != target}
        pairs.add((source, target))
        overridden.add(target)
    ambiguous = [entry for entry in ambiguous if entry["android"] not in overridden]
    unmatched = [entry for entry in unmatched if entry["android"] not in overridden]
    # A proven base pair is inferred only when English 'other' values match and
    # another available category agrees. It enables all six runtime categories,
    # whose actual values still undergo the converter's Android signature check.
    plural_groups = defaultdict(set)
    for source, target in pairs:
        source_base, source_form = split_plural(source, IOS_PLURALS)
        target_base, target_form = split_plural(target, ANDROID_PLURALS)
        if source_form and source_form == target_form:
            plural_groups[(source_base, target_base)].add(source_form)
    bases = {pair for pair, categories in plural_groups.items() if "other" in categories and len(categories) >= 2}
    for source_base, target_base in bases:
        for source, target in list(pairs):
            sb, sc = split_plural(source, IOS_PLURALS)
            tb, tc = split_plural(target, ANDROID_PLURALS)
            if sb == source_base and tb == target_base and sc == tc and sc is not None:
                pairs.remove((source, target))
        pairs.add((source_base, target_base))
    return sorted(pairs), ambiguous, unmatched, len(bases)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ios", type=Path, help="Pinned English Localizable.strings, default downloads to temp")
    parser.add_argument("--android", type=Path, default=ROOT / ANDROID_PATH)
    parser.add_argument("--output", type=Path, default=ROOT / "rustgram-core/src/ios_lang_map.rs")
    parser.add_argument("--manifest", type=Path, default=ROOT / "Tools/ios_lang_map_manifest.json")
    parser.add_argument("--report", type=Path, help="Detailed ambiguity/unmatched report outside the repository")
    parser.add_argument("--check", action="store_true", help="Check map and manifest reproducibility without rewriting them")
    args = parser.parse_args()
    source_path = args.ios or Path(tempfile.gettempdir()) / f"rustgram-ios-en-{IOS_REVISION[:8]}.strings"
    if not source_path.exists():
        with urllib.request.urlopen(IOS_URL, timeout=45) as response:
            source_path.write_bytes(response.read(4 * 1024 * 1024 + 1))
    ios_data = source_path.read_bytes()
    if len(ios_data) > 4 * 1024 * 1024 or digest(ios_data) != IOS_SHA256:
        raise SystemExit("iOS source does not match the pinned revision and SHA-256")
    # Git autocrlf on Windows must not change provenance or generated output.
    # The fetched iOS file keeps its exact pinned byte-level digest.
    android_data = args.android.read_bytes().replace(b"\r\n", b"\n")
    ios, duplicates = read_ios(ios_data)
    android = read_android(android_data)
    overrides_data = OVERRIDES_PATH.read_bytes().replace(b"\r\n", b"\n")
    overrides = json.loads(overrides_data)
    pairs, ambiguous, unmatched, bases = generate(ios, android, overrides)
    lines = ["// Generated by Tools/generate_ios_lang_map.py. Do not edit.",
             f"// Telegram-iOS {IOS_REVISION}. See Tools/ios_lang_map_manifest.json.",
             "pub(super) const KEY_MAP: &[(&str, &str)] = &["]
    lines.extend(f"    ({json.dumps(source)}, {json.dumps(target)})," for source, target in pairs)
    output = ("\n".join(lines) + "\n];\n\n#[cfg(test)]\n#[path = \"ios_lang_map_tests.rs\"]\nmod tests;\n").encode("utf-8")
    metadata = {
        "generator": "Tools/generate_ios_lang_map.py", "ios_revision": IOS_REVISION,
        "ios_source": IOS_URL, "ios_sha256": IOS_SHA256,
        "android_source": ANDROID_PATH, "android_sha256": digest(android_data),
        "local_text_hash_line_endings": "LF",
        "ios_keys": len(ios), "ios_duplicate_assignments_last_wins": duplicates,
        "android_keys": len(android), "mapping_pairs": len(pairs),
        "plural_base_pairs": bases, "ambiguous_android_keys_skipped": len(ambiguous),
        "reviewed_ui_overrides": len(overrides), "overrides_sha256": digest(overrides_data),
        "unmatched_android_keys": len(unmatched), "mapping_sha256": digest(output),
    }
    manifest = (json.dumps(metadata, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
    if args.check:
        for path, expected in ((args.output, output), (args.manifest, manifest)):
            if not path.exists() or path.read_bytes().replace(b"\r\n", b"\n") != expected:
                raise SystemExit(f"Generated iOS language artifact is stale: {path}")
    else:
        args.output.write_bytes(output)
        args.manifest.write_bytes(manifest)
    if args.report:
        args.report.write_text(json.dumps({"ambiguous": ambiguous, "unmatched": unmatched}, indent=2), encoding="utf-8")
    print(json.dumps(metadata, indent=2))


if __name__ == "__main__":
    main()
