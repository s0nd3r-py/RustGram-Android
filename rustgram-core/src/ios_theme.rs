//! Native Telegram iOS (`.tgios-theme`) parser and converter to Android `.attheme`.
//!
//! Field schema matches `TelegramMessenger/Telegram-iOS`
//! `submodules/TelegramPresentationData/Sources/PresentationThemeCodable.swift`,
//! `DefaultDayPresentationTheme.swift`, and `DefaultDarkPresentationTheme.swift`.

use std::collections::BTreeMap;

/// Maximum input bytes accepted from untrusted theme files (2 MiB).
const MAX_THEME_BYTES: usize = 2 * 1024 * 1024;

#[derive(Debug, Clone, PartialEq, Eq)]
struct ParsedWallpaper {
    slug: Option<String>,
    color: Option<i32>,
    gradient1: Option<i32>,
    gradient2: Option<i32>,
    gradient3: Option<i32>,
    intensity: Option<i32>,
    rotation: Option<i32>,
    blur: bool,
    motion: bool,
}

/// Returns `true` when `raw` looks like a Telegram iOS `.tgios-theme` document
/// (either YAML-like or JSON), and `false` for Android `.attheme` (`key=int`) files.
pub fn is_ios_theme_content(raw: &str) -> bool {
    let trimmed = raw.trim_start_matches('\u{feff}').trim();
    if trimmed.is_empty() || trimmed.len() > MAX_THEME_BYTES {
        return false;
    }

    let mut has_ios_marker = false;
    let mut equals_lines = 0usize;
    let mut colon_lines = 0usize;

    for line in trimmed.lines().take(80) {
        let s = line.trim();
        if s.is_empty() || s.starts_with('#') || s.starts_with("//") {
            continue;
        }
        if s.contains("basedOn:")
            || s.contains("\"basedOn\"")
            || s.starts_with("chatList:")
            || s.contains("\"chatList\"")
            || s.starts_with("defaultWallpaper:")
            || s.contains("\"defaultWallpaper\"")
            || s.starts_with("inputPanel:")
            || s.contains("\"inputPanel\"")
            || s.starts_with("root:")
            || s.contains("\"root\"")
            || s.starts_with("actionSheet:")
            || s.contains("\"actionSheet\"")
            || s.starts_with("dark:")
            || s.contains("\"dark\"")
        {
            has_ios_marker = true;
        }
        if s.contains(':') && !s.starts_with("http") {
            colon_lines += 1;
        } else if s.contains('=') {
            equals_lines += 1;
        }
    }

    has_ios_marker && colon_lines >= equals_lines
}

/// Parses hex colors in `#RGB`, `RGB`, `#ARGB`, `#RRGGBB`, `RRGGBB`, `#AARRGGBB`, `AARRGGBB`,
/// optional `:alpha` suffix (`#112233:0.5`), or `"clear"`. Returns Android signed ARGB `i32`.
pub fn parse_ios_color(input: &str) -> Option<i32> {
    let mut s = input.trim().trim_matches('"').trim_matches('\'').trim();
    if s.is_empty() {
        return None;
    }
    if s.eq_ignore_ascii_case("clear") || s.eq_ignore_ascii_case("transparent") {
        return Some(0);
    }

    // Optional `:alpha` multiplier (e.g. `ff0000:0.5` or `#0088cc:0.25`).
    let mut alpha_override: Option<f32> = None;
    if let Some((color_part, alpha_part)) = s.rsplit_once(':') {
        if let Ok(a) = alpha_part.trim().parse::<f32>() {
            if a.is_finite() && (0.0..=1.0).contains(&a) {
                alpha_override = Some(a);
                s = color_part.trim();
            }
        }
    }

    let hex = s
        .strip_prefix('#')
        .or_else(|| s.strip_prefix("0x"))
        .or_else(|| s.strip_prefix("0X"))
        .unwrap_or(s);

    let argb: u32 = match hex.len() {
        3 => {
            let mut nibbles = [0u8; 3];
            for (i, b) in hex.bytes().enumerate() {
                nibbles[i] = hex_val(b)?;
            }
            let r = (nibbles[0] << 4) | nibbles[0];
            let g = (nibbles[1] << 4) | nibbles[1];
            let b = (nibbles[2] << 4) | nibbles[2];
            0xFF00_0000 | ((r as u32) << 16) | ((g as u32) << 8) | (b as u32)
        }
        4 => {
            let mut nibbles = [0u8; 4];
            for (i, b) in hex.bytes().enumerate() {
                nibbles[i] = hex_val(b)?;
            }
            let a = (nibbles[0] << 4) | nibbles[0];
            let r = (nibbles[1] << 4) | nibbles[1];
            let g = (nibbles[2] << 4) | nibbles[2];
            let b = (nibbles[3] << 4) | nibbles[3];
            ((a as u32) << 24) | ((r as u32) << 16) | ((g as u32) << 8) | (b as u32)
        }
        6 => {
            let rgb = u32::from_str_radix(hex, 16).ok()?;
            0xFF00_0000 | (rgb & 0x00FF_FFFF)
        }
        8 => u32::from_str_radix(hex, 16).ok()?,
        _ => return None,
    };

    let final_argb = if let Some(a_mul) = alpha_override {
        let orig_a = ((argb >> 24) & 0xFF) as f32;
        let new_a = (orig_a * a_mul).round().clamp(0.0, 255.0) as u32;
        (new_a << 24) | (argb & 0x00FF_FFFF)
    } else {
        argb
    };

    Some(final_argb as i32)
}

#[inline]
fn hex_val(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

fn is_strict_hex_color(token: &str) -> bool {
    let hex = token.strip_prefix('#').unwrap_or(token);
    (hex.len() == 6 || hex.len() == 8) && hex.bytes().all(|b| hex_val(b).is_some())
}

fn format_rgb_lower(argb: i32) -> String {
    format!("{:06x}", (argb as u32) & 0x00FF_FFFF)
}

fn build_wls_url(wp: &ParsedWallpaper) -> Option<String> {
    let slug = wp.slug.as_deref()?;
    let intensity = wp.intensity.unwrap_or(50);
    let mut url = format!("https://attheme.org?slug={slug}&intensity={intensity}");

    if let Some(c1) = wp.color {
        let mut bg = format_rgb_lower(c1);
        match (wp.gradient1, wp.gradient2, wp.gradient3) {
            (Some(c2), Some(c3), Some(c4)) => {
                bg.push('~');
                bg.push_str(&format_rgb_lower(c2));
                bg.push('~');
                bg.push_str(&format_rgb_lower(c3));
                bg.push('~');
                bg.push_str(&format_rgb_lower(c4));
            }
            (Some(c2), Some(c3), None) => {
                bg.push('~');
                bg.push_str(&format_rgb_lower(c2));
                bg.push('~');
                bg.push_str(&format_rgb_lower(c3));
            }
            (Some(c2), None, _) => {
                bg.push('-');
                bg.push_str(&format_rgb_lower(c2));
            }
            (None, _, _) => {}
        }
        url.push_str("&bg_color=");
        url.push_str(&bg);
    }

    if let Some(rot) = wp.rotation {
        url.push_str("&rotation=");
        url.push_str(&rot.to_string());
    }

    let mut modes = Vec::with_capacity(2);
    if wp.blur {
        modes.push("blur");
    }
    if wp.motion {
        modes.push("motion");
    }
    if !modes.is_empty() {
        url.push_str("&mode=");
        url.push_str(&modes.join("%20"));
    }

    Some(url)
}

/// Parses Telegram-iOS `chat.defaultWallpaper` matching `PresentationThemeCodable.swift`:
/// - `"builtin"` -> `None`
/// - `"RRGGBB"` / `"AARRGGBB"` -> solid color
/// - `"c1 c2 [c3] [c4] [rotation] [motion] [blur]"` -> gradient
/// - `"<slug> [c1] [intensity] [c2] [c3] [c4] [rotation] [motion] [blur]"` -> cloud/pattern wallpaper
fn parse_wallpaper_value(raw: &str) -> Option<ParsedWallpaper> {
    let cleaned = raw.trim().trim_matches('"').trim_matches('\'').trim();
    if cleaned.is_empty() || cleaned.eq_ignore_ascii_case("builtin") {
        return None;
    }

    // Direct single color (`#RGB`, `RRGGBB`, `AARRGGBB`, etc.).
    if !cleaned.contains(' ') && parse_ios_color(cleaned).is_some() && !cleaned.contains('-') {
        return Some(ParsedWallpaper {
            slug: None,
            color: parse_ios_color(cleaned),
            gradient1: None,
            gradient2: None,
            gradient3: None,
            intensity: None,
            rotation: None,
            blur: false,
            motion: false,
        });
    }

    // Preserve slugs containing `-` or `_`: only expand `-` when the whole input is pure hex colors/digits.
    let owned_normalized;
    let tokens: Vec<&str> = if cleaned.contains(' ') {
        cleaned.split_whitespace().collect()
    } else if cleaned
        .split('-')
        .all(|part| is_strict_hex_color(part) || part.parse::<i32>().is_ok())
        && cleaned.contains('-')
    {
        owned_normalized = cleaned.replace('-', " ");
        owned_normalized.split_whitespace().collect()
    } else {
        vec![cleaned]
    };

    let mut slug: Option<String> = None;
    let mut colors: Vec<i32> = Vec::new();
    let mut intensity: Option<i32> = None;
    let mut rotation: Option<i32> = None;
    let mut blur = false;
    let mut motion = false;

    for (idx, tok) in tokens.iter().enumerate() {
        if tok.eq_ignore_ascii_case("blur") {
            blur = true;
            continue;
        }
        if tok.eq_ignore_ascii_case("motion") {
            motion = true;
            continue;
        }
        // Telegram-iOS treats index 0 with len > 8 (and not a pure hex color) as a wallpaper slug.
        if idx == 0 && tok.len() > 8 && !is_strict_hex_color(tok) {
            slug = Some((*tok).to_string());
            continue;
        }
        if is_strict_hex_color(tok) {
            if let Some(c) = parse_ios_color(tok) {
                colors.push(c);
            }
            continue;
        }
        if tok.len() <= 4 {
            if let Ok(v) = tok.parse::<i32>() {
                if slug.is_some() {
                    if intensity.is_none() {
                        intensity = Some(if (-100..=100).contains(&v) { v } else { 50 });
                    } else if rotation.is_none() && (0..360).contains(&v) {
                        rotation = Some(v);
                    }
                } else if rotation.is_none() && (0..360).contains(&v) {
                    rotation = Some(v);
                }
            }
        }
    }

    if slug.is_none() && colors.is_empty() {
        return None;
    }

    Some(ParsedWallpaper {
        slug,
        color: colors.first().copied(),
        gradient1: colors.get(1).copied(),
        gradient2: colors.get(2).copied(),
        gradient3: colors.get(3).copied(),
        intensity,
        rotation,
        blur,
        motion,
    })
}

/// Parses a YAML-like `.tgios-theme` (or simple JSON object) into flat dotted keys.
fn parse_flat_kv(raw: &str) -> Result<BTreeMap<String, String>, String> {
    let text = raw.trim_start_matches('\u{feff}');
    if text.trim().is_empty() {
        return Err("Empty theme content".to_string());
    }
    if text.len() > MAX_THEME_BYTES {
        return Err("Theme file exceeds maximum allowed size".to_string());
    }

    let first_char = text.trim_start().chars().next().unwrap_or('\0');
    if first_char == '{' {
        return parse_simple_json_kv(text.trim());
    }

    let mut map: BTreeMap<String, String> = BTreeMap::new();
    let mut stack: Vec<(usize, String)> = Vec::new();

    for line in text.lines() {
        let without_cr = line.trim_end_matches('\r');
        let trimmed = without_cr.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') || trimmed.starts_with("//") {
            continue;
        }
        // Strip trailing inline comment only when preceded by whitespace and not inside quotes.
        let clean = strip_inline_comment(without_cr);
        let content = clean.trim();
        if content.is_empty() {
            continue;
        }

        let indent = clean
            .chars()
            .take_while(|c| *c == ' ' || *c == '\t')
            .map(|c| if c == '\t' { 2 } else { 1 })
            .sum::<usize>();

        // YAML list entry under a key (e.g. `bgList:\n  - ffffff`)
        if let Some(item) = content.strip_prefix("- ") {
            if let Some((_, parent_key)) = stack.last() {
                let list_val = item.trim().trim_matches('"').trim_matches('\'');
                let entry = map.entry(parent_key.clone()).or_default();
                if entry.is_empty() {
                    entry.push_str(list_val);
                } else {
                    entry.push(',');
                    entry.push_str(list_val);
                }
            }
            continue;
        }

        let Some((raw_k, raw_v)) = content.split_once(':') else {
            continue;
        };
        let key = raw_k.trim().trim_matches('"').trim_matches('\'');
        if key.is_empty() {
            continue;
        }
        let val = raw_v.trim().trim_matches('"').trim_matches('\'').trim();

        while let Some((prev_indent, _)) = stack.last() {
            if *prev_indent >= indent {
                stack.pop();
            } else {
                break;
            }
        }

        let full_key = if stack.is_empty() {
            key.to_string()
        } else {
            let mut parts: Vec<&str> = stack.iter().map(|(_, s)| s.as_str()).collect();
            parts.push(key);
            parts.join(".")
        };

        if val.is_empty() {
            stack.push((indent, key.to_string()));
        } else {
            let normalized = if val.starts_with('[') && val.ends_with(']') {
                val[1..val.len() - 1]
                    .split(',')
                    .map(|p| p.trim().trim_matches('"').trim_matches('\''))
                    .collect::<Vec<_>>()
                    .join(",")
            } else {
                val.to_string()
            };
            map.insert(full_key, normalized);
        }
    }

    if map.is_empty() {
        return Err("No valid key-value entries found in .tgios-theme".to_string());
    }
    Ok(map)
}

fn strip_inline_comment(line: &str) -> &str {
    let mut in_single = false;
    let mut in_double = false;
    let bytes = line.as_bytes();
    for i in 0..bytes.len() {
        match bytes[i] {
            b'\'' if !in_double => in_single = !in_single,
            b'"' if !in_single => in_double = !in_double,
            b'#' if !in_single && !in_double && i > 0 && bytes[i - 1].is_ascii_whitespace() => {
                return &line[..i];
            }
            _ => {}
        }
    }
    line
}

/// Minimal brace/string-aware JSON flattener so JSON-encoded `.tgios-theme` files also parse cleanly.
fn parse_simple_json_kv(json: &str) -> Result<BTreeMap<String, String>, String> {
    let mut map: BTreeMap<String, String> = BTreeMap::new();
    let chars: Vec<char> = json.chars().collect();
    let mut pos = 0usize;

    fn skip_ws(chars: &[char], pos: &mut usize) {
        while *pos < chars.len() && chars[*pos].is_whitespace() {
            *pos += 1;
        }
    }

    fn read_str(chars: &[char], pos: &mut usize) -> Option<String> {
        skip_ws(chars, pos);
        if chars.get(*pos) != Some(&'"') {
            return None;
        }
        *pos += 1;
        let mut out = String::new();
        while *pos < chars.len() {
            let c = chars[*pos];
            *pos += 1;
            if c == '\\' && *pos < chars.len() {
                let esc = chars[*pos];
                *pos += 1;
                match esc {
                    'n' => out.push('\n'),
                    'r' => out.push('\r'),
                    't' => out.push('\t'),
                    _ => out.push(esc),
                }
            } else if c == '"' {
                return Some(out);
            } else {
                out.push(c);
            }
        }
        None
    }

    fn read_object(
        chars: &[char],
        pos: &mut usize,
        prefix: &str,
        out: &mut BTreeMap<String, String>,
    ) -> Result<(), String> {
        skip_ws(chars, pos);
        if chars.get(*pos) != Some(&'{') {
            return Err("Expected '{' in JSON theme".to_string());
        }
        *pos += 1;
        loop {
            skip_ws(chars, pos);
            if *pos >= chars.len() {
                return Err("Unexpected end of JSON object".to_string());
            }
            if chars[*pos] == '}' {
                *pos += 1;
                return Ok(());
            }
            let key = read_str(chars, pos).ok_or_else(|| "Expected string key in JSON".to_string())?;
            skip_ws(chars, pos);
            if chars.get(*pos) != Some(&':') {
                return Err("Expected ':' after JSON key".to_string());
            }
            *pos += 1;
            skip_ws(chars, pos);
            let full_key = if prefix.is_empty() {
                key
            } else {
                format!("{prefix}.{key}")
            };
            match chars.get(*pos).copied() {
                Some('{') => read_object(chars, pos, &full_key, out)?,
                Some('[') => {
                    *pos += 1;
                    let mut items = Vec::new();
                    loop {
                        skip_ws(chars, pos);
                        if chars.get(*pos) == Some(&']') {
                            *pos += 1;
                            break;
                        }
                        if let Some(s) = read_str(chars, pos) {
                            items.push(s);
                        } else {
                            let start = *pos;
                            while *pos < chars.len()
                                && chars[*pos] != ','
                                && chars[*pos] != ']'
                            {
                                *pos += 1;
                            }
                            items.push(chars[start..*pos].iter().collect::<String>().trim().to_string());
                        }
                        skip_ws(chars, pos);
                        if chars.get(*pos) == Some(&',') {
                            *pos += 1;
                        }
                    }
                    out.insert(full_key, items.join(","));
                }
                Some('"') => {
                    let s = read_str(chars, pos).ok_or_else(|| "Unterminated JSON string".to_string())?;
                    out.insert(full_key, s);
                }
                Some(_) => {
                    let start = *pos;
                    while *pos < chars.len()
                        && chars[*pos] != ','
                        && chars[*pos] != '}'
                    {
                        *pos += 1;
                    }
                    let prim: String = chars[start..*pos].iter().collect();
                    out.insert(full_key, prim.trim().to_string());
                }
                None => return Err("Unexpected EOF in JSON value".to_string()),
            }
            skip_ws(chars, pos);
            if chars.get(*pos) == Some(&',') {
                *pos += 1;
            }
        }
    }

    read_object(&chars, &mut pos, "", &mut map)?;
    if map.is_empty() {
        return Err("Empty JSON theme object".to_string());
    }
    Ok(map)
}

fn determine_is_dark(kv: &BTreeMap<String, String>) -> bool {
    if let Some(d) = kv.get("dark") {
        let lower = d.trim().to_ascii_lowercase();
        if lower == "true" || lower == "1" || lower == "yes" {
            return true;
        }
        if lower == "false" || lower == "0" || lower == "no" {
            return false;
        }
    }
    if let Some(base) = kv.get("basedOn") {
        let lower = base.trim().to_ascii_lowercase();
        if lower.contains("night") || lower.contains("dark") {
            return true;
        }
        if lower.contains("day") || lower.contains("classic") || lower.contains("light") {
            return false;
        }
    }
    false
}

/// Seeds full Android fallback palette matching Telegram-iOS Day/Dark defaults
/// so partial `.tgios-theme` files never produce invisible text or black holes.
fn seed_base_palette(is_dark: bool) -> BTreeMap<&'static str, i32> {
    let mut out = BTreeMap::new();
    let entries: &[(&'static str, i32)] = if is_dark {
        &[
            ("windowBackgroundWhite", 0xFF1C_1C1Du32 as i32),
            ("windowBackgroundGray", 0xFF00_0000u32 as i32),
            ("windowBackgroundWhiteBlackText", 0xFFFF_FFFFu32 as i32),
            ("windowBackgroundWhiteGrayText", 0xFF98_989Eu32 as i32),
            ("windowBackgroundWhiteGrayText2", 0xFF98_989Eu32 as i32),
            ("windowBackgroundWhiteGrayText4", 0xFF8D_8E93u32 as i32),
            ("windowBackgroundWhiteGrayIcon", 0xFF8D_8E93u32 as i32),
            ("windowBackgroundWhiteBlueText", 0xFF3E_A6FFu32 as i32),
            ("windowBackgroundWhiteBlueText4", 0xFF3E_A6FFu32 as i32),
            ("windowBackgroundWhiteBlueHeader", 0xFF3E_A6FFu32 as i32),
            ("windowBackgroundWhiteBlueIcon", 0xFF3E_A6FFu32 as i32),
            ("windowBackgroundWhiteLinkText", 0xFF3E_A6FFu32 as i32),
            ("windowBackgroundWhiteRedText", 0xFFEC_5B5Bu32 as i32),
            ("text_RedRegular", 0xFFEC_5B5Bu32 as i32),
            ("divider", 0x8C54_5458u32 as i32),
            ("actionBarDefault", 0xFF14_1414u32 as i32),
            ("actionBarDefaultTitle", 0xFFFF_FFFFu32 as i32),
            ("actionBarDefaultSubtitle", 0xFF8D_8E93u32 as i32),
            ("actionBarDefaultIcon", 0xFFFF_FFFFu32 as i32),
            ("actionBarDefaultSearch", 0xFFFF_FFFFu32 as i32),
            ("actionBarDefaultSearchPlaceholder", 0xFF8D_8E93u32 as i32),
            ("actionBarTabActiveText", 0xFF3E_A6FFu32 as i32),
            ("actionBarTabUnactiveText", 0xFF8D_8E93u32 as i32),
            ("actionBarTabLine", 0xFF3E_A6FFu32 as i32),
            ("profile_title", 0xFFFF_FFFFu32 as i32),
            ("chats_name", 0xFFFF_FFFFu32 as i32),
            ("chats_secretName", 0xFF3F_BF6Du32 as i32),
            ("chats_message", 0xFF8D_8E93u32 as i32),
            ("chats_nameMessage", 0xFFEB_EBF5u32 as i32),
            ("chats_date", 0xFF8D_8E93u32 as i32),
            ("chats_draft", 0xFFFF_453Au32 as i32),
            ("chats_sentCheck", 0xFF3E_A6FFu32 as i32),
            ("chats_sentReadCheck", 0xFF3E_A6FFu32 as i32),
            ("chats_sentClock", 0xFF8D_8E93u32 as i32),
            ("chats_muteIcon", 0xFF6E_6E73u32 as i32),
            ("chats_pinnedIcon", 0xFF8D_8E93u32 as i32),
            ("chats_unreadCounter", 0xFF3E_A6FFu32 as i32),
            ("chats_unreadCounterText", 0xFFFF_FFFFu32 as i32),
            ("chats_unreadCounterMuted", 0xFF5A_5A5Eu32 as i32),
            ("chats_onlineCircle", 0xFF30_D158u32 as i32),
            ("chats_verifiedBackground", 0xFF3E_A6FFu32 as i32),
            ("chats_verifiedCheck", 0xFFFF_FFFFu32 as i32),
            ("chats_actionBackground", 0xFF3E_A6FFu32 as i32),
            ("chats_actionIcon", 0xFFFF_FFFFu32 as i32),
            ("chats_pinnedOverlay", 0xFF1F_1F22u32 as i32),
            ("chat_wallpaper", 0xFF0E_0F11u32 as i32),
            ("chat_inBubble", 0xFF1F_1F22u32 as i32),
            ("chat_inBubbleSelected", 0xFF2B_2B30u32 as i32),
            ("chat_inBubbleShadow", 0x0000_0000u32 as i32),
            ("chat_outBubble", 0xFF2B_5278u32 as i32),
            ("chat_outBubbleSelected", 0xFF35_6492u32 as i32),
            ("chat_outBubbleShadow", 0x0000_0000u32 as i32),
            ("chat_messageTextIn", 0xFFFF_FFFFu32 as i32),
            ("chat_messageTextOut", 0xFFFF_FFFFu32 as i32),
            ("chat_messageLinkIn", 0xFF5E_B5F7u32 as i32),
            ("chat_messageLinkOut", 0xFF9E_D0FFu32 as i32),
            ("chat_inTimeText", 0xFF8D_8E93u32 as i32),
            ("chat_outTimeText", 0xC0FF_FFFFu32 as i32),
            ("chat_outSentCheck", 0xFFFF_FFFFu32 as i32),
            ("chat_outSentCheckRead", 0xFFFF_FFFFu32 as i32),
            ("chat_outSentClock", 0xB3FF_FFFFu32 as i32),
            ("chat_inReplyLine", 0xFF5E_B5F7u32 as i32),
            ("chat_outReplyLine", 0xFFFF_FFFFu32 as i32),
            ("chat_inReplyNameText", 0xFF5E_B5F7u32 as i32),
            ("chat_outReplyNameText", 0xFFFF_FFFFu32 as i32),
            ("chat_serviceBackground", 0x8000_0000u32 as i32),
            ("chat_serviceText", 0xFFFF_FFFFu32 as i32),
            ("chat_serviceLink", 0xFF5E_B5F7u32 as i32),
            ("chat_unreadMessagesStartBackground", 0xFF1C_1C1Du32 as i32),
            ("chat_unreadMessagesStartText", 0xFFFF_FFFFu32 as i32),
            ("chat_messagePanelBackground", 0xFF14_1414u32 as i32),
            ("chat_messagePanelText", 0xFFFF_FFFFu32 as i32),
            ("chat_messagePanelHint", 0xFF8D_8E93u32 as i32),
            ("chat_messagePanelIcons", 0xFF8D_8E93u32 as i32),
            ("chat_messagePanelSend", 0xFF3E_A6FFu32 as i32),
            ("chat_messagePanelShadow", 0x4400_0000u32 as i32),
            ("dialogBackground", 0xFF1C_1C1Du32 as i32),
            ("dialogTextBlack", 0xFFFF_FFFFu32 as i32),
            ("dialogTextGray2", 0xFF98_989Eu32 as i32),
            ("dialogButton", 0xFF3E_A6FFu32 as i32),
            ("dialogTextRed", 0xFFEC_5B5Bu32 as i32),
            ("dialogSearchBackground", 0xFF2C_2C2Eu32 as i32),
            ("dialogSearchText", 0xFFFF_FFFFu32 as i32),
            ("switchTrack", 0xFF39_393Du32 as i32),
            ("switchTrackChecked", 0xFF30_D158u32 as i32),
            ("featuredStickers_addButton", 0xFF3E_A6FFu32 as i32),
            ("featuredStickers_buttonText", 0xFFFF_FFFFu32 as i32),
        ]
    } else {
        &[
            ("windowBackgroundWhite", 0xFFFF_FFFFu32 as i32),
            ("windowBackgroundGray", 0xFFEF_EFF4u32 as i32),
            ("windowBackgroundWhiteBlackText", 0xFF00_0000u32 as i32),
            ("windowBackgroundWhiteGrayText", 0xFF8E_8E93u32 as i32),
            ("windowBackgroundWhiteGrayText2", 0xFF8E_8E93u32 as i32),
            ("windowBackgroundWhiteGrayText4", 0xFF8E_8E93u32 as i32),
            ("windowBackgroundWhiteGrayIcon", 0xFF8E_8E93u32 as i32),
            ("windowBackgroundWhiteBlueText", 0xFF00_7AFFu32 as i32),
            ("windowBackgroundWhiteBlueText4", 0xFF00_7AFFu32 as i32),
            ("windowBackgroundWhiteBlueHeader", 0xFF00_7AFFu32 as i32),
            ("windowBackgroundWhiteBlueIcon", 0xFF00_7AFFu32 as i32),
            ("windowBackgroundWhiteLinkText", 0xFF00_4BADu32 as i32),
            ("windowBackgroundWhiteRedText", 0xFFFF_3824u32 as i32),
            ("text_RedRegular", 0xFFFF_3824u32 as i32),
            ("divider", 0xFFC8_C7CCu32 as i32),
            ("actionBarDefault", 0xFFF7_F7F7u32 as i32),
            ("actionBarDefaultTitle", 0xFF00_0000u32 as i32),
            ("actionBarDefaultSubtitle", 0xFF8E_8E93u32 as i32),
            ("actionBarDefaultIcon", 0xFF00_7AFFu32 as i32),
            ("actionBarDefaultSearch", 0xFF00_0000u32 as i32),
            ("actionBarDefaultSearchPlaceholder", 0xFF8E_8E93u32 as i32),
            ("actionBarTabActiveText", 0xFF00_7AFFu32 as i32),
            ("actionBarTabUnactiveText", 0xFF8E_8E93u32 as i32),
            ("actionBarTabLine", 0xFF00_7AFFu32 as i32),
            ("profile_title", 0xFF00_0000u32 as i32),
            ("chats_name", 0xFF00_0000u32 as i32),
            ("chats_secretName", 0xFF00_A700u32 as i32),
            ("chats_message", 0xFF8E_8E93u32 as i32),
            ("chats_nameMessage", 0xFF00_0000u32 as i32),
            ("chats_date", 0xFF8E_8E93u32 as i32),
            ("chats_draft", 0xFFFF_3B30u32 as i32),
            ("chats_sentCheck", 0xFF00_7AFFu32 as i32),
            ("chats_sentReadCheck", 0xFF00_7AFFu32 as i32),
            ("chats_sentClock", 0xFF8E_8E93u32 as i32),
            ("chats_muteIcon", 0xFFA7_A7ADu32 as i32),
            ("chats_pinnedIcon", 0xFFA7_A7ADu32 as i32),
            ("chats_unreadCounter", 0xFF00_7AFFu32 as i32),
            ("chats_unreadCounterText", 0xFFFF_FFFFu32 as i32),
            ("chats_unreadCounterMuted", 0xFFB6_B6BBu32 as i32),
            ("chats_onlineCircle", 0xFF34_C759u32 as i32),
            ("chats_verifiedBackground", 0xFF00_7AFFu32 as i32),
            ("chats_verifiedCheck", 0xFFFF_FFFFu32 as i32),
            ("chats_actionBackground", 0xFF00_7AFFu32 as i32),
            ("chats_actionIcon", 0xFFFF_FFFFu32 as i32),
            ("chats_pinnedOverlay", 0xFFF7_F7F7u32 as i32),
            ("chat_wallpaper", 0xFFDB_DDBBu32 as i32),
            ("chat_inBubble", 0xFFFF_FFFFu32 as i32),
            ("chat_inBubbleSelected", 0xFFD9_E8FFu32 as i32),
            ("chat_inBubbleShadow", 0x1E00_0000u32 as i32),
            ("chat_outBubble", 0xFFE1_FFC7u32 as i32),
            ("chat_outBubbleSelected", 0xFFC5_F2A5u32 as i32),
            ("chat_outBubbleShadow", 0x1E00_0000u32 as i32),
            ("chat_messageTextIn", 0xFF00_0000u32 as i32),
            ("chat_messageTextOut", 0xFF00_0000u32 as i32),
            ("chat_messageLinkIn", 0xFF00_4BADu32 as i32),
            ("chat_messageLinkOut", 0xFF00_4BADu32 as i32),
            ("chat_inTimeText", 0xFF8E_8E93u32 as i32),
            ("chat_outTimeText", 0xFF53_9F4Eu32 as i32),
            ("chat_outSentCheck", 0xFF42_B72Au32 as i32),
            ("chat_outSentCheckRead", 0xFF42_B72Au32 as i32),
            ("chat_outSentClock", 0xFF53_9F4Eu32 as i32),
            ("chat_inReplyLine", 0xFF00_7AFFu32 as i32),
            ("chat_outReplyLine", 0xFF42_B72Au32 as i32),
            ("chat_inReplyNameText", 0xFF00_7AFFu32 as i32),
            ("chat_outReplyNameText", 0xFF42_B72Au32 as i32),
            ("chat_serviceBackground", 0x6600_0000u32 as i32),
            ("chat_serviceText", 0xFFFF_FFFFu32 as i32),
            ("chat_serviceLink", 0xFFFF_FFFFu32 as i32),
            ("chat_unreadMessagesStartBackground", 0xFFFF_FFFFu32 as i32),
            ("chat_unreadMessagesStartText", 0xFF00_0000u32 as i32),
            ("chat_messagePanelBackground", 0xFFDD_DFD7u32 as i32),
            ("chat_messagePanelText", 0xFF00_0000u32 as i32),
            ("chat_messagePanelHint", 0xFF8E_8E93u32 as i32),
            ("chat_messagePanelIcons", 0xFF8E_8E93u32 as i32),
            ("chat_messagePanelSend", 0xFF00_7AFFu32 as i32),
            ("chat_messagePanelShadow", 0x2200_0000u32 as i32),
            ("dialogBackground", 0xFFFF_FFFFu32 as i32),
            ("dialogTextBlack", 0xFF00_0000u32 as i32),
            ("dialogTextGray2", 0xFF8E_8E93u32 as i32),
            ("dialogButton", 0xFF00_7AFFu32 as i32),
            ("dialogTextRed", 0xFFFF_3824u32 as i32),
            ("dialogSearchBackground", 0xFFE9_E9EEu32 as i32),
            ("dialogSearchText", 0xFF00_0000u32 as i32),
            ("switchTrack", 0xFFE5_E5EAu32 as i32),
            ("switchTrackChecked", 0xFF34_C759u32 as i32),
            ("featuredStickers_addButton", 0xFF00_7AFFu32 as i32),
            ("featuredStickers_buttonText", 0xFFFF_FFFFu32 as i32),
        ]
    };
    for &(k, v) in entries {
        out.insert(k, v);
    }
    out
}

fn first_color(kv: &BTreeMap<String, String>, keys: &[&str]) -> Option<i32> {
    for &k in keys {
        if let Some(raw) = kv.get(k) {
            if let Some(c) = parse_ios_color(raw) {
                return Some(c);
            }
            // Handle comma-separated color list (e.g. `bgList`), taking first color.
            if let Some(first) = raw.split(',').next() {
                if let Some(c) = parse_ios_color(first) {
                    return Some(c);
                }
            }
        }
    }
    None
}

fn apply_color(
    out: &mut BTreeMap<&'static str, i32>,
    kv: &BTreeMap<String, String>,
    ios_keys: &[&str],
    android_keys: &[&'static str],
) {
    if let Some(c) = first_color(kv, ios_keys) {
        for &ak in android_keys {
            out.insert(ak, c);
        }
    }
}

/// Converts a Telegram iOS `.tgios-theme` string into a valid Android `.attheme` string.
pub fn convert_ios_theme_to_attheme(raw: &str) -> Result<String, String> {
    let kv = parse_flat_kv(raw)?;
    let is_dark = determine_is_dark(&kv);
    let mut out = seed_base_palette(is_dark);

    // 1. Root navigation bar & search bar
    apply_color(
        &mut out,
        &kv,
        &["root.navBar.opaqueBackground", "root.navBar.background"],
        &["actionBarDefault", "actionBarDefaultArchived", "chat_topPanelBackground"],
    );
    apply_color(
        &mut out,
        &kv,
        &["root.navBar.primaryText"],
        &["actionBarDefaultTitle", "actionBarDefaultArchivedTitle", "profile_title", "chat_topPanelTitle"],
    );
    apply_color(
        &mut out,
        &kv,
        &["root.navBar.secondaryText"],
        &["actionBarDefaultSubtitle", "profile_status", "chat_topPanelMessage"],
    );
    apply_color(
        &mut out,
        &kv,
        &["root.navBar.button", "root.navBar.control"],
        &["actionBarDefaultIcon", "actionBarDefaultArchivedIcon", "chat_topPanelClose", "chat_replyPanelClose"],
    );
    apply_color(
        &mut out,
        &kv,
        &["root.navBar.accentText"],
        &[
            "actionBarTabActiveText",
            "actionBarTabLine",
            "profile_tabSelectedText",
            "profile_tabSelectedLine",
            "chat_topPanelLine",
            "chat_replyPanelLine",
            "chat_replyPanelName",
        ],
    );
    apply_color(
        &mut out,
        &kv,
        &["root.searchBar.inputText"],
        &["actionBarDefaultSearch", "dialogSearchText"],
    );
    apply_color(
        &mut out,
        &kv,
        &["root.searchBar.inputPlaceholderText"],
        &["actionBarDefaultSearchPlaceholder", "dialogSearchHint"],
    );
    apply_color(
        &mut out,
        &kv,
        &["root.searchBar.inputFill"],
        &["dialogSearchBackground"],
    );
    apply_color(
        &mut out,
        &kv,
        &["root.searchBar.inputIcon"],
        &["dialogSearchIcon"],
    );

    // 2. Root tab bar / accents
    apply_color(
        &mut out,
        &kv,
        &["root.tabBar.selectedIcon", "root.tabBar.selectedText"],
        &["actionBarTabActiveText", "actionBarTabLine", "profile_tabSelectedText", "profile_tabSelectedLine"],
    );
    apply_color(
        &mut out,
        &kv,
        &["root.tabBar.icon", "root.tabBar.text"],
        &["actionBarTabUnactiveText", "profile_tabText"],
    );
    apply_color(
        &mut out,
        &kv,
        &["root.tabBar.badgeBackground"],
        &["chats_tabUnreadActiveBackground"],
    );

    // 3. List / Settings / Surfaces
    apply_color(
        &mut out,
        &kv,
        &["list.itemBlocksBg", "list.plainBg"],
        &["windowBackgroundWhite"],
    );
    apply_color(&mut out, &kv, &["list.blocksBg"], &["windowBackgroundGray", "graySection"]);
    apply_color(
        &mut out,
        &kv,
        &["list.primaryText"],
        &["windowBackgroundWhiteBlackText"],
    );
    apply_color(
        &mut out,
        &kv,
        &["list.secondaryText"],
        &["windowBackgroundWhiteGrayText", "windowBackgroundWhiteGrayText2", "key_graySectionText"],
    );
    apply_color(
        &mut out,
        &kv,
        &["list.disabledText"],
        &["windowBackgroundWhiteGrayText4"],
    );
    apply_color(
        &mut out,
        &kv,
        &["list.accent"],
        &[
            "windowBackgroundWhiteBlueText",
            "windowBackgroundWhiteBlueText4",
            "windowBackgroundWhiteBlueIcon",
            "windowBackgroundWhiteLinkText",
            "windowBackgroundWhiteValueText",
            "featuredStickers_addButton",
            "chats_actionBackground",
            "chats_tabUnreadActiveBackground",
            "radioBackgroundChecked",
            "checkbox",
        ],
    );
    apply_color(
        &mut out,
        &kv,
        &["list.highlighted", "list.itemHighlightedBg"],
        &["listSelectorSDK21"],
    );
    apply_color(
        &mut out,
        &kv,
        &["list.sectionHeaderText"],
        &["windowBackgroundWhiteBlueHeader"],
    );
    apply_color(
        &mut out,
        &kv,
        &["list.freeMonoIcon"],
        &["windowBackgroundWhiteGrayIcon"],
    );
    apply_color(
        &mut out,
        &kv,
        &["list.freeTextSuccess"],
        &["windowBackgroundWhiteGreenText", "windowBackgroundWhiteGreenText2"],
    );
    apply_color(
        &mut out,
        &kv,
        &["list.destructive", "list.freeTextError"],
        &["windowBackgroundWhiteRedText", "text_RedRegular"],
    );
    apply_color(
        &mut out,
        &kv,
        &["list.blocksSeparator", "list.plainSeparator"],
        &["divider"],
    );
    apply_color(
        &mut out,
        &kv,
        &["list.switch.frame"],
        &["switchTrack", "switchTrackBlue"],
    );
    apply_color(
        &mut out,
        &kv,
        &["list.switch.positive"],
        &["switchTrackChecked", "switchTrackBlueChecked"],
    );
    apply_color(&mut out, &kv, &["list.check.bg"], &["checkbox"]);
    apply_color(&mut out, &kv, &["list.check.fg"], &["checkboxCheck"]);
    apply_color(&mut out, &kv, &["list.check.stroke"], &["radioBackground"]);

    // 4. Intro
    apply_color(
        &mut out,
        &kv,
        &["intro.startButton"],
        &["featuredStickers_addButton"],
    );

    // 5. ActionSheet / Dialogs / Context menus
    apply_color(
        &mut out,
        &kv,
        &["actionSheet.opaqueItemBg", "actionSheet.itemBg"],
        &["dialogBackground"],
    );
    apply_color(
        &mut out,
        &kv,
        &["actionSheet.opaqueItemHighlightedBg", "actionSheet.itemHighlightedBg"],
        &["dialogBackgroundGray"],
    );
    apply_color(
        &mut out,
        &kv,
        &["actionSheet.opaqueItemSeparator"],
        &["dialogShadowLine"],
    );
    apply_color(
        &mut out,
        &kv,
        &["actionSheet.primaryText"],
        &["dialogTextBlack"],
    );
    apply_color(
        &mut out,
        &kv,
        &["actionSheet.secondaryText"],
        &["dialogTextGray2", "dialogIcon"],
    );
    apply_color(
        &mut out,
        &kv,
        &["actionSheet.standardActionText", "actionSheet.controlAccent"],
        &["dialogButton", "dialogTextLink"],
    );
    apply_color(
        &mut out,
        &kv,
        &["actionSheet.destructiveActionText"],
        &["dialogTextRed"],
    );
    apply_color(
        &mut out,
        &kv,
        &["contextMenu.background"],
        &["actionBarDefaultSubmenuBackground"],
    );
    apply_color(
        &mut out,
        &kv,
        &["contextMenu.primary"],
        &["actionBarDefaultSubmenuItem", "actionBarDefaultSubmenuItemIcon"],
    );
    apply_color(
        &mut out,
        &kv,
        &["contextMenu.itemSeparator", "contextMenu.sectionSeparator"],
        &["actionBarDefaultSubmenuSeparator"],
    );

    // 6. Chat list
    // Avoid letting translucent iOS row fills (e.g. `1ed6d6d6`) overwrite the opaque Android surface.
    if let Some(c) = first_color(&kv, &["chatList.bg"]) {
        if ((c as u32) >> 24) >= 0xE0 {
            out.insert("windowBackgroundWhite", c);
        }
    } else if let Some(c) = first_color(&kv, &["chatList.itemBg"]) {
        if ((c as u32) >> 24) >= 0xE0 {
            out.insert("windowBackgroundWhite", c);
        }
    }
    apply_color(&mut out, &kv, &["chatList.pinnedItemBg"], &["chats_pinnedOverlay"]);
    apply_color(&mut out, &kv, &["chatList.title"], &["chats_name"]);
    apply_color(&mut out, &kv, &["chatList.secretTitle"], &["chats_secretName"]);
    apply_color(&mut out, &kv, &["chatList.secretIcon"], &["chats_secretIcon"]);
    apply_color(&mut out, &kv, &["chatList.messageText"], &["chats_message"]);
    apply_color(&mut out, &kv, &["chatList.authorName"], &["chats_nameMessage"]);
    apply_color(&mut out, &kv, &["chatList.dateText"], &["chats_date"]);
    apply_color(&mut out, &kv, &["chatList.messageDraftText"], &["chats_draft"]);
    apply_color(
        &mut out,
        &kv,
        &["chatList.checkmark"],
        &["chats_sentCheck", "chats_sentReadCheck"],
    );
    apply_color(&mut out, &kv, &["chatList.pendingIndicator"], &["chats_sentClock"]);
    apply_color(&mut out, &kv, &["chatList.failedFill"], &["chats_sentError"]);
    apply_color(&mut out, &kv, &["chatList.failedFg"], &["chats_sentErrorIcon"]);
    apply_color(&mut out, &kv, &["chatList.muteIcon"], &["chats_muteIcon"]);
    apply_color(&mut out, &kv, &["chatList.pinnedBadge"], &["chats_pinnedIcon"]);
    apply_color(
        &mut out,
        &kv,
        &["chatList.unreadBadgeActiveBg"],
        &["chats_unreadCounter"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chatList.unreadBadgeActiveText"],
        &["chats_unreadCounterText"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chatList.unreadBadgeInactiveBg"],
        &["chats_unreadCounterMuted", "chats_tabUnreadUnactiveBackground"],
    );
    apply_color(&mut out, &kv, &["chatList.onlineDot"], &["chats_onlineCircle"]);
    apply_color(&mut out, &kv, &["chatList.verifiedIconBg"], &["chats_verifiedBackground"]);
    apply_color(&mut out, &kv, &["chatList.verifiedIconFg"], &["chats_verifiedCheck"]);
    apply_color(
        &mut out,
        &kv,
        &["chatList.pinnedArchiveAvatar.background.bottom", "chatList.pinnedArchiveAvatar.background.top"],
        &["chats_archivePinBackground"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chatList.unpinnedArchiveAvatar.background.bottom", "chatList.unpinnedArchiveAvatar.background.top"],
        &["chats_archiveBackground"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chatList.pinnedArchiveAvatar.foreground", "chatList.unpinnedArchiveAvatar.foreground"],
        &["chats_archiveIcon"],
    );

    // 7. Chat wallpaper / gradient / cloud pattern (`WLS=`)
    let mut wallpaper_link: Option<String> = None;
    if let Some(wp_raw) = kv.get("chat.defaultWallpaper") {
        if let Some(wp) = parse_wallpaper_value(wp_raw) {
            if let Some(link) = build_wls_url(&wp) {
                // Per Theme.java:821-825 and 9484-9525, Android ignores `WLS=` whenever
                // `chat_wallpaper` is non-zero, so omit solid/gradient keys when emitting WLS.
                out.remove("chat_wallpaper");
                out.remove("chat_wallpaper_gradient_to");
                out.remove("key_chat_wallpaper_gradient_to2");
                out.remove("key_chat_wallpaper_gradient_to3");
                out.remove("chat_wallpaper_gradient_rotation");
                wallpaper_link = Some(link);
            } else {
                if let Some(c) = wp.color {
                    out.insert("chat_wallpaper", c);
                }
                if let Some(g1) = wp.gradient1 {
                    out.insert("chat_wallpaper_gradient_to", g1);
                }
                if let Some(g2) = wp.gradient2 {
                    out.insert("key_chat_wallpaper_gradient_to2", g2);
                }
                if let Some(g3) = wp.gradient3 {
                    out.insert("key_chat_wallpaper_gradient_to3", g3);
                }
                if let Some(rot) = wp.rotation {
                    out.insert("chat_wallpaper_gradient_rotation", rot);
                }
            }
        }
    }

    // 8. Incoming message bubbles (Telegram-iOS exports `withWp`/`withoutWp`; also accept long names)
    apply_color(
        &mut out,
        &kv,
        &[
            "chat.message.incoming.bubble.withWp.bg",
            "chat.message.incoming.bubble.withoutWp.bg",
            "chat.message.incoming.bubble.withWp.bgList",
            "chat.message.incoming.bubble.withWallpaper.bg",
            "chat.message.incoming.bubble.withoutWallpaper.bg",
            "chat.message.incoming.bubble.withWallpaper.bgList",
        ],
        &["chat_inBubble"],
    );
    apply_color(
        &mut out,
        &kv,
        &[
            "chat.message.incoming.bubble.withWp.highlightedBg",
            "chat.message.incoming.bubble.withoutWp.highlightedBg",
            "chat.message.incoming.bubble.withWallpaper.highlightedBg",
            "chat.message.incoming.bubble.withoutWallpaper.highlightedBg",
        ],
        &["chat_inBubbleSelected"],
    );
    apply_color(
        &mut out,
        &kv,
        &[
            "chat.message.incoming.bubble.withWp.shadow.color",
            "chat.message.incoming.bubble.withoutWp.shadow.color",
            "chat.message.incoming.bubble.withWallpaper.shadow.color",
            "chat.message.incoming.bubble.withoutWallpaper.shadow.color",
        ],
        &["chat_inBubbleShadow"],
    );
    apply_color(
        &mut out,
        &kv,
        &[
            "chat.message.incoming.bubble.withWp.reactionInactiveBg",
            "chat.message.incoming.bubble.withoutWp.reactionInactiveBg",
        ],
        &["chat_inReactionButtonBackground"],
    );
    apply_color(
        &mut out,
        &kv,
        &[
            "chat.message.incoming.bubble.withWp.reactionInactiveFg",
            "chat.message.incoming.bubble.withoutWp.reactionInactiveFg",
        ],
        &["chat_inReactionButtonText"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.incoming.primaryText"],
        &["chat_messageTextIn", "chat_inReplyMessageText"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.incoming.secondaryText"],
        &["chat_inTimeText", "chat_inViews", "chat_inMenu", "chat_inReplyMediaMessageText"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.incoming.linkText"],
        &["chat_messageLinkIn"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.incoming.accentText"],
        &[
            "chat_inReplyNameText",
            "chat_inReplyLine",
            "chat_inForwardedNameText",
            "chat_inViaBotNameText",
            "chat_inSiteNameText",
            "chat_inContactNameText",
            "chat_inPreviewLine",
        ],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.incoming.mediaActiveControl", "chat.message.incoming.accentControl"],
        &["chat_inLoader", "chat_inAudioSeekbarFill", "chat_inVoiceSeekbarFill", "chat_inAudioProgress"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.incoming.mediaInactiveControl"],
        &["chat_inAudioSeekbar", "chat_inVoiceSeekbar"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.incoming.fileTitle"],
        &["chat_inFileNameText", "chat_inAudioTitleText"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.incoming.fileDescription"],
        &["chat_inFileInfoText"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.incoming.fileDuration"],
        &["chat_inAudioDurationText"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.incoming.textSelection"],
        &["chat_inTextSelectionHighlight", "chat_textSelectBackground"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.incoming.textSelectionKnob"],
        &["chat_TextSelectionCursor"],
    );

    // 9. Outgoing message bubbles (Telegram-iOS exports `withWp`/`withoutWp`; also accept long names)
    apply_color(
        &mut out,
        &kv,
        &[
            "chat.message.outgoing.bubble.withWp.bg",
            "chat.message.outgoing.bubble.withoutWp.bg",
            "chat.message.outgoing.bubble.withWp.bgList",
            "chat.message.outgoing.bubble.withWallpaper.bg",
            "chat.message.outgoing.bubble.withoutWallpaper.bg",
            "chat.message.outgoing.bubble.withWallpaper.bgList",
        ],
        &["chat_outBubble"],
    );
    // Support multi-stop outgoing bubble gradients (`gradientBg` or up to 4 stops in `bgList`).
    if let Some(grad_raw) = kv
        .get("chat.message.outgoing.bubble.withWp.gradientBg")
        .or_else(|| kv.get("chat.message.outgoing.bubble.withoutWp.gradientBg"))
        .or_else(|| kv.get("chat.message.outgoing.bubble.withWallpaper.gradientBg"))
        .or_else(|| kv.get("chat.message.outgoing.bubble.withoutWallpaper.gradientBg"))
    {
        if let Some(c) = parse_ios_color(grad_raw) {
            out.insert("chat_outBubbleGradient", c);
        }
    } else if let Some(list_raw) = kv
        .get("chat.message.outgoing.bubble.withWp.bgList")
        .or_else(|| kv.get("chat.message.outgoing.bubble.withoutWp.bgList"))
        .or_else(|| kv.get("chat.message.outgoing.bubble.withWallpaper.bgList"))
        .or_else(|| kv.get("chat.message.outgoing.bubble.withoutWallpaper.bgList"))
    {
        let mut iter = list_raw.split(',');
        let _first = iter.next();
        if let Some(c) = iter.next().and_then(parse_ios_color) {
            out.insert("chat_outBubbleGradient", c);
        }
        if let Some(c) = iter.next().and_then(parse_ios_color) {
            out.insert("chat_outBubbleGradient2", c);
        }
        if let Some(c) = iter.next().and_then(parse_ios_color) {
            out.insert("chat_outBubbleGradient3", c);
        }
    }
    apply_color(
        &mut out,
        &kv,
        &[
            "chat.message.outgoing.bubble.withWp.highlightedBg",
            "chat.message.outgoing.bubble.withoutWp.highlightedBg",
            "chat.message.outgoing.bubble.withWallpaper.highlightedBg",
            "chat.message.outgoing.bubble.withoutWallpaper.highlightedBg",
        ],
        &["chat_outBubbleSelected"],
    );
    apply_color(
        &mut out,
        &kv,
        &[
            "chat.message.outgoing.bubble.withWp.shadow.color",
            "chat.message.outgoing.bubble.withoutWp.shadow.color",
            "chat.message.outgoing.bubble.withWallpaper.shadow.color",
            "chat.message.outgoing.bubble.withoutWallpaper.shadow.color",
        ],
        &["chat_outBubbleShadow"],
    );
    apply_color(
        &mut out,
        &kv,
        &[
            "chat.message.outgoing.bubble.withWp.reactionInactiveBg",
            "chat.message.outgoing.bubble.withoutWp.reactionInactiveBg",
        ],
        &["chat_outReactionButtonBackground"],
    );
    apply_color(
        &mut out,
        &kv,
        &[
            "chat.message.outgoing.bubble.withWp.reactionInactiveFg",
            "chat.message.outgoing.bubble.withoutWp.reactionInactiveFg",
        ],
        &["chat_outReactionButtonText"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.outgoing.primaryText"],
        &["chat_messageTextOut", "chat_outReplyMessageText"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.outgoing.secondaryText"],
        &["chat_outTimeText", "chat_outSentClock", "chat_outViews", "chat_outMenu", "chat_outReplyMediaMessageText"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.outgoing.linkText"],
        &["chat_messageLinkOut"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.outgoing.accentText"],
        &[
            "chat_outReplyNameText",
            "chat_outReplyLine",
            "chat_outForwardedNameText",
            "chat_outViaBotNameText",
            "chat_outSiteNameText",
            "chat_outContactNameText",
            "chat_outPreviewLine",
        ],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.outgoing.mediaActiveControl", "chat.message.outgoing.accentControl"],
        &["chat_outLoader", "chat_outAudioSeekbarFill", "chat_outVoiceSeekbarFill", "chat_outAudioProgress"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.outgoing.mediaInactiveControl"],
        &["chat_outAudioSeekbar", "chat_outVoiceSeekbar"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.outgoing.fileTitle"],
        &["chat_outFileNameText", "chat_outAudioTitleText"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.outgoing.fileDescription"],
        &["chat_outFileInfoText"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.outgoing.fileDuration"],
        &["chat_outAudioDurationText"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.outgoing.textSelection"],
        &["chat_outTextSelectionHighlight"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.outgoing.textSelectionKnob"],
        &["chat_outTextSelectionCursor"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.outgoingCheck"],
        &["chat_outSentCheck", "chat_outSentCheckRead"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.mediaDateAndStatusBg"],
        &["chat_mediaTimeBackground"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.mediaDateAndStatusText"],
        &["chat_mediaTimeText", "chat_mediaSentCheck", "chat_mediaSentClock", "chat_mediaViews", "chat_mediaMenu"],
    );

    // 10. Service messages & unread divider
    apply_color(
        &mut out,
        &kv,
        &[
            "chat.serviceMessage.components.withCustomWp.bg",
            "chat.serviceMessage.components.withDefaultWp.bg",
        ],
        &["chat_serviceBackground"],
    );
    apply_color(
        &mut out,
        &kv,
        &[
            "chat.serviceMessage.components.withCustomWp.dateFillFloat",
            "chat.serviceMessage.components.withDefaultWp.dateFillFloat",
        ],
        &["chat_serviceBackgroundSelected"],
    );
    apply_color(
        &mut out,
        &kv,
        &[
            "chat.serviceMessage.components.withCustomWp.primaryText",
            "chat.serviceMessage.components.withDefaultWp.primaryText",
            "chat.serviceMessage.dateText.withWp",
            "chat.serviceMessage.dateText.withoutWp",
        ],
        &["chat_serviceText", "chat_serviceIcon", "chat_serviceLink"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.serviceMessage.unreadBarBg"],
        &["chat_unreadMessagesStartBackground"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.serviceMessage.unreadBarText"],
        &["chat_unreadMessagesStartText"],
    );

    // 11. Chat input panel, media panel, bot buttons & scroll-to-bottom button
    apply_color(
        &mut out,
        &kv,
        &["chat.inputPanel.panelBg", "chat.inputPanel.panelBgNoWallpaper"],
        &["chat_messagePanelBackground"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.inputPanel.panelSeparator"],
        &["chat_messagePanelShadow"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.inputPanel.inputText_v2", "chat.inputPanel.inputText"],
        &["chat_messagePanelText"],
    );
    apply_color(
        &mut out,
        &kv,
        &[
            "chat.inputPanel.inputPlaceholder_v2",
            "chat.inputPanel.inputPlaceholder",
        ],
        &["chat_messagePanelHint"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.inputPanel.panelControl_v2", "chat.inputPanel.panelControl"],
        &["chat_messagePanelIcons", "chat_replyPanelIcons"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.inputPanel.panelControlAccent", "chat.inputPanel.actionControlBg"],
        &["chat_messagePanelSend", "chat_messagePanelCursor"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.inputPanel.mediaRecordDot"],
        &["chat_recordedVoiceDot"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.inputPanel.mediaRecordControl.button"],
        &["chat_messagePanelVoiceBackground", "chat_messagePanelVoicePressed"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.inputMediaPanel.stickersBg", "chat.inputMediaPanel.gifsBg"],
        &["chat_emojiPanelBackground"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.inputMediaPanel.panelSeparator"],
        &["chat_emojiPanelShadowLine"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.inputMediaPanel.panelIcon"],
        &["chat_emojiPanelIcon", "chat_emojiSearchIcon", "chat_emojiPanelEmptyText"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.inputMediaPanel.stickersSearchBg"],
        &["chat_emojiSearchBackground"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.inputButtonPanel.buttonBg"],
        &["chat_botKeyboardButtonBackground"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.inputButtonPanel.buttonHighlightedBg"],
        &["chat_botKeyboardButtonBackgroundPressed"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.inputButtonPanel.buttonText"],
        &["chat_botKeyboardButtonText"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.historyNav.bg"],
        &["chat_goDownButton"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.historyNav.badgeBg"],
        &["chat_goDownButtonCounterBackground"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.historyNav.badgeText"],
        &["chat_goDownButtonCounter"],
    );

    // 12. Liquid Glass hairline & outline keys (ThemeColors.java:1249-1253).
    if is_dark {
        out.insert("chat_compact_glassOutline", 0x2EFF_FFFFu32 as i32);
        out.insert("chat_compact_glassHairline", 0x1CFF_FFFFu32 as i32);
        out.insert("chat_compact_inputGlassOutline", 0x26FF_FFFFu32 as i32);
    } else {
        out.insert("chat_compact_glassOutline", 0x1F00_0000u32 as i32);
        out.insert("chat_compact_glassHairline", 0x1200_0000u32 as i32);
        out.insert("chat_compact_inputGlassOutline", 0x1F00_0000u32 as i32);
    }

    // 13. General readability guard & hairline bubble separation for all .tgios-theme files.
    enforce_readable_contrast(&mut out, is_dark, wallpaper_link.is_none());

    let mut result = String::with_capacity(out.len() * 34 + 128);
    for (k, v) in out {
        result.push_str(k);
        result.push('=');
        result.push_str(&v.to_string());
        result.push('\n');
    }
    if let Some(link) = wallpaper_link {
        result.push_str("WLS=");
        result.push_str(&link);
        result.push('\n');
    }
    Ok(result)
}

#[inline]
fn srgb_channel_to_linear(c: u8) -> f32 {
    let v = (c as f32) / 255.0;
    if v <= 0.04045 {
        v / 12.92
    } else {
        ((v + 0.055) / 1.055).powf(2.4)
    }
}

fn relative_luminance(argb: i32) -> f32 {
    let u = argb as u32;
    let r = srgb_channel_to_linear(((u >> 16) & 0xFF) as u8);
    let g = srgb_channel_to_linear(((u >> 8) & 0xFF) as u8);
    let b = srgb_channel_to_linear((u & 0xFF) as u8);
    0.2126 * r + 0.7152 * g + 0.0722 * b
}

fn contrast_ratio(c1: i32, c2: i32) -> f32 {
    let l1 = relative_luminance(c1);
    let l2 = relative_luminance(c2);
    let (hi, lo) = if l1 >= l2 { (l1, l2) } else { (l2, l1) };
    (hi + 0.05) / (lo + 0.05)
}

fn alpha_blend(fg: i32, bg: i32) -> i32 {
    let f = fg as u32;
    let b = bg as u32;
    let a = ((f >> 24) & 0xFF) as f32 / 255.0;
    let blend = |shift: u32| -> u32 {
        let fc = ((f >> shift) & 0xFF) as f32;
        let bc = ((b >> shift) & 0xFF) as f32;
        (fc * a + bc * (1.0 - a)).round().clamp(0.0, 255.0) as u32
    };
    (0xFF00_0000 | (blend(16) << 16) | (blend(8) << 8) | blend(0)) as i32
}

fn mix_rgb(fg: i32, target: i32, t: f32, out_alpha: u32) -> i32 {
    let f = fg as u32;
    let tg = target as u32;
    let lerp = |shift: u32| -> u32 {
        let fc = ((f >> shift) & 0xFF) as f32;
        let tc = ((tg >> shift) & 0xFF) as f32;
        (fc + (tc - fc) * t).round().clamp(0.0, 255.0) as u32
    };
    ((out_alpha << 24) | (lerp(16) << 16) | (lerp(8) << 8) | lerp(0)) as i32
}

fn ensure_contrast_key(
    out: &mut BTreeMap<&'static str, i32>,
    fg_key: &'static str,
    bg_key: &'static str,
    min_ratio: f32,
    min_alpha: u32,
) {
    let (Some(&fg), Some(&bg)) = (out.get(fg_key), out.get(bg_key)) else {
        return;
    };
    let effective_bg = if ((bg as u32) >> 24) < 0xE0 {
        // Composite translucent surfaces onto the theme base before measuring.
        let fallback_base = out.get("windowBackgroundWhite").copied().unwrap_or(0xFF00_0000u32 as i32);
        alpha_blend(bg, fallback_base)
    } else {
        bg
    };
    let cur_alpha = (fg as u32) >> 24;
    let composed = alpha_blend(fg, effective_bg);
    if contrast_ratio(composed, effective_bg) >= min_ratio && cur_alpha >= min_alpha {
        return;
    }
    let target = if relative_luminance(effective_bg) < 0.4 {
        0xFFFF_FFFFu32 as i32
    } else {
        0xFF00_0000u32 as i32
    };
    let out_alpha = cur_alpha.max(min_alpha);
    // Walk subtly toward light/dark target while preserving the original hue as much as possible.
    let mut fixed = mix_rgb(fg, target, 0.0, out_alpha);
    for step in 1..=20 {
        let t = (step as f32) / 20.0;
        let candidate = mix_rgb(fg, target, t, out_alpha);
        fixed = candidate;
        if contrast_ratio(alpha_blend(candidate, effective_bg), effective_bg) >= min_ratio {
            break;
        }
    }
    out.insert(fg_key, fixed);
}

fn enforce_readable_contrast(
    out: &mut BTreeMap<&'static str, i32>,
    is_dark: bool,
    has_solid_or_gradient_wallpaper: bool,
) {
    let text_pairs: &[(&'static str, &'static str, f32, u32)] = &[
        ("actionBarDefaultTitle", "actionBarDefault", 4.5, 0xFF),
        ("actionBarDefaultSubtitle", "actionBarDefault", 3.2, 0xC8),
        ("profile_title", "actionBarDefault", 4.5, 0xFF),
        ("profile_status", "actionBarDefault", 3.2, 0xC8),
        ("windowBackgroundWhiteBlackText", "windowBackgroundWhite", 4.5, 0xFF),
        ("windowBackgroundWhiteGrayText", "windowBackgroundWhite", 3.2, 0xC8),
        ("windowBackgroundWhiteGrayText2", "windowBackgroundWhite", 3.2, 0xC8),
        ("chats_name", "windowBackgroundWhite", 4.5, 0xFF),
        ("chats_message", "windowBackgroundWhite", 3.2, 0xC8),
        ("chats_nameMessage", "windowBackgroundWhite", 3.2, 0xD0),
        ("chats_date", "windowBackgroundWhite", 3.2, 0xC0),
        ("chat_messageTextIn", "chat_inBubble", 4.0, 0xFF),
        ("chat_messageTextOut", "chat_outBubble", 4.0, 0xFF),
        ("chat_inTimeText", "chat_inBubble", 3.2, 0xC0),
        ("chat_inViews", "chat_inBubble", 3.2, 0xC0),
        ("chat_outTimeText", "chat_outBubble", 3.2, 0xC0),
        ("chat_outViews", "chat_outBubble", 3.2, 0xC0),
        ("chat_messageLinkIn", "chat_inBubble", 3.5, 0xFF),
        ("chat_messageLinkOut", "chat_outBubble", 3.5, 0xFF),
        ("chat_messagePanelText", "chat_messagePanelBackground", 4.5, 0xFF),
        ("chat_messagePanelHint", "chat_messagePanelBackground", 3.2, 0xC0),
        ("chat_messagePanelIcons", "chat_messagePanelBackground", 3.2, 0xC8),
        ("dialogTextBlack", "dialogBackground", 4.5, 0xFF),
        ("dialogTextGray2", "dialogBackground", 3.2, 0xC8),
    ];
    for &(fg_k, bg_k, min_r, min_a) in text_pairs {
        ensure_contrast_key(out, fg_k, bg_k, min_r, min_a);
    }

    if has_solid_or_gradient_wallpaper {
        if let Some(&wp) = out.get("chat_wallpaper") {
            let subtle_stroke = if is_dark {
                0x2EFF_FFFFu32 as i32
            } else {
                0x1F00_0000u32 as i32
            };
            if let Some(&in_b) = out.get("chat_inBubble") {
                if contrast_ratio(alpha_blend(in_b, wp), wp) < 1.15 {
                    out.insert("chat_inBubbleShadow", subtle_stroke);
                }
            }
            if let Some(&out_b) = out.get("chat_outBubble") {
                if contrast_ratio(alpha_blend(out_b, wp), wp) < 1.15 {
                    out.insert("chat_outBubbleShadow", subtle_stroke);
                }
            }
            if let Some(&panel_bg) = out.get("chat_messagePanelBackground") {
                if contrast_ratio(alpha_blend(panel_bg, wp), wp) < 1.15 {
                    out.insert("chat_messagePanelShadow", subtle_stroke);
                }
            }
        }
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustIosThemeBridge_nativeIsIosTheme(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    raw: jni::objects::JString,
) -> jni::sys::jboolean {
    crate::net_core::ffi_guard("nativeIsIosTheme", 0, || {
        let Ok(s) = env.get_string(&raw) else {
            return 0;
        };
        if is_ios_theme_content(&String::from(s)) {
            1
        } else {
            0
        }
    })
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustIosThemeBridge_nativeConvertToAtTheme<'local>(
    mut env: jni::JNIEnv<'local>,
    _class: jni::objects::JClass<'local>,
    raw: jni::objects::JString<'local>,
) -> jni::sys::jstring {
    crate::net_core::ffi_guard("nativeConvertToAtTheme", std::ptr::null_mut(), || {
        let Ok(s) = env.get_string(&raw) else {
            return std::ptr::null_mut();
        };
        let Ok(converted) = convert_ios_theme_to_attheme(&String::from(s)) else {
            return std::ptr::null_mut();
        };
        env.new_string(converted)
            .map(|js| js.into_raw())
            .unwrap_or(std::ptr::null_mut())
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn parse_attheme(s: &str) -> BTreeMap<String, i32> {
        s.lines()
            .filter_map(|l| l.split_once('='))
            .filter_map(|(k, v)| Some((k.to_string(), v.parse::<i32>().ok()?)))
            .collect()
    }

    #[test]
    fn parses_various_hex_color_formats() {
        assert_eq!(parse_ios_color("#fff"), Some(0xFFFF_FFFFu32 as i32));
        assert_eq!(parse_ios_color("000"), Some(0xFF00_0000u32 as i32));
        assert_eq!(parse_ios_color("#80ff"), Some(0x8800_FFFFu32 as i32));
        assert_eq!(parse_ios_color("#112233"), Some(0xFF11_2233u32 as i32));
        assert_eq!(parse_ios_color("112233"), Some(0xFF11_2233u32 as i32));
        assert_eq!(parse_ios_color("80112233"), Some(0x8011_2233u32 as i32));
        assert_eq!(parse_ios_color("#112233:0.5"), Some(0x8011_2233u32 as i32));
        assert_eq!(parse_ios_color("clear"), Some(0));
        assert_eq!(parse_ios_color("not-a-color"), None);
    }

    #[test]
    fn detects_ios_theme_vs_attheme() {
        let ios = "name: Ocean\nbasedOn: night\ndark: true\nroot:\n  navBar:\n    background: 101820\n";
        let android = "windowBackgroundWhite=-1\nchat_inBubble=-986896\nchat_outBubble=-16743221\n";
        assert!(is_ios_theme_content(ios));
        assert!(!is_ios_theme_content(android));
        assert!(!is_ios_theme_content(""));
    }

    #[test]
    fn converts_light_ios_theme_with_gradient_wallpaper() {
        let input = r#"
name: Mint Day
basedOn: day
dark: false
root:
  navBar:
    opaqueBackground: f5f8fa
    primaryText: 112233
list:
  accent: 00a884
chatList:
  title: 0b141a
  unreadBadgeActiveBg: 00a884
chat:
  defaultWallpaper: dbddbb 6ba587 d5d88d 45
  message:
    incoming:
      bubble:
        withWallpaper:
          bg: ffffff
      primaryText: 111111
    outgoing:
      bubble:
        withWallpaper:
          bg: d9fdd3
          gradientBg: c2f0bc
      primaryText: 0f172a
"#;
        let out = convert_ios_theme_to_attheme(input).expect("should convert light theme");
        let map = parse_attheme(&out);
        assert_eq!(map.get("actionBarDefault"), Some(&(0xFFF5_F8FAu32 as i32)));
        assert_eq!(map.get("windowBackgroundWhiteBlueText"), Some(&(0xFF00_A884u32 as i32)));
        assert_eq!(map.get("chat_wallpaper"), Some(&(0xFFDB_DDBBu32 as i32)));
        assert_eq!(map.get("chat_wallpaper_gradient_to"), Some(&(0xFF6B_A587u32 as i32)));
        assert_eq!(map.get("key_chat_wallpaper_gradient_to2"), Some(&(0xFFD5_D88Du32 as i32)));
        assert_eq!(map.get("chat_wallpaper_gradient_rotation"), Some(&45));
        assert_eq!(map.get("chat_outBubble"), Some(&(0xFFD9_FDD3u32 as i32)));
        assert_eq!(map.get("chat_outBubbleGradient"), Some(&(0xFFC2_F0BCu32 as i32)));
        // Missing input panel inherits Day base palette.
        assert_eq!(map.get("chat_messagePanelText"), Some(&(0xFF00_0000u32 as i32)));
    }

    #[test]
    fn converts_pattern_slug_wallpaper_to_wls_and_omits_solid_wallpaper_keys() {
        let input = r#"
name: Pattern Sky
basedOn: night
dark: true
chat:
  defaultWallpaper: abcd-efgh_12345 1a2b3c 65 4d5e6f 7a8b9c 135 motion blur
  historyNav:
    bg: 101214
    badgeBg: 3ea6ff
    badgeText: ffffff
contextMenu:
  background: c6252525
  primary: ffffff
"#;
        let out = convert_ios_theme_to_attheme(input).expect("should convert pattern theme");
        let map = parse_attheme(&out);
        let wls = out
            .lines()
            .find_map(|l| l.strip_prefix("WLS="))
            .expect("should emit WLS= for slug wallpaper");
        assert_eq!(
            wls,
            "https://attheme.org?slug=abcd-efgh_12345&intensity=65&bg_color=1a2b3c~4d5e6f~7a8b9c&rotation=135&mode=blur%20motion"
        );
        // Must omit chat_wallpaper* so Theme.createBackgroundDrawable uses WLS=.
        assert!(!map.contains_key("chat_wallpaper"));
        assert!(!map.contains_key("chat_wallpaper_gradient_to"));
        assert!(!map.contains_key("key_chat_wallpaper_gradient_to2"));
        assert_eq!(map.get("chat_goDownButton"), Some(&(0xFF10_1214u32 as i32)));
        assert_eq!(map.get("chat_goDownButtonCounterBackground"), Some(&(0xFF3E_A6FFu32 as i32)));
        assert_eq!(map.get("actionBarDefaultSubmenuBackground"), Some(&(0xC625_2525u32 as i32)));
        assert_eq!(map.get("actionBarDefaultSubmenuItem"), Some(&(0xFFFF_FFFFu32 as i32)));
    }

    #[test]
    fn converts_photo_slug_only_wallpaper_to_wls() {
        let input = r#"
name: Photo Theme
basedOn: night
dark: true
chat:
  defaultWallpaper: myWallpaperSlug99 blur
"#;
        let out = convert_ios_theme_to_attheme(input).expect("should convert photo slug theme");
        let wls = out
            .lines()
            .find_map(|l| l.strip_prefix("WLS="))
            .expect("should emit WLS=");
        assert_eq!(
            wls,
            "https://attheme.org?slug=myWallpaperSlug99&intensity=50&mode=blur"
        );
    }

    #[test]
    fn converts_multi_stop_outgoing_bubble_bg_list() {
        let input = r#"
name: Multi Bubble
basedOn: night
dark: true
chat:
  message:
    outgoing:
      bubble:
        withWp:
          bgList: [111111, 222222, 333333, 444444]
"#;
        let out = convert_ios_theme_to_attheme(input).expect("should convert multi-stop bubble");
        let map = parse_attheme(&out);
        assert_eq!(map.get("chat_outBubble"), Some(&(0xFF11_1111u32 as i32)));
        assert_eq!(map.get("chat_outBubbleGradient"), Some(&(0xFF22_2222u32 as i32)));
        assert_eq!(map.get("chat_outBubbleGradient2"), Some(&(0xFF33_3333u32 as i32)));
        assert_eq!(map.get("chat_outBubbleGradient3"), Some(&(0xFF44_4444u32 as i32)));
    }

    #[test]
    fn converts_partial_dark_theme_with_safe_fallbacks() {
        let input = r#"
name: Minimal Dark
basedOn: night
dark: true
list:
  accent: ff6b00
"#;
        let out = convert_ios_theme_to_attheme(input).expect("should convert partial dark theme");
        let map = parse_attheme(&out);
        assert_eq!(map.get("windowBackgroundWhiteBlueText"), Some(&(0xFFFF_6B00u32 as i32)));
        assert_eq!(map.get("windowBackgroundWhite"), Some(&(0xFF1C_1C1Du32 as i32)));
        assert_eq!(map.get("windowBackgroundWhiteBlackText"), Some(&(0xFFFF_FFFFu32 as i32)));
        assert_eq!(map.get("chat_messageTextIn"), Some(&(0xFFFF_FFFFu32 as i32)));
        assert_eq!(map.get("chat_inBubble"), Some(&(0xFF1F_1F22u32 as i32)));
    }

    #[test]
    fn rejects_empty_or_corrupt_theme() {
        assert!(convert_ios_theme_to_attheme("").is_err());
        assert!(convert_ios_theme_to_attheme("random garbage without colons").is_err());
        assert!(convert_ios_theme_to_attheme("{broken json").is_err());
    }

    #[test]
    fn converts_json_formatted_ios_theme() {
        let input = r##"{"name":"JsonDark","dark":true,"chat":{"message":{"outgoing":{"bubble":{"withWallpaper":{"bg":"#224466"}}}}}}"##;
        let out = convert_ios_theme_to_attheme(input).expect("should convert json theme");
        let map = parse_attheme(&out);
        assert_eq!(map.get("chat_outBubble"), Some(&(0xFF22_4466u32 as i32)));
        assert_eq!(map.get("windowBackgroundWhiteBlackText"), Some(&(0xFFFF_FFFFu32 as i32)));
    }

    #[test]
    fn converts_real_world_with_wp_and_translucent_item_bg() {
        let input = r#"
name: @kinkki_themes
basedOn: day
dark: true
root:
  navBar:
    background: 000000
    primaryText: 607080
list:
  accent: 7090A0
  itemBlocksBg: 000000
chatList:
  bg: 000000
  itemBg: 1ed6d6d6
  title: 607080
  unreadBadgeActiveBg: 7090A0
chat:
  defaultWallpaper: 000000
  message:
    incoming:
      bubble:
        withWp:
          bg: 000000
          highlightedBg: ccdadade
      primaryText: 607080
    outgoing:
      bubble:
        withWp:
          bg: 000000
          highlightedBg: ccdadade
      primaryText: ffffff
"#;
        let out = convert_ios_theme_to_attheme(input).expect("should convert real-world theme");
        let map = parse_attheme(&out);
        // Translucent itemBg (0x1E alpha) must NOT overwrite opaque black windowBackgroundWhite.
        assert_eq!(map.get("windowBackgroundWhite"), Some(&(0xFF00_0000u32 as i32)));
        assert_eq!(map.get("chat_wallpaper"), Some(&(0xFF00_0000u32 as i32)));
        assert_eq!(map.get("chat_inBubble"), Some(&(0xFF00_0000u32 as i32)));
        assert_eq!(map.get("chat_outBubble"), Some(&(0xFF00_0000u32 as i32)));
        assert_eq!(map.get("chat_messageTextIn"), Some(&(0xFF60_7080u32 as i32)));
        assert_eq!(map.get("chat_messageTextOut"), Some(&(0xFFFF_FFFFu32 as i32)));
        assert_eq!(map.get("windowBackgroundWhiteBlueText"), Some(&(0xFF70_90A0u32 as i32)));
        assert_eq!(map.get("chat_compact_glassOutline"), Some(&(0x2EFF_FFFFu32 as i32)));
        // Blending black bubbles on black wallpaper must gain subtle Liquid Glass shadow separation.
        assert_eq!(map.get("chat_inBubbleShadow"), Some(&(0x2EFF_FFFFu32 as i32)));
        assert_eq!(map.get("chat_outBubbleShadow"), Some(&(0x2EFF_FFFFu32 as i32)));
    }

    #[test]
    fn rescues_unreadable_low_contrast_dark_ios_theme_text_and_hints() {
        let input = r#"
name: Dim Dark
basedOn: day
dark: true
root:
  navBar:
    background: 000000
    secondaryText: 262D33
chatList:
  bg: 000000
  messageText: 262D33
chat:
  defaultWallpaper: 000000
  message:
    incoming:
      bubble:
        withWp:
          bg: 000000
      secondaryText: 262D33
  inputPanel:
    panelBg: 000000
    inputPlaceholder: 33262D33
    panelControl: 262D33
"#;
        let out = convert_ios_theme_to_attheme(input).expect("should convert dim dark theme");
        let map = parse_attheme(&out);
        let bg = 0xFF00_0000u32 as i32;
        for key in [
            "actionBarDefaultSubtitle",
            "chats_message",
            "chat_inTimeText",
            "chat_messagePanelHint",
            "chat_messagePanelIcons",
        ] {
            let fg = *map.get(key).expect(key);
            assert!(
                contrast_ratio(alpha_blend(fg, bg), bg) >= 3.1,
                "{key} contrast too low: {fg:#010x}"
            );
        }
    }
}
