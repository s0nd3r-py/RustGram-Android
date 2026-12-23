# Reproducible iOS language key mapping

## Source dictionaries

The generator reads the current checkout's English Android dictionary at
`TMessagesProj/src/main/res/values/strings.xml`. It downloads only the official
Telegram-iOS English `Telegram/Telegram-iOS/en.lproj/Localizable.strings` into the
operating system's temporary directory. The pinned iOS revision is
`4334a025cfdfcbf10ed5d98d5f07914797e7c19f`.

`ios_lang_map_manifest.json` records the exact upstream URL, revision, SHA-256,
input counts, generated mapping digest and omitted-key counts. The iOS download
must match its exact byte-level SHA-256. Local Android and override files use LF
line endings for hashing so a Windows `core.autocrlf` checkout stays reproducible
in Linux CI. The full iOS dictionary and ambiguity report stay outside Git.

## Regeneration

Run from the repository root when updating the generated artifacts.

```sh
python Tools/generate_ios_lang_map.py
```

CI verifies reproducibility without changing the map or manifest. A cached iOS
dictionary is checked against its pinned digest before use.

```sh
python Tools/tests/ios_lang_mapping.py
python Tools/generate_ios_lang_map.py --check
```

`--ios` accepts an existing copy of the pinned English dictionary. `--report`
accepts a path outside the checkout for the full ambiguity and unmatched report.
Upstream updates require reviewing the new revision and digest in the generator.
The six reviewed UI aliases also require their exact English values to agree.

## Matching rules

The OpenStep parser preserves Unicode and handles comments, escapes, UTF-16
surrogate pairs and duplicate assignments using the final value. Android input
uses the same normalization as `TelegramStringsTask.normalizeXmlString`.

English discovery compares NFC text with normalized whitespace and casing.
Placeholder identity and type remain significant. Objective-C `%@` corresponds
to Java `%s`. Integer length modifiers normalize to the Java integer contract.
An integer placeholder never matches a string placeholder. Position, flags,
width, precision, punctuation and markup remain part of the comparison.

Identical English values can identify several unrelated UI elements. Automatic
selection requires a unique candidate, a unique key-word match or a matching
`Common` key. `ios_lang_map_overrides.json` contains six source-reviewed aliases
for central screen roles and the typing status punctuation difference. Each
entry records both exact dictionary values and the review rationale. The
generator checks these values before including the alias. Other ambiguous
entries remain omitted and retain Android fallback.

Legacy iOS plural suffixes map to the six standard categories. A base mapping is
generated only when `other` and another available category have matching English
contracts. Runtime conversion still checks the actual translated category against
the trusted Android template. For example, iOS `%@` count strings remain omitted
when Android requires `%d`. These omissions preserve formatting safety.

This normalization applies only to English mapping discovery. Translated text
never passes through this script, and the runtime converter preserves its
decorative Unicode, emoji sequences and text symbols.

## Generated coverage

The pinned input contains 13,894 unique iOS keys and 140 duplicate assignments.
The requested Android dictionary contains 12,041 keys. The generated table has
3,265 source-target pairs including 19 plural base mappings. It leaves 2,067
ambiguous Android keys and 6,690 unmatched Android keys on the bundled fallback.
Plural bases represent several Android keys, so table size is not a coverage
percentage. The manifest is authoritative after regeneration.

## Public custom language regression

`rustgram-core/testdata/ios_lang_aestheticfonts.json` contains one public
translation from Telegram's official translation site for the iOS
`aestheticfonts` pack. Its metadata includes the exact source page. The fixture
deliberately retains its mathematical-script
characters and emoji variation selector.

Rust tests exercise this real translation through the generated map and converter.
Python CI tests cover parsing, normalization, ambiguity rules, plural inference,
the current Android dictionary and source provenance. The single-key public
fixture verifies conversion and Unicode preservation. A complete MTProto pack
installation and on-screen font rendering still require Android integration QA.
