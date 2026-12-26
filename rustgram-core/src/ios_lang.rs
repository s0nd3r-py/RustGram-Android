//! Converts flat Telegram iOS language packs against trusted Android strings.
//!
//! The generated mapping is derived from the official English resources. An
//! entry is returned only when its argument indices and types match Android's
//! bundled template. Omitted entries intentionally use the Android fallback.
//! Values remain Unicode strings throughout. Only format directives change.

use serde_json::{Map, Value};
use std::collections::{BTreeMap, BTreeSet};
use std::sync::OnceLock;

#[path = "ios_lang_map.rs"]
mod key_map;

const MAX_INPUT_BYTES: usize = 8 * 1024 * 1024;
const MAX_OUTPUT_BYTES: usize = 8 * 1024 * 1024;
const MAX_ENTRIES: usize = 50_000;
const MAX_CANDIDATE_KEYS: usize = 65_536;
const MAX_KEY_BYTES: usize = 192;
const MAX_VALUE_BYTES: usize = 16 * 1024;
const MAX_ARGUMENT_INDEX: usize = 32;
const MAX_DIRECTIVES: usize = 128;
const MAX_WIDTH: usize = 1024;
const MAX_PRECISION: usize = 64;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum ArgumentType {
    String,
    Integer,
    Float,
    HexFloat,
    Character,
}

#[derive(Clone, Copy, Eq, PartialEq)]
enum FormatDialect {
    ObjectiveC,
    Android,
}

struct ParsedFormat {
    value: String,
    arguments: BTreeMap<usize, ArgumentType>,
}

fn read_object(raw: &str) -> Result<Map<String, Value>, &'static str> {
    if raw.len() > MAX_INPUT_BYTES {
        return Err("language pack exceeds the input limit");
    }
    let Value::Object(object) =
        serde_json::from_str(raw).map_err(|_| "invalid language pack JSON")?
    else {
        return Err("language pack must be a JSON object");
    };
    if object.len() > MAX_ENTRIES {
        return Err("language pack has too many entries");
    }
    Ok(object)
}

fn valid_key(key: &str) -> bool {
    !key.is_empty()
        && key.len() <= MAX_KEY_BYTES
        && key
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'.')
}

fn android_key(key: &str) -> bool {
    valid_key(key) && key.as_bytes()[0].is_ascii_alphabetic() && !key.as_bytes().contains(&b'.')
}

fn valid_value(value: &str) -> bool {
    !value.is_empty()
        && value.len() <= MAX_VALUE_BYTES
        // Preserve combining marks, bidi marks, emoji ZWJs and whitespace.
        // Control characters and Unicode noncharacters have no UI meaning.
        && value.chars().all(|c| {
            matches!(c, '\t' | '\n' | '\r')
                || (c >= '\u{20}' && c != '\u{fffe}' && c != '\u{ffff}')
        })
}

/// The iOS service flattens its plural fields using these historic suffixes.
/// Canonical Android categories are accepted as well for exported packs.
fn split_plural(key: &str) -> Option<(&str, &'static str)> {
    for (suffix, category) in [
        ("_3_10", "few"),
        ("_zero", "zero"),
        ("_other", "other"),
        ("_many", "many"),
        ("_one", "one"),
        ("_two", "two"),
        ("_few", "few"),
        ("_any", "other"),
        ("_0", "zero"),
        ("_1", "one"),
        ("_2", "two"),
    ] {
        if let Some(base) = key.strip_suffix(suffix) {
            if !base.is_empty() {
                return Some((base, category));
            }
        }
    }
    None
}

fn mapping_index() -> &'static BTreeMap<&'static str, Vec<&'static str>> {
    static INDEX: OnceLock<BTreeMap<&'static str, Vec<&'static str>>> = OnceLock::new();
    INDEX.get_or_init(|| {
        let mut index: BTreeMap<&str, Vec<&str>> = BTreeMap::new();
        for &(source, target) in key_map::KEY_MAP {
            index.entry(source).or_default().push(target);
        }
        index
    })
}

fn plural_suffixes(category: &str) -> &'static [&'static str] {
    match category {
        "zero" => &["_zero", "_0"],
        "one" => &["_one", "_1"],
        "two" => &["_two", "_2"],
        "few" => &["_few", "_3_10"],
        "many" => &["_many"],
        "other" => &["_other", "_any"],
        _ => &[],
    }
}

// Exact pairs allow the generator to omit ambiguous forms. Base pairs allow
// validated families to share the standard six-category expansion.
fn mapped_targets(source_key: &str) -> BTreeSet<String> {
    let mut targets = BTreeSet::new();
    if !valid_key(source_key) {
        return targets;
    }
    let index = mapping_index();
    if let Some(exact) = index.get(source_key) {
        for &target in exact {
            if android_key(target) {
                targets.insert(target.to_owned());
            }
        }
    }
    if let Some((source_base, category)) = split_plural(source_key) {
        for suffix in plural_suffixes(category) {
            if let Some(exact) = index.get(format!("{source_base}{suffix}").as_str()) {
                for &target in exact {
                    if android_key(target) {
                        targets.insert(target.to_owned());
                    }
                }
            }
        }
        if let Some(bases) = index.get(source_base) {
            for &target in bases {
                if split_plural(target).is_none() && android_key(target) {
                    targets.insert(format!("{target}_{category}"));
                }
            }
        }
        if android_key(source_base) {
            targets.insert(format!("{source_base}_{category}"));
        }
    }
    if android_key(source_key) {
        targets.insert(source_key.to_owned());
    }
    targets.retain(|target| android_key(target));
    targets
}

/// Lists candidate Android resource names so Java can supply trusted English
/// templates without duplicating the generated key mapping across languages.
///
/// The `_other` template is requested for plural categories which English does
/// not contain. Unknown resource names can be ignored by the Android caller.
pub fn candidate_android_keys(source_json: &str) -> Result<String, &'static str> {
    let source = read_object(source_json)?;
    let mut keys = BTreeSet::new();
    for (key, value) in &source {
        if !value.as_str().is_some_and(valid_value) {
            continue;
        }
        for target in mapped_targets(key) {
            if let Some((base, _)) = split_plural(&target) {
                let fallback = format!("{base}_other");
                if android_key(&fallback) {
                    keys.insert(fallback);
                }
            }
            keys.insert(target);
            if keys.len() > MAX_CANDIDATE_KEYS {
                return Err("too many candidate language keys");
            }
        }
    }
    let encoded = serde_json::to_string(&keys).map_err(|_| "unable to encode language keys")?;
    if encoded.len() > MAX_OUTPUT_BYTES {
        return Err("candidate language keys exceed the output limit");
    }
    Ok(encoded)
}

fn trusted_template<'a>(templates: &'a Map<String, Value>, target: &str) -> Option<&'a str> {
    if let Some(value) = templates.get(target).and_then(Value::as_str) {
        return Some(value);
    }
    let (base, category) = split_plural(target)?;
    // Only Android's canonical category suffixes inherit its other contract.
    // An iOS legacy identity such as Count_1 is not an Android resource.
    if target != format!("{base}_{category}") {
        return None;
    }
    templates
        .get(&format!("{base}_other"))
        .and_then(Value::as_str)
}

fn json_string_bytes(value: &str) -> usize {
    2 + value
        .bytes()
        .map(|b| match b {
            b'"' | b'\\' | b'\t' | b'\r' | b'\n' => 2,
            0..=0x1f => 6,
            _ => 1,
        })
        .sum::<usize>()
}

/// Converts an iOS pack to a flat Android string object.
///
/// `templates_json` must contain only trusted bundled Android defaults, never
/// translated server values. Argument contracts are compared by index, which
/// permits reordered placeholders while rejecting missing or mistyped values.
/// Invalid individual entries are omitted. Invalid envelopes return an error.
pub fn convert_ios_lang(source_json: &str, templates_json: &str) -> Result<String, &'static str> {
    let source = read_object(source_json)?;
    let templates = read_object(templates_json)?;
    let mut output = Map::new();
    let mut output_bytes = 2usize;
    // Explicit Android identities take precedence over aliases. Iteration over
    // serde_json maps and BTreeSets keeps alias resolution deterministic.
    for identity_pass in [true, false] {
        for (source_key, value) in &source {
            let Some(value) = value.as_str().filter(|value| valid_value(value)) else {
                continue;
            };
            let Ok(converted) = parse_format(value, FormatDialect::ObjectiveC) else {
                continue;
            };
            for target in mapped_targets(source_key) {
                if (source_key == &target) != identity_pass || output.contains_key(&target) {
                    continue;
                }
                let Some(template) =
                    trusted_template(&templates, &target).filter(|v| valid_value(v))
                else {
                    continue;
                };
                let Ok(expected) = parse_format(template, FormatDialect::Android) else {
                    continue;
                };
                if converted.arguments != expected.arguments {
                    continue;
                }
                output_bytes = output_bytes
                    .checked_add(
                        json_string_bytes(&target) + json_string_bytes(&converted.value) + 2,
                    )
                    .ok_or("language pack output overflow")?;
                if output_bytes > MAX_OUTPUT_BYTES || output.len() >= MAX_CANDIDATE_KEYS {
                    return Err("converted language pack exceeds the output limit");
                }
                output.insert(target, Value::String(converted.value.clone()));
            }
        }
    }
    serde_json::to_string(&output).map_err(|_| "unable to encode converted language pack")
}

/// Revalidates a cached Android pack after the app's bundled strings change.
/// Only known Android keys with the current argument contract are retained.
pub fn validate_android_json(
    strings_json: &str,
    templates_json: &str,
) -> Result<String, &'static str> {
    let strings = read_object(strings_json)?;
    let templates = read_object(templates_json)?;
    let mut output = Map::new();
    let mut output_bytes = 2usize;
    for (key, value) in strings {
        if !android_key(&key) {
            continue;
        }
        let Some(value) = value.as_str().filter(|value| valid_value(value)) else {
            continue;
        };
        let Some(template) = trusted_template(&templates, &key).filter(|value| valid_value(value))
        else {
            continue;
        };
        let Ok(converted) = parse_format(value, FormatDialect::Android) else {
            continue;
        };
        let Ok(expected) = parse_format(template, FormatDialect::Android) else {
            continue;
        };
        if converted.arguments != expected.arguments {
            continue;
        }
        output_bytes = output_bytes
            .checked_add(json_string_bytes(&key) + json_string_bytes(&converted.value) + 2)
            .ok_or("language pack output overflow")?;
        if output_bytes > MAX_OUTPUT_BYTES {
            return Err("validated language pack exceeds the output limit");
        }
        output.insert(key, Value::String(converted.value));
    }
    serde_json::to_string(&output).map_err(|_| "unable to encode validated language pack")
}

fn decimal(bytes: &[u8], at: &mut usize, limit: usize) -> Result<Option<usize>, ()> {
    let start = *at;
    let mut value = 0usize;
    while let Some(digit) = bytes.get(*at).filter(|b| b.is_ascii_digit()) {
        value = value
            .checked_mul(10)
            .and_then(|n| n.checked_add((*digit - b'0') as usize))
            .ok_or(())?;
        if value > limit {
            return Err(());
        }
        *at += 1;
    }
    Ok((*at != start).then_some(value))
}

fn valid_flags(flags: &[u8], conversion: u8, width: bool, precision: bool) -> bool {
    let allowed: &[u8] = match conversion {
        b's' | b'S' | b'c' | b'C' => b"-",
        b'd' => b"-+ 0,(",
        b'o' | b'x' | b'X' => b"-#0",
        b'f' => b"-+ #0,(",
        b'e' | b'E' => b"-+ #0(",
        b'g' | b'G' => b"-+ 0,(",
        b'a' | b'A' => b"-+ #0",
        _ => return false,
    };
    if flags.iter().any(|f| !allowed.contains(f)) {
        return false;
    }
    for (i, flag) in flags.iter().enumerate() {
        if flags[..i].contains(flag) {
            return false;
        }
    }
    if flags.contains(&b'+') && flags.contains(&b' ') {
        return false;
    }
    if flags.contains(&b'-') && flags.contains(&b'0') {
        return false;
    }
    if !width && (flags.contains(&b'-') || flags.contains(&b'0')) {
        return false;
    }
    !precision || !matches!(conversion, b'd' | b'o' | b'x' | b'X' | b'c' | b'C')
}

fn parse_format(value: &str, dialect: FormatDialect) -> Result<ParsedFormat, ()> {
    let bytes = value.as_bytes();
    let mut at = 0usize;
    let mut copied = 0usize;
    let mut next_argument = 1usize;
    let mut directives = 0usize;
    let mut indexed = false;
    let mut ordinary = false;
    let mut output = String::with_capacity(value.len());
    let mut arguments = BTreeMap::new();
    while at < bytes.len() {
        if bytes[at] != b'%' {
            at += 1;
            continue;
        }
        output.push_str(&value[copied..at]);
        at += 1;
        directives += 1;
        if directives > MAX_DIRECTIVES {
            return Err(());
        }
        if bytes.get(at) == Some(&b'%') {
            output.push_str("%%");
            at += 1;
            copied = at;
            continue;
        }
        let directive_start = at;
        let index_digits = decimal(bytes, &mut at, MAX_WIDTH)?;
        let explicit_index = if bytes.get(at) == Some(&b'$') {
            let index = index_digits.ok_or(())?;
            if index == 0 || index > MAX_ARGUMENT_INDEX {
                return Err(());
            }
            at += 1;
            indexed = true;
            Some(index)
        } else {
            at = directive_start;
            ordinary = true;
            None
        };
        // Mixing printf's positional and ordinary arguments is undefined.
        // Reject it in both dialects so the output has one unambiguous contract.
        if indexed && ordinary {
            return Err(());
        }
        let flag_start = at;
        while bytes.get(at).is_some_and(|b| b"-+ #0,(".contains(b)) {
            at += 1;
        }
        let flags = &bytes[flag_start..at];
        let width = decimal(bytes, &mut at, MAX_WIDTH)?;
        if width == Some(0) {
            return Err(());
        }
        let precision = if bytes.get(at) == Some(&b'.') {
            at += 1;
            Some(decimal(bytes, &mut at, MAX_PRECISION)?.ok_or(())?)
        } else {
            None
        };
        let length_start = at;
        if dialect == FormatDialect::ObjectiveC && bytes.get(at) == Some(&b'l') {
            at += 1;
            if bytes.get(at) == Some(&b'l') {
                at += 1;
            }
        }
        let length = at - length_start;
        let raw_conversion = *bytes.get(at).ok_or(())?;
        let conversion = match (dialect, raw_conversion) {
            (FormatDialect::ObjectiveC, b'@') if length == 0 => b's',
            (FormatDialect::ObjectiveC, b'i' | b'u') => b'd',
            (FormatDialect::ObjectiveC, b'F') => b'f',
            (
                _,
                c @ (b's' | b'S' | b'd' | b'o' | b'x' | b'X' | b'f' | b'e' | b'E' | b'g' | b'G'
                | b'a' | b'A' | b'c' | b'C'),
            ) => c,
            _ => return Err(()),
        };
        if length > 0
            && !matches!(
                conversion,
                b'd' | b'o' | b'x' | b'X' | b'f' | b'e' | b'E' | b'g' | b'G' | b'a' | b'A'
            )
        {
            return Err(());
        }
        if length == 2 && !matches!(conversion, b'd' | b'o' | b'x' | b'X') {
            return Err(());
        }
        if !valid_flags(flags, conversion, width.is_some(), precision.is_some()) {
            return Err(());
        }
        let argument_type = match conversion {
            b's' | b'S' => ArgumentType::String,
            b'd' | b'o' | b'x' | b'X' => ArgumentType::Integer,
            b'f' | b'e' | b'E' | b'g' | b'G' => ArgumentType::Float,
            // Java's hexadecimal float conversion excludes BigDecimal, which
            // is accepted by decimal floating conversions. Keep it distinct.
            b'a' | b'A' => ArgumentType::HexFloat,
            b'c' | b'C' => ArgumentType::Character,
            _ => return Err(()),
        };
        let argument = explicit_index.unwrap_or(next_argument);
        if explicit_index.is_none() {
            next_argument += 1;
        }
        if argument > MAX_ARGUMENT_INDEX {
            return Err(());
        }
        if let Some(previous) = arguments.insert(argument, argument_type) {
            if previous != argument_type {
                return Err(());
            }
        }
        output.push('%');
        // Preserve index, flags, width and precision, omitting ObjC length.
        output.push_str(&value[directive_start..length_start]);
        output.push(conversion as char);
        at += 1;
        copied = at;
    }
    output.push_str(&value[copied..]);
    Ok(ParsedFormat {
        value: output,
        arguments,
    })
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustIosLangBridge_nativeCandidateKeys<
    'local,
>(
    mut env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    source: jni::objects::JString<'local>,
) -> jni::sys::jstring {
    crate::net_core::ffi_guard(
        "nativeIosLanguageCandidateKeys",
        std::ptr::null_mut(),
        || {
            let Ok(source) = env.get_string(&source) else {
                return std::ptr::null_mut();
            };
            if source.to_bytes().len() > MAX_INPUT_BYTES * 2 {
                return std::ptr::null_mut();
            }
            // JNI uses modified UTF-8. String::from decodes its surrogate pairs,
            // preserving non-BMP emoji which a plain UTF-8 to_str would reject.
            let source = String::from(source);
            let Ok(result) = candidate_android_keys(&source) else {
                return std::ptr::null_mut();
            };
            env.new_string(result)
                .map(|value| value.into_raw())
                .unwrap_or(std::ptr::null_mut())
        },
    )
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustIosLangBridge_nativeConvert<'local>(
    mut env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    source: jni::objects::JString<'local>,
    templates: jni::objects::JString<'local>,
) -> jni::sys::jstring {
    crate::net_core::ffi_guard("nativeConvertIosLanguage", std::ptr::null_mut(), || {
        let Ok(source) = env.get_string(&source) else {
            return std::ptr::null_mut();
        };
        if source.to_bytes().len() > MAX_INPUT_BYTES * 2 {
            return std::ptr::null_mut();
        }
        let source = String::from(source);
        let Ok(templates) = env.get_string(&templates) else {
            return std::ptr::null_mut();
        };
        if templates.to_bytes().len() > MAX_INPUT_BYTES * 2 {
            return std::ptr::null_mut();
        }
        let templates = String::from(templates);
        let Ok(result) = convert_ios_lang(&source, &templates) else {
            return std::ptr::null_mut();
        };
        env.new_string(result)
            .map(|value| value.into_raw())
            .unwrap_or(std::ptr::null_mut())
    })
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustIosLangBridge_nativeValidateAndroid<
    'local,
>(
    mut env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    strings: jni::objects::JString<'local>,
    templates: jni::objects::JString<'local>,
) -> jni::sys::jstring {
    crate::net_core::ffi_guard(
        "nativeValidateIosLanguageCache",
        std::ptr::null_mut(),
        || {
            let Ok(strings) = env.get_string(&strings) else {
                return std::ptr::null_mut();
            };
            if strings.to_bytes().len() > MAX_INPUT_BYTES * 2 {
                return std::ptr::null_mut();
            }
            let strings = String::from(strings);
            let Ok(templates) = env.get_string(&templates) else {
                return std::ptr::null_mut();
            };
            if templates.to_bytes().len() > MAX_INPUT_BYTES * 2 {
                return std::ptr::null_mut();
            }
            let templates = String::from(templates);
            let Ok(result) = validate_android_json(&strings, &templates) else {
                return std::ptr::null_mut();
            };
            env.new_string(result)
                .map(|value| value.into_raw())
                .unwrap_or(std::ptr::null_mut())
        },
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn converted(key: &str, source: &str, expected: &str) -> Option<String> {
        let output = convert_ios_lang(
            &json!({key: source}).to_string(),
            &json!({key: expected}).to_string(),
        )
        .unwrap();
        serde_json::from_str::<Value>(&output)
            .unwrap()
            .get(key)
            .and_then(Value::as_str)
            .map(str::to_owned)
    }

    #[test]
    fn ios_lang_converts_object_and_indexed_object_specifiers() {
        assert_eq!(
            converted("Test", "Привет, %@!", "Hello, %s!").as_deref(),
            Some("Привет, %s!")
        );
        assert_eq!(
            converted("Test", "%2$@ → %1$@", "%1$s to %2$s").as_deref(),
            Some("%2$s → %1$s")
        );
    }

    #[test]
    fn ios_lang_preserves_unicode_fonts_symbols_emoji_and_kaomoji() {
        let value = "𝓣𝓮𝓵𝓮𝓰𝓻𝓪𝓶 Київ Привет е\u{301} ✨ 👩🏽‍💻 🏳️‍🌈 (╯°□°）╯︵ ┻━┻ \u{200f}\n\t";
        assert_eq!(converted("Test", value, "Hello").as_deref(), Some(value));
    }

    #[test]
    fn ios_lang_preserves_literal_escaped_percent() {
        assert_eq!(
            converted("Test", "%@ 100%%", "%s 100%%").as_deref(),
            Some("%s 100%%")
        );
        assert_eq!(
            converted("Test", "100%%", "100%%").as_deref(),
            Some("100%%")
        );
    }

    #[test]
    fn ios_lang_normalizes_long_integer_and_float_directives() {
        assert_eq!(
            converted("Test", "%ld %lld %u %i", "%d %d %d %d").as_deref(),
            Some("%d %d %d %d")
        );
        assert_eq!(
            converted("Test", "%1$08ld %2$+.2lf", "%1$d %2$f").as_deref(),
            Some("%1$08d %2$+.2f")
        );
        assert_eq!(
            converted("Test", "%.1f МБ", "%.1f MB").as_deref(),
            Some("%.1f МБ")
        );
    }

    #[test]
    fn ios_lang_rejects_missing_extra_and_incompatible_arguments() {
        for (source, expected) in [
            ("%@", "%s %d"),
            ("%@ %d", "%s"),
            ("%@", "%d"),
            ("%d", "%f"),
            ("%c", "%s"),
            ("plain", "%s"),
            ("%2$@", "%1$s"),
        ] {
            assert_eq!(
                converted("Test", source, expected),
                None,
                "{source} vs {expected}"
            );
        }
    }

    #[test]
    fn ios_lang_allows_repeated_index_but_checks_its_type() {
        assert_eq!(
            converted("Test", "%1$@ %1$@", "%1$s").as_deref(),
            Some("%1$s %1$s")
        );
        assert_eq!(converted("Test", "%1$@ %1$d", "%1$s"), None);
    }

    #[test]
    fn ios_lang_rejects_malformed_and_unsafe_directives() {
        for source in [
            "%",
            "%0$@",
            "%33$@",
            "%999999999999999999999$@",
            "%*d",
            "%.*f",
            "%n",
            "%p",
            "%hhd",
            "%lll d",
            "%1$",
            "%1$@ %@",
            "%1$.@",
            "%1$#@",
            "%+s",
            "%-s",
            "%0d",
            "%--2s",
            "%+ d",
            "%-02d",
            "%.1d",
            "%1025s",
            "%.65f",
            "%<s",
        ] {
            assert_eq!(converted("Test", source, "%s"), None, "{source}");
        }
    }

    #[test]
    fn ios_lang_rejects_unsupported_trusted_template_safely() {
        assert_eq!(converted("Test", "%@", "%tF"), None);
        assert_eq!(converted("Test", "%@", "%n"), None);
        assert_eq!(converted("Test", "%@", "%1$s %s"), None);
    }

    #[test]
    fn ios_lang_supports_all_legacy_plural_categories() {
        let source = json!({"Count_0":"%d ноль","Count_1":"%d один","Count_2":"%d два","Count_3_10":"%d мало","Count_many":"%d много","Count_any":"%d другое"});
        let result: Value = serde_json::from_str(
            &convert_ios_lang(
                &source.to_string(),
                &json!({"Count_other":"%d things"}).to_string(),
            )
            .unwrap(),
        )
        .unwrap();
        for category in ["zero", "one", "two", "few", "many", "other"] {
            assert!(
                result.get(format!("Count_{category}")).is_some(),
                "{category}"
            );
        }
        assert_eq!(result.as_object().unwrap().len(), 6);
    }

    #[test]
    fn ios_lang_supports_standard_plural_categories() {
        for category in ["zero", "one", "two", "few", "many", "other"] {
            let key = format!("Count_{category}");
            assert_eq!(
                converted(&key, "%d звёзд ⭐", "%d stars").as_deref(),
                Some("%d звёзд ⭐")
            );
        }
    }

    #[test]
    fn ios_lang_plural_one_uses_its_own_contract_when_available() {
        let result: Value = serde_json::from_str(
            &convert_ios_lang(
                &json!({"Count_1":"Один","Count_any":"%d штук"}).to_string(),
                &json!({"Count_one":"One","Count_other":"%d things"}).to_string(),
            )
            .unwrap(),
        )
        .unwrap();
        assert_eq!(result["Count_one"], "Один");
        assert_eq!(result["Count_other"], "%d штук");
    }

    #[test]
    fn ios_lang_skips_plural_with_formatted_string_instead_of_integer() {
        let result = convert_ios_lang(
            &json!({"Count_1":"Один","Count_any":"%@ штук"}).to_string(),
            &json!({"Count_other":"%d things"}).to_string(),
        )
        .unwrap();
        assert_eq!(result, "{}");
    }

    #[test]
    fn ios_lang_candidates_include_english_other_template() {
        let result: Vec<String> = serde_json::from_str(
            &candidate_android_keys(&json!({"Count_3_10":"%d штук"}).to_string()).unwrap(),
        )
        .unwrap();
        assert!(result.contains(&"Count_few".to_owned()));
        assert!(result.contains(&"Count_other".to_owned()));
    }

    #[test]
    fn ios_lang_unknown_dotted_keys_and_untrusted_identity_are_omitted() {
        assert_eq!(
            convert_ios_lang(
                r#"{"Unmapped.Key":"Text","UnknownAndroid":"Text"}"#,
                r#"{"Settings":"Settings"}"#
            )
            .unwrap(),
            "{}"
        );
    }

    #[test]
    fn ios_lang_rejects_invalid_envelopes() {
        for raw in ["", "null", "[]", "\"text\"", "{", "true"] {
            assert!(convert_ios_lang(raw, "{}").is_err());
            assert!(convert_ios_lang("{}", raw).is_err());
            assert!(candidate_android_keys(raw).is_err());
        }
    }

    #[test]
    fn ios_lang_skips_nonstring_empty_invalid_xml_and_oversized_values() {
        let source = json!({"Good":"👍","Nested":{},"Null":null,"Number":2,"Empty":"","Bad":"a\u{0}b","Invalid":"\u{ffff}","Long":"a".repeat(MAX_VALUE_BYTES + 1)});
        let result = convert_ios_lang(
            &source.to_string(),
            &json!({"Good":"good","Bad":"bad","Long":"long","Empty":"empty","Invalid":"invalid"})
                .to_string(),
        )
        .unwrap();
        assert_eq!(
            serde_json::from_str::<Value>(&result).unwrap(),
            json!({"Good":"👍"})
        );
    }

    #[test]
    fn ios_lang_rejects_input_and_entry_count_over_limits() {
        assert!(candidate_android_keys(&" ".repeat(MAX_INPUT_BYTES + 1)).is_err());
        let source: BTreeMap<String, &str> = (0..=MAX_ENTRIES)
            .map(|i| (format!("Key{i}"), "x"))
            .collect();
        assert!(candidate_android_keys(&serde_json::to_string(&source).unwrap()).is_err());
    }

    #[test]
    fn ios_lang_bounds_argument_count_and_directive_count() {
        assert!(parse_format(
            &"%s".repeat(MAX_ARGUMENT_INDEX + 1),
            FormatDialect::ObjectiveC
        )
        .is_err());
        assert!(parse_format(&"%%".repeat(MAX_DIRECTIVES + 1), FormatDialect::ObjectiveC).is_err());
    }

    #[test]
    fn ios_lang_conversion_and_candidates_are_deterministic() {
        let source = r#"{"Count_any":"%d ✨","Test":"%1$@ ♥","Count_one":"%d один"}"#;
        let templates = r#"{"Count_other":"%d things","Test":"%1$s"}"#;
        assert_eq!(
            convert_ios_lang(source, templates).unwrap(),
            convert_ios_lang(source, templates).unwrap()
        );
        let keys: Vec<String> =
            serde_json::from_str(&candidate_android_keys(source).unwrap()).unwrap();
        assert!(keys.windows(2).all(|pair| pair[0] < pair[1]));
    }

    #[test]
    fn ios_lang_cache_validation_uses_current_android_contracts() {
        let cached = json!({"Good":"%1$s 👩🏽‍💻","Old":"%s","Missing":"plain","Unknown":"%d","Ios":"%@","Count_few":"%d звёзд"});
        let templates =
            json!({"Good":"%1$s","Old":"%d","Missing":"%s","Ios":"%s","Count_other":"%d stars"});
        let result: Value = serde_json::from_str(
            &validate_android_json(&cached.to_string(), &templates.to_string()).unwrap(),
        )
        .unwrap();
        assert_eq!(result, json!({"Good":"%1$s 👩🏽‍💻","Count_few":"%d звёзд"}));
    }

    #[test]
    fn ios_lang_cache_validation_does_not_apply_ios_key_mapping() {
        assert_eq!(
            validate_android_json(r#"{"Common.OK":"OK"}"#, r#"{"OK":"OK"}"#).unwrap(),
            "{}"
        );
    }

    #[test]
    fn ios_lang_hex_float_requires_matching_java_argument_contract() {
        assert_eq!(converted("Test", "%a", "%f"), None);
        assert_eq!(converted("Test", "%f", "%a"), None);
        assert_eq!(converted("Test", "%a", "%a").as_deref(), Some("%a"));
    }

    #[test]
    fn ios_lang_json_size_accounts_for_quotes_backslashes_and_unicode() {
        for value in ["plain", "\"\\\t\r\n", "👩🏽‍💻 Київ", "\u{0}"] {
            assert_eq!(
                json_string_bytes(value),
                serde_json::to_string(value).unwrap().len()
            );
        }
    }

    #[test]
    fn ios_lang_rejects_oversized_keys_after_plural_expansion() {
        let key = format!("{}_0", "K".repeat(MAX_KEY_BYTES - 2));
        let keys: Vec<String> =
            serde_json::from_str(&candidate_android_keys(&json!({key: "%d"}).to_string()).unwrap())
                .unwrap();
        assert!(keys.iter().all(|key| key.len() <= MAX_KEY_BYTES));
    }

    #[test]
    fn ios_lang_format_parser_handles_bounded_adversarial_unicode() {
        let alphabet = [
            '%', '@', 's', 'd', 'f', 'l', '$', '.', '0', '1', '2', '9', '-', '+', '#', '*', ' ',
            'Я', 'ї', '𝓣', '✨', '👩', '\u{200d}',
        ];
        let mut seed = 0x4179_31a5u32;
        for _ in 0..2000 {
            let mut input = String::new();
            for _ in 0..48 {
                seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
                input.push(alphabet[(seed as usize) % alphabet.len()]);
            }
            if let Ok(converted) = parse_format(&input, FormatDialect::ObjectiveC) {
                let reparsed = parse_format(&converted.value, FormatDialect::Android)
                    .expect("converted format must be valid Android syntax");
                assert_eq!(converted.arguments, reparsed.arguments);
            }
        }
    }
}
