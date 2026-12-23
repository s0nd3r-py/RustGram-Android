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
    parse_flat_kv(raw).is_ok()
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

    if !hex.bytes().all(|b| b.is_ascii_hexdigit()) {
        return None;
    }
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
    let cleaned = unquote(raw);
    if cleaned.is_empty() || cleaned.len() > 512 || cleaned.eq_ignore_ascii_case("builtin") {
        return None;
    }

    // A dash can be part of a slug or a signed intensity. Only split pure
    // colour runs, including the dash/tilde notation used in wallpaper links.
    let mut slug = None;
    let mut colors = Vec::with_capacity(4);
    let mut intensity = None;
    let mut rotation = None;
    let mut blur = false;
    let mut motion = false;
    for (index, token) in cleaned.split_whitespace().enumerate() {
        if token.eq_ignore_ascii_case("blur") {
            blur = true;
        } else if token.eq_ignore_ascii_case("motion") {
            motion = true;
        } else if token.split(['-', '~']).all(is_strict_hex_color) {
            for stop in token.split(['-', '~']) {
                if colors.len() == 4 {
                    return None;
                }
                colors.push(parse_ios_color(stop)?);
            }
        } else if index == 0 && token.len() > 8 {
            if token.len() > 256 || !token.bytes().all(|b| b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_')) {
                return None;
            }
            slug = Some(token.to_owned());
        } else if index == 0 && cleaned == token {
            colors.push(parse_ios_color(token)?);
        } else {
            let n = token.parse::<i32>().ok()?;
            if slug.is_some() && intensity.is_none() && colors.len() < 2 {
                intensity = Some(if (-100..=100).contains(&n) { n } else { 50 });
            } else if rotation.is_none() && (0..360).contains(&n) {
                rotation = Some(n);
            } else {
                return None;
            }
        }
    }

    if slug.is_none() && colors.is_empty() {
        return None;
    }

    // Like AndroidUtilities.getWallpaperRotation(angle, false), convert Telegram's
    // top-to-bottom zero to Android's bottom-to-top zero. Mesh gradients have no axis.
    if colors.len() == 2 {
        rotation = Some((rotation.unwrap_or(0) + 180) % 360);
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

/// Telegram's PresentationThemeCoder writes arrays as nested numeric keys.
/// Accept the equivalent inline, YAML and JSON lists used by other editors too.
const MAX_DEPTH: usize = 24;
const MAX_FIELDS: usize = 8_192;
const MAX_PATH: usize = 256;
const MAX_VALUE: usize = 4_096;

fn field_path(prefix: &str, key: &str) -> Result<String, String> {
    if key.is_empty() || prefix.len() + key.len() + 1 > MAX_PATH {
        return Err("Invalid theme key".into());
    }
    if prefix.is_empty() {
        Ok(key.to_owned())
    } else {
        Ok(format!("{prefix}.{key}"))
    }
}

fn parse_flat_kv(raw: &str) -> Result<BTreeMap<String, String>, String> {
    if raw.len() > MAX_THEME_BYTES {
        return Err("Theme file exceeds maximum allowed size".into());
    }
    let text = raw.trim_start_matches('\u{feff}').trim_end();
    if text.is_empty() || text.contains('\0') {
        return Err("Empty or binary theme content".into());
    }
    let mut map = BTreeMap::<String, String>::new();
    if text.trim_start().starts_with('{') {
        let parsed = serde_json::from_str::<serde_json::Value>(text)
            .map_err(|_| "Malformed JSON theme")?;
        flatten_json(&parsed, "", 0, &mut map)?;
    } else {
        let mut stack: Vec<(usize, String)> = Vec::new();
        for line in text.lines() {
            let content = line.trim_start();
            if content.is_empty() || content.starts_with('#') || content.starts_with("//") {
                continue;
            }
            let indent = line[..line.len() - content.len()]
                .bytes()
                .map(|b| if b == b'\t' { 2 } else { 1 })
                .sum::<usize>();
            while stack.last().is_some_and(|(level, _)| *level >= indent) {
                stack.pop();
            }
            if stack.len() > MAX_DEPTH || map.len() >= MAX_FIELDS || content.len() > MAX_VALUE {
                return Err("Theme nesting or field limit exceeded".into());
            }
            let content = strip_inline_comment(content).trim_end();
            let prefix = stack.last().map_or("", |(_, name)| name.as_str());
            if let Some(item) = content.strip_prefix("- ") {
                if !prefix.is_empty() {
                    let list = map.entry(prefix.to_owned()).or_default();
                    if list.len() + item.len() + 1 > MAX_VALUE {
                        return Err("Theme array too long".into());
                    }
                    if !list.is_empty() {
                        list.push(',');
                    }
                    list.push_str(unquote(item));
                }
                continue;
            }
            let Some((key, value)) = content.split_once(':') else {
                continue;
            };
            let path = field_path(prefix, unquote(key))?;
            let value = unquote(value);
            if value.is_empty() {
                stack.push((indent, path));
            } else {
                let value = value.strip_prefix('[').and_then(|v| v.strip_suffix(']')).unwrap_or(value);
                map.insert(path, value.to_owned());
            }
        }
    }
    if !has_theme_fields(&map) {
        return Err("No supported Telegram theme fields".into());
    }
    Ok(map)
}

fn unquote(value: &str) -> &str {
    value.trim().trim_matches(['"', '\'']).trim()
}

fn strip_inline_comment(line: &str) -> &str {
    let mut quote = None;
    for (i, c) in line.char_indices() {
        match c {
            '"' | '\'' if quote.is_none() => quote = Some(c),
            _ if quote == Some(c) => quote = None,
            '#' if quote.is_none() && i > 0 && line.as_bytes()[i - 1].is_ascii_whitespace() => {
                // A leading # can also introduce a hex colour or a gradient stop.
                let token = line[i..].split_whitespace().next().unwrap_or("");
                let token = token.trim_end_matches([',', ']']);
                if !token.split(['-', '~']).all(is_strict_hex_color) && parse_ios_color(token).is_none() {
                    return &line[..i];
                }
            }
            _ => {}
        }
    }
    line
}

fn flatten_json(
    value: &serde_json::Value,
    path: &str,
    depth: usize,
    map: &mut BTreeMap<String, String>,
) -> Result<(), String> {
    use serde_json::Value;
    if depth > MAX_DEPTH || map.len() >= MAX_FIELDS {
        return Err("Theme nesting or field limit exceeded".into());
    }
    match value {
        Value::Object(fields) => {
            for (key, child) in fields {
                flatten_json(child, &field_path(path, key)?, depth + 1, map)?;
            }
        }
        Value::Array(items) => {
            for (index, item) in items.iter().enumerate() {
                flatten_json(item, &field_path(path, &index.to_string())?, depth + 1, map)?;
            }
        }
        Value::Null => {}
        _ => {
            let scalar = value.as_str().map_or_else(|| value.to_string(), str::to_owned);
            if scalar.len() > MAX_VALUE {
                return Err("Theme value too long".into());
            }
            map.insert(path.to_owned(), scalar);
        }
    }
    Ok(())
}

fn explicit_dark(kv: &BTreeMap<String, String>) -> Option<bool> {
    match kv.get("dark")?.trim().to_ascii_lowercase().as_str() {
        "true" | "yes" | "1" => Some(true),
        "false" | "no" | "0" => Some(false),
        _ => None,
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum BaseTheme {
    Classic,
    Day,
    Night,
    NightTinted,
}

impl BaseTheme {
    fn from_fields(kv: &BTreeMap<String, String>) -> Option<Self> {
        match kv.get("basedOn")?.trim().to_ascii_lowercase().as_str() {
            "day" | "light" => Some(Self::Day),
            "classic" | "dayclassic" => Some(Self::Classic),
            "night" | "dark" | "neutralnight" => Some(Self::Night),
            "nighttinted" | "nightaccent" | "tintednight" => Some(Self::NightTinted),
            _ => None,
        }
    }

    fn is_dark(self) -> bool {
        matches!(self, Self::Night | Self::NightTinted)
    }
}

fn has_theme_fields(kv: &BTreeMap<String, String>) -> bool {
    explicit_dark(kv).is_some()
        || BaseTheme::from_fields(kv).is_some()
        || kv.iter().any(|(key, value)| {
            if key == "chat.defaultWallpaper" {
                return value.eq_ignore_ascii_case("builtin") || parse_wallpaper_value(value).is_some();
            }
            matches!(
                key.split_once('.').map(|(prefix, _)| prefix),
                Some("root" | "list" | "chatList" | "chat" | "actionSheet" | "contextMenu" | "intro")
            ) && (value.split(',').any(|s| parse_ios_color(s).is_some())
                || (key == "chat.animateMessageColors" && matches!(value.as_str(), "true" | "false")))
        })
}

fn base_theme(kv: &BTreeMap<String, String>) -> BaseTheme {
    let base = BaseTheme::from_fields(kv);
    let dark = explicit_dark(kv).unwrap_or_else(|| {
        base.map(BaseTheme::is_dark).unwrap_or_else(|| {
            ["chatList.bg", "list.itemBlocksBg", "list.plainBg", "list.blocksBg", "root.navBar.opaqueBackground"]
                .iter()
                .filter_map(|key| parse_ios_color(kv.get(*key)?))
                .find(|&color| (color as u32) >> 24 >= 0xc0)
                .is_some_and(|color| relative_luminance(color) < 0.18)
        })
    });
    base.filter(|base| base.is_dark() == dark)
        .unwrap_or(if dark { BaseTheme::Night } else { BaseTheme::Classic })
}

/// Seeds full Android fallback palette matching Telegram-iOS Day/Dark defaults
/// so partial `.tgios-theme` files never produce invisible text or black holes.
fn seed_base_palette(base: BaseTheme) -> BTreeMap<&'static str, i32> {
    let mut out = BTreeMap::new();
    let entries: &[(&'static str, i32)] = if base.is_dark() {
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
            ("color_red", 0xFFEC_5B5Bu32 as i32),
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
            ("text_RedBold", 0xFFEC_5B5Bu32 as i32),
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
            ("color_red", 0xFFFF_3824u32 as i32),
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
            ("text_RedBold", 0xFFFF_3824u32 as i32),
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
    // Keep the seed consistent across partial exports. An explicit dark flag
    // can deliberately override the brightness of the encoded reference theme.
    match base {
        BaseTheme::Classic => {
            out.insert("chat_wallpaper_gradient_to", 0xff6b_a587u32 as i32);
            out.insert("key_chat_wallpaper_gradient_to2", 0xffd5_d88du32 as i32);
            out.insert("key_chat_wallpaper_gradient_to3", 0xff88_b884u32 as i32);
        }
        BaseTheme::Day => {
            out.insert("chat_wallpaper", 0xffff_ffffu32 as i32);
            out.insert("chat_inBubble", 0xfff1_f1f4u32 as i32);
            out.insert("chat_outBubble", 0xff57_b2e0u32 as i32);
            out.insert("chat_outBubbleGradient", 0xff00_88ffu32 as i32);
            out.insert("chat_outBubbleSelected", 0xff3d_7d9du32 as i32);
            for key in ["chat_messageTextOut", "chat_messageLinkOut", "chat_outSentCheck", "chat_outSentCheckRead"] {
                out.insert(key, 0xffff_ffffu32 as i32);
            }
        }
        BaseTheme::NightTinted => {
            for key in ["windowBackgroundWhite", "actionBarDefault", "dialogBackground", "chat_messagePanelBackground"] {
                out.insert(key, 0xff21_3040u32 as i32);
            }
            out.insert("windowBackgroundGray", 0xff18_232eu32 as i32);
            out.insert("chat_wallpaper", 0xff1b_2836u32 as i32);
            out.insert("chat_wallpaper_gradient_to", 0xff12_1a22u32 as i32);
            out.insert("key_chat_wallpaper_gradient_to2", 0xff1b_2836u32 as i32);
            out.insert("key_chat_wallpaper_gradient_to3", 0xff12_1a22u32 as i32);
            out.insert("chat_inBubble", 0xe621_3040u32 as i32);
            out.insert("chat_outBubble", 0xff5e_8293u32 as i32);
            out.insert("chat_outBubbleGradient", 0xff3c_6796u32 as i32);
        }
        BaseTheme::Night => {}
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

/// A bgList takes precedence over the older bg + gradientBg pair. Never
/// combine unrelated withWp/withoutWp variants into a synthetic gradient.
fn bubble_fill(kv: &BTreeMap<String, String>, prefix: &str) -> Vec<i32> {
    let list = format!("{prefix}.bgList");
    let mut colors: Vec<_> = if let Some(raw) = kv.get(&list) {
        raw.split(',').take(4).filter_map(parse_ios_color).collect()
    } else {
        (0..4)
            .filter_map(|n| parse_ios_color(kv.get(&format!("{list}.{n}"))?))
            .collect()
    };
    if colors.is_empty() {
        if let Some(bg) = kv.get(&format!("{prefix}.bg")).and_then(|s| parse_ios_color(s)) {
            colors.push(bg);
            if let Some(end) = kv.get(&format!("{prefix}.gradientBg")).and_then(|s| parse_ios_color(s)) {
                if end != bg {
                    colors.push(end);
                }
            }
        }
    }
    colors
}

fn apply_bubble(
    out: &mut BTreeMap<&'static str, i32>,
    kv: &BTreeMap<String, String>,
    outgoing: bool,
    plain_background: bool,
) {
    let direction = if outgoing { "outgoing" } else { "incoming" };
    let variants = if plain_background {
        ["withoutWp", "withoutWallpaper", "withWp", "withWallpaper"]
    } else {
        ["withWp", "withWallpaper", "withoutWp", "withoutWallpaper"]
    };
    let variants = variants.map(|name| format!("chat.message.{direction}.bubble.{name}"));
    if let Some(fill) = variants.iter().map(|p| bubble_fill(kv, p)).find(|v| !v.is_empty()) {
        if outgoing {
            let keys = ["chat_outBubble", "chat_outBubbleGradient", "chat_outBubbleGradient2", "chat_outBubbleGradient3"];
            for (i, key) in keys.into_iter().enumerate() {
                if let Some(&color) = fill.get(i) {
                    out.insert(key, color);
                } else {
                    out.remove(key);
                }
            }
        } else {
            // Telegram Android has one incoming fill, but four outgoing stops.
            out.insert("chat_inBubble", fill[0]);
        }
    }
    for (field, incoming_key, outgoing_key) in [
        ("highlightedBg", "chat_inBubbleSelected", "chat_outBubbleSelected"),
        ("shadow.color", "chat_inBubbleShadow", "chat_outBubbleShadow"),
        ("reactionInactiveBg", "chat_inReactionButtonBackground", "chat_outReactionButtonBackground"),
        ("reactionInactiveFg", "chat_inReactionButtonText", "chat_outReactionButtonText"),
        ("reactionActiveFg", "chat_inReactionButtonTextSelected", "chat_outReactionButtonTextSelected"),
    ] {
        let color = variants.iter().find_map(|p| parse_ios_color(kv.get(&format!("{p}.{field}"))?));
        if let Some(color) = color {
            out.insert(if outgoing { outgoing_key } else { incoming_key }, color);
        }
    }
}

/// Converts a Telegram iOS `.tgios-theme` string into a valid Android `.attheme` string.
pub fn convert_ios_theme_to_attheme(raw: &str) -> Result<String, String> {
    let kv = parse_flat_kv(raw)?;
    let base = base_theme(&kv);
    let is_dark = base.is_dark();
    let mut out = seed_base_palette(base);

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

    // 3. Android surfaces are opaque. Composite translucent iOS rows once,
    // retaining the original alpha on controls, bubbles and text.
    if let Some(bg) = first_color(&kv, &["list.blocksBg"]) {
        let bg = alpha_blend(bg, out["windowBackgroundGray"]);
        out.insert("windowBackgroundGray", bg);
        out.insert("graySection", bg);
    }
    if let Some(item) = first_color(&kv, &["list.itemBlocksBg", "list.plainBg"]) {
        out.insert("windowBackgroundWhite", alpha_blend(item, out["windowBackgroundGray"]));
    }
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
        &["color_red", "text_RedRegular"],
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
        &["text_RedBold"],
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
    if let Some(bg) = first_color(&kv, &["chatList.bg"]) {
        out.insert("windowBackgroundWhite", alpha_blend(bg, out["windowBackgroundWhite"]));
    } else if let Some(item) = first_color(&kv, &["chatList.itemBg"]) {
        if (item as u32) >> 24 == 0xff {
            out.insert("windowBackgroundWhite", item);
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
    let mut custom_wallpaper = false;
    if let Some(wp_raw) = kv.get("chat.defaultWallpaper") {
        if let Some(wp) = parse_wallpaper_value(wp_raw) {
            custom_wallpaper = true;
            // A custom wallpaper replaces *all* stops in the reference theme.
            for key in [
                "chat_wallpaper",
                "chat_wallpaper_gradient_to",
                "key_chat_wallpaper_gradient_to2",
                "key_chat_wallpaper_gradient_to3",
                "chat_wallpaper_gradient_rotation",
            ] {
                out.remove(key);
            }
            if let Some(link) = build_wls_url(&wp) {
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

    // 8. Telegram's Day theme uses the plain white wallpaper variant.
    let plain_background = out.get("chat_wallpaper") == Some(&-1)
        && !out.contains_key("chat_wallpaper_gradient_to");
    apply_bubble(&mut out, &kv, false, plain_background);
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

    // 9. Outgoing bubbles and optional animated gradient.
    apply_bubble(&mut out, &kv, true, plain_background);
    if let Some(value) = kv.get("chat.animateMessageColors") {
        let animated = value.eq_ignore_ascii_case("true") || value == "1";
        out.insert("chat_outBubbleGradientAnimated", if animated { 1 } else { 0 });
    }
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

    // 10. Prefer the service palette for the selected wallpaper.
    let service_variants = if custom_wallpaper {
        ["withCustomWp", "withDefaultWp"]
    } else {
        ["withDefaultWp", "withCustomWp"]
    };
    let date_keys = if plain_background {
        ["chat.serviceMessage.dateText.withoutWp", "chat.serviceMessage.dateText.withWp"]
    } else {
        ["chat.serviceMessage.dateText.withWp", "chat.serviceMessage.dateText.withoutWp"]
    };
    for (field, android_keys) in [
        ("bg", &["chat_serviceBackground"][..]),
        ("dateFillFloat", &["chat_serviceBackgroundSelected"][..]),
        ("primaryText", &["chat_serviceText", "chat_serviceIcon", "chat_serviceLink"][..]),
    ] {
        let color = service_variants.iter().find_map(|variant| {
            parse_ios_color(kv.get(&format!("chat.serviceMessage.components.{variant}.{field}"))?)
        });
        if let Some(c) = color.or_else(|| {
            if field == "primaryText" { first_color(&kv, &date_keys) } else { None }
        }) {
            for &key in android_keys {
                out.insert(key, c);
            }
        }
    }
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
        if plain_background {
            &["chat.inputPanel.panelBgNoWallpaper", "chat.inputPanel.panelBg"]
        } else {
            &["chat.inputPanel.panelBg", "chat.inputPanel.panelBgNoWallpaper"]
        },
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

fn relative_luminance(argb: i32) -> f32 {
    crate::theme_engine::relative_luminance(argb as u32)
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
    let underlay = if matches!(bg_key, "chat_inBubble" | "chat_outBubble" | "chat_messagePanelBackground") {
        out.get("chat_wallpaper").or_else(|| out.get("windowBackgroundWhite"))
    } else {
        out.get("windowBackgroundWhite")
    };
    let effective_bg = alpha_blend(bg, underlay.copied().unwrap_or(bg));
    let cur_alpha = (fg as u32) >> 24;
    let composed = alpha_blend(fg, effective_bg);
    if contrast_ratio(composed, effective_bg) >= min_ratio {
        return;
    }
    // Choose the endpoint with the highest attainable contrast.
    let target = if relative_luminance(effective_bg) < 0.179 {
        0xFFFF_FFFFu32 as i32
    } else {
        0xFF00_0000u32 as i32
    };
    let out_alpha = cur_alpha.max(min_alpha);
    // Only increase opacity if alpha is itself limiting contrast.
    let mut fixed = target;
    for alpha in [cur_alpha, out_alpha, 255] {
        if contrast_ratio(alpha_blend(mix_rgb(fg, target, 1.0, alpha), effective_bg), effective_bg) < min_ratio {
            continue;
        }
        for step in 0..=20 {
            let candidate = mix_rgb(fg, target, step as f32 / 20.0, alpha);
            if contrast_ratio(alpha_blend(candidate, effective_bg), effective_bg) >= min_ratio {
                fixed = candidate;
                break;
            }
        }
        break;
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
    fn handles_numbered_swift_arrays_and_prefers_the_active_wallpaper_variant() {
        let input = r#"
basedOn: day
chat:
  animateMessageColors: true
  message:
    outgoing:
      bubble:
        withoutWp:
          bg: 000000
          bgList:
            2: 334455
            0: 80112233
            1: 223344
          reactionInactiveFg: 99123456
          shadow:
            color: 33112233
        withWp:
          bg: ffffff
  inputPanel:
    panelBg: 555555
    panelBgNoWallpaper: ddf0f0f0
"#;
        let map = parse_attheme(&convert_ios_theme_to_attheme(input).unwrap());
        assert_eq!(map["chat_outBubble"], 0x8011_2233u32 as i32);
        assert_eq!(map["chat_outBubbleGradient"], 0xff22_3344u32 as i32);
        assert_eq!(map["chat_outBubbleGradient2"], 0xff33_4455u32 as i32);
        assert!(!map.contains_key("chat_outBubbleGradient3"));
        assert_eq!(map["chat_outBubbleGradientAnimated"], 1);
        assert_eq!(map["chat_outBubbleShadow"], 0x3311_2233);
        assert_eq!(map["chat_outReactionButtonText"], 0x9912_3456u32 as i32);
        assert_eq!(map["chat_messagePanelBackground"], 0xddf0_f0f0u32 as i32);
    }

    #[test]
    fn accepts_json_and_yaml_color_lists_with_alpha_and_comments() {
        let inputs = [
            r##"{"basedOn":"night","chat":{"message":{"outgoing":{"bubble":{"withWp":{"bgList":["#c0112233", "#223344"]}}}}}}"##,
            "\u{feff}basedOn: night\nchat.message.outgoing.bubble.withWp.bgList:\n  - #c0112233\n  - #223344 # stop\n",
            "basedOn: night\nchat.message.outgoing.bubble.withWp.bgList: [#c0112233, #223344]",
        ];
        for input in inputs {
            let map = parse_attheme(&convert_ios_theme_to_attheme(input).unwrap());
            assert_eq!(map["chat_outBubble"], 0xc011_2233u32 as i32);
            assert_eq!(map["chat_outBubbleGradient"], 0xff22_3344u32 as i32);
        }
    }

    #[test]
    fn distinguishes_all_references_and_respects_explicit_dark_before_inference() {
        for (source, expected) in [
            ("basedOn: day", BaseTheme::Day),
            ("basedOn: classic", BaseTheme::Classic),
            ("basedOn: NightTinted", BaseTheme::NightTinted),
            ("basedOn: night", BaseTheme::Night),
            ("basedOn: Day\ndark: true", BaseTheme::Night),
            ("basedOn: night\ndark: false", BaseTheme::Classic),
            ("chatList.bg: #171717", BaseTheme::Night),
            ("chatList.bg: #fafafa", BaseTheme::Classic),
        ] {
            assert_eq!(base_theme(&parse_flat_kv(source).unwrap()), expected, "{source}");
        }
        let input = "basedOn: night\nroot.navBar.background: 000000\nroot.navBar.primaryText: 80ffffff";
        let map = parse_attheme(&convert_ios_theme_to_attheme(input).unwrap());
        assert_eq!(map["actionBarDefaultTitle"], 0x80ff_ffffu32 as i32);
    }

    #[test]
    fn explicit_fills_remove_all_obsolete_reference_stops() {
        let source = "basedOn: nightTinted\nchat.defaultWallpaper: 102030\nchat.message.outgoing.bubble.withWp.bg: 222222";
        let map = parse_attheme(&convert_ios_theme_to_attheme(source).unwrap());
        assert_eq!(map["chat_wallpaper"], 0xff10_2030u32 as i32);
        assert!(!map.keys().any(|key| key.contains("wallpaper_gradient")));
        assert!(!map.contains_key("chat_outBubbleGradient"));

        let source = "basedOn: classic\nchat.defaultWallpaper: #332211-ccbbaa 0";
        let map = parse_attheme(&convert_ios_theme_to_attheme(source).unwrap());
        assert_eq!(map["chat_wallpaper_gradient_to"], 0xffcc_bbaau32 as i32);
        assert_eq!(map["chat_wallpaper_gradient_rotation"], 180);
        assert!(!map.contains_key("key_chat_wallpaper_gradient_to2"));
    }

    #[test]
    fn linear_wallpapers_use_android_angles_with_and_without_a_pattern() {
        for angle in (0..360).step_by(45) {
            let android = (angle + 180) % 360;
            let input = format!("chat.defaultWallpaper: 123456 abcdef {angle}");
            let map = parse_attheme(&convert_ios_theme_to_attheme(&input).unwrap());
            assert_eq!(map["chat_wallpaper_gradient_rotation"], android);

            let input = format!("chat.defaultWallpaper: pattern_1 123456 -20 abcdef {angle} motion");
            let output = convert_ios_theme_to_attheme(&input).unwrap();
            assert!(output.contains(&format!("&bg_color=123456-abcdef&rotation={android}&mode=motion")));
        }
        assert_eq!(parse_wallpaper_value("123456 abcdef").unwrap().rotation, Some(180));
        assert_eq!(parse_wallpaper_value("123456").unwrap().rotation, None);
    }

    #[test]
    fn keeps_signed_pattern_intensity_and_rejects_non_slug_characters() {
        for intensity in [-75, 0, 75] {
            let input = format!("chat.defaultWallpaper: a-b_c-d_001 223344 {intensity} 567890 678901 abcdef 270 motion");
            let output = convert_ios_theme_to_attheme(&input).unwrap();
            assert!(output.contains(&format!("slug=a-b_c-d_001&intensity={intensity}&bg_color=223344~567890~678901~abcdef&rotation=270&mode=motion")));
        }
        for invalid in ["myWallpaper&other=1", "example.com/a.png", "abcde?slug=test", "../images/wall"] {
            assert!(parse_wallpaper_value(invalid).is_none());
        }
    }

    #[test]
    fn rejects_malformed_or_unbounded_input() {
        for input in ["{\"chat\":[", "{\"dark\":true,}", "foo: abc", "list: abc", "name: hello", "dark: true\0"] {
            assert!(convert_ios_theme_to_attheme(input).is_err(), "{input:?}");
        }
        let nested = format!("{{\"dark\":true,\"chat\":{}0{}}}", "[".repeat(MAX_DEPTH), "]".repeat(MAX_DEPTH));
        assert!(convert_ios_theme_to_attheme(&nested).is_err());
        let oversized = format!("dark: true\n{}", "x".repeat(MAX_THEME_BYTES));
        assert!(convert_ios_theme_to_attheme(&oversized).is_err());
        assert_eq!(parse_ios_color("+12345"), None);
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
