#!/usr/bin/env python3
"""CI-only parser, mapping and source provenance regression checks."""
import importlib.util
import json
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location(
    "generate_ios_lang_map", ROOT / "Tools/generate_ios_lang_map.py"
)
GEN = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(GEN)


class IOSLangMappingTests(unittest.TestCase):
    def test_openstep_parser_preserves_unicode_and_decodes_escapes(self):
        data = ('/* comment */ \"A\" = \"Кириллица 𝓢 ⚙️ \\U263A\";\n'
                '// comment\n\"A\" = \"𝓢\\n(≧◡≦)\";').encode()
        values, duplicates = GEN.read_ios(data)
        self.assertEqual(values, {"A": "𝓢\n(≧◡≦)"})
        self.assertEqual(duplicates, 1)
        self.assertEqual(GEN.decode_openstep(r'"\UD83D\UDE00"'), "😀")
        self.assertEqual(GEN.decode_openstep(r'"\%@"'), r'\%@')

    def test_openstep_parser_rejects_incomplete_or_unparsed_input(self):
        for data in (b'"A" = "B"', b'"A" = "B"; garbage', b'"A" : "B";',
                     b'"A" = "\\U00zz";'):
            with self.subTest(data=data):
                with self.assertRaises(ValueError):
                    GEN.read_ios(data)

    def test_format_normalization_preserves_argument_contract(self):
        for ios, android in (("%@", "%s"), ("%1$@ %2$ld", "%1$s %2$d"),
                             ("%lld %% %.2f", "%d %% %.2f")):
            self.assertEqual(GEN.normalized(ios), GEN.normalized(android))
        for source, target in (("%d", "%s"), ("%2$@", "%1$s"),
                               ("%.2f", "%f"), ("%@ %%", "%s")):
            self.assertNotEqual(GEN.normalized(source), GEN.normalized(target))
        self.assertIsNone(GEN.normalized("broken %"))

    def test_plural_bases_need_matching_other_and_another_category(self):
        ios = {"Items_1": "%d item", "Items_any": "%d items", "Bad": "%@"}
        android = {"Items_one": "%1$d item", "Items_other": "%1$d items", "Bad": "%d"}
        pairs, ambiguous, unmatched, bases = GEN.generate(ios, android, [])
        self.assertEqual(pairs, [("Items", "Items")])
        self.assertEqual(bases, 1)
        self.assertFalse(ambiguous)
        self.assertEqual([item["android"] for item in unmatched], ["Bad"])

    def test_ambiguous_english_is_skipped_unless_common_key_is_exact(self):
        ios = {"Common.Cancel": "Cancel", "Other.Cancel": "Cancel",
               "First": "Same", "Second": "Same"}
        pairs, ambiguous, _, _ = GEN.generate(ios, {"Cancel": "Cancel", "Unknown": "Same"}, [])
        self.assertEqual(pairs, [("Common.Cancel", "Cancel")])
        self.assertEqual(ambiguous[0]["android"], "Unknown")

    def test_manifest_matches_pinned_sources_and_current_android_dictionary(self):
        metadata = json.loads((ROOT / "Tools/ios_lang_map_manifest.json").read_text(encoding="utf-8"))
        android_data = (ROOT / GEN.ANDROID_PATH).read_bytes().replace(b"\r\n", b"\n")
        mapping = (ROOT / "rustgram-core/src/ios_lang_map.rs").read_bytes().replace(b"\r\n", b"\n")
        overrides = (ROOT / "Tools/ios_lang_map_overrides.json").read_bytes().replace(b"\r\n", b"\n")
        self.assertEqual(metadata["ios_revision"], GEN.IOS_REVISION)
        self.assertEqual(metadata["ios_sha256"], GEN.IOS_SHA256)
        self.assertEqual(metadata["ios_source"], GEN.IOS_URL)
        self.assertIn(GEN.IOS_REVISION, GEN.IOS_URL)
        self.assertEqual(metadata["android_sha256"], GEN.digest(android_data))
        self.assertEqual(metadata["mapping_sha256"], GEN.digest(mapping))
        self.assertEqual(metadata["overrides_sha256"], GEN.digest(overrides))
        android = GEN.read_android(android_data)
        self.assertEqual(metadata["android_keys"], len(android))
        pairs = re.findall(r'\("([^"]+)", "([^"]+)"\)', mapping.decode())
        self.assertEqual(len(pairs), metadata["mapping_pairs"])
        self.assertEqual(pairs, sorted(set(pairs)))
        for _, target in pairs:
            self.assertTrue(target in android or target + "_other" in android, target)
        for override in json.loads(overrides):
            self.assertEqual(android[override["android"]], override["android_english"])
            self.assertTrue(override["reason"])

    def test_real_public_custom_ios_pack_fixture(self):
        fixture = json.loads((ROOT / "rustgram-core/testdata/ios_lang_aestheticfonts.json").read_text(encoding="utf-8"))
        self.assertEqual(fixture["lang_pack"], "ios")
        self.assertIn("translations.telegram.org/aestheticfonts/ios/", fixture["source"])
        value = fixture["strings"]["Settings.Title"]
        self.assertTrue(value.startswith("𝓢") and value.endswith("⚙️"))
        parsed, _ = GEN.read_ios(('"Settings.Title" = "' + value + '";').encode())
        self.assertEqual(parsed["Settings.Title"], value)


if __name__ == "__main__":
    unittest.main()
