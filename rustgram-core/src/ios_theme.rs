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
    color: i32,
    gradient1: Option<i32>,
    gradient2: Option<i32>,
    gradient3: Option<i32>,
    rotation: Option<i32>,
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

fn parse_wallpaper_value(raw: &str) -> Option<ParsedWallpaper> {
    let cleaned = raw.trim().trim_matches('"').trim_matches('\'').trim();
    if cleaned.is_empty() || cleaned.eq_ignore_ascii_case("builtin") {
        return None;
    }

    // Direct single color.
    if let Some(c) = parse_ios_color(cleaned) {
        return Some(ParsedWallpaper {
            color: c,
            gradient1: None,
            gradient2: None,
            gradient3: None,
            rotation: None,
        });
    }

    // Telegram-iOS space- or dash-separated gradient spec:
    // e.g. "dbddbb 6ba587 d5d88d 88b884 45", "18222d 0f161f", "slug blur 123456 654321 50 90".
    let normalized = cleaned.replace('-', " ");
    let mut colors = Vec::new();
    let mut nums = Vec::new();
    for tok in normalized.split_whitespace() {
        if tok.eq_ignore_ascii_case("blur") || tok.eq_ignore_ascii_case("motion") {
            continue;
        }
        if let Some(c) = parse_ios_color(tok) {
            colors.push(c);
        } else if let Ok(v) = tok.parse::<i32>() {
            nums.push(v);
        }
    }

    if colors.is_empty() {
        return None;
    }

    let rotation = nums
        .iter()
        .copied()
        .find(|&n| (0..360).contains(&n) && (n % 45 == 0 || nums.len() == 1))
        .or_else(|| nums.get(1).copied().filter(|&n| (0..360).contains(&n)));

    Some(ParsedWallpaper {
        color: colors[0],
        gradient1: colors.get(1).copied(),
        gradient2: colors.get(2).copied(),
        gradient3: colors.get(3).copied(),
        rotation,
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
        &["actionBarDefault"],
    );
    apply_color(
        &mut out,
        &kv,
        &["root.navBar.primaryText"],
        &["actionBarDefaultTitle", "profile_title"],
    );
    apply_color(
        &mut out,
        &kv,
        &["root.navBar.secondaryText"],
        &["actionBarDefaultSubtitle"],
    );
    apply_color(
        &mut out,
        &kv,
        &["root.navBar.button", "root.navBar.control"],
        &["actionBarDefaultIcon"],
    );
    apply_color(
        &mut out,
        &kv,
        &["root.navBar.accentText"],
        &["actionBarTabActiveText", "actionBarTabLine"],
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
        &["actionBarDefaultSearchPlaceholder"],
    );
    apply_color(
        &mut out,
        &kv,
        &["root.searchBar.inputFill"],
        &["dialogSearchBackground"],
    );

    // 2. Root tab bar / accents
    apply_color(
        &mut out,
        &kv,
        &["root.tabBar.selectedIcon", "root.tabBar.selectedText"],
        &["actionBarTabActiveText", "actionBarTabLine"],
    );
    apply_color(
        &mut out,
        &kv,
        &["root.tabBar.icon", "root.tabBar.text"],
        &["actionBarTabUnactiveText"],
    );

    // 3. List / Settings / Surfaces
    apply_color(
        &mut out,
        &kv,
        &["list.itemBlocksBg", "list.plainBg"],
        &["windowBackgroundWhite"],
    );
    apply_color(&mut out, &kv, &["list.blocksBg"], &["windowBackgroundGray"]);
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
        &["windowBackgroundWhiteGrayText", "windowBackgroundWhiteGrayText2"],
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
            "featuredStickers_addButton",
            "chats_actionBackground",
        ],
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
        &["list.destructive"],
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
        &["switchTrack"],
    );
    apply_color(
        &mut out,
        &kv,
        &["list.switch.positive"],
        &["switchTrackChecked"],
    );

    // 4. Intro
    apply_color(
        &mut out,
        &kv,
        &["intro.startButton"],
        &["featuredStickers_addButton"],
    );

    // 5. ActionSheet / Dialogs
    apply_color(
        &mut out,
        &kv,
        &["actionSheet.opaqueItemBg", "actionSheet.itemBg"],
        &["dialogBackground"],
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
        &["dialogTextGray2"],
    );
    apply_color(
        &mut out,
        &kv,
        &["actionSheet.standardActionText", "actionSheet.controlAccent"],
        &["dialogButton"],
    );
    apply_color(
        &mut out,
        &kv,
        &["actionSheet.destructiveActionText"],
        &["dialogTextRed"],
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
        &["chats_unreadCounterMuted"],
    );
    apply_color(&mut out, &kv, &["chatList.onlineDot"], &["chats_onlineCircle"]);
    apply_color(&mut out, &kv, &["chatList.verifiedIconBg"], &["chats_verifiedBackground"]);
    apply_color(&mut out, &kv, &["chatList.verifiedIconFg"], &["chats_verifiedCheck"]);

    // 7. Chat wallpaper / gradient
    if let Some(wp_raw) = kv.get("chat.defaultWallpaper") {
        if let Some(wp) = parse_wallpaper_value(wp_raw) {
            out.insert("chat_wallpaper", wp.color);
            if let Some(g1) = wp.gradient1 {
                out.insert("chat_wallpaper_gradient_to1", g1);
            }
            if let Some(g2) = wp.gradient2 {
                out.insert("chat_wallpaper_gradient_to2", g2);
            }
            if let Some(g3) = wp.gradient3 {
                out.insert("chat_wallpaper_gradient_to3", g3);
            }
            if let Some(rot) = wp.rotation {
                out.insert("chat_wallpaper_gradient_rotation", rot);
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
        &["chat.message.incoming.primaryText"],
        &["chat_messageTextIn"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.incoming.secondaryText"],
        &["chat_inTimeText"],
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
        &["chat_inReplyNameText", "chat_inReplyLine"],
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
    // Support bubble gradient when present (`gradientBg` or 2nd item in `bgList`).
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
        .or_else(|| kv.get("chat.message.outgoing.bubble.withWallpaper.bgList"))
    {
        if let Some(second) = list_raw.split(',').nth(1) {
            if let Some(c) = parse_ios_color(second) {
                out.insert("chat_outBubbleGradient", c);
            }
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
        &["chat.message.outgoing.primaryText"],
        &["chat_messageTextOut"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.outgoing.secondaryText"],
        &["chat_outTimeText", "chat_outSentClock"],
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
        &["chat_outReplyNameText", "chat_outReplyLine"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.message.outgoingCheck"],
        &["chat_outSentCheck", "chat_outSentCheckRead"],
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
            "chat.serviceMessage.components.withCustomWp.primaryText",
            "chat.serviceMessage.components.withDefaultWp.primaryText",
        ],
        &["chat_serviceText"],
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

    // 11. Chat input panel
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
        &["chat_messagePanelIcons"],
    );
    apply_color(
        &mut out,
        &kv,
        &["chat.inputPanel.panelControlAccent", "chat.inputPanel.actionControlBg"],
        &["chat_messagePanelSend"],
    );

    let mut result = String::with_capacity(out.len() * 34);
    for (k, v) in out {
        result.push_str(k);
        result.push('=');
        result.push_str(&v.to_string());
        result.push('\n');
    }
    Ok(result)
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
        assert_eq!(map.get("chat_wallpaper_gradient_to1"), Some(&(0xFF6B_A587u32 as i32)));
        assert_eq!(map.get("chat_wallpaper_gradient_to2"), Some(&(0xFFD5_D88Du32 as i32)));
        assert_eq!(map.get("chat_wallpaper_gradient_rotation"), Some(&45));
        assert_eq!(map.get("chat_outBubble"), Some(&(0xFFD9_FDD3u32 as i32)));
        assert_eq!(map.get("chat_outBubbleGradient"), Some(&(0xFFC2_F0BCu32 as i32)));
        // Missing input panel inherits Day base palette.
        assert_eq!(map.get("chat_messagePanelText"), Some(&(0xFF00_0000u32 as i32)));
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
    }
}
