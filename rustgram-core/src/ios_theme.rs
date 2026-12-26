//! Native Telegram iOS (`.tgios-theme`) parser and converter to Android `.attheme`.
//!
//! Field schema matches `TelegramMessenger/Telegram-iOS`
//! `submodules/TelegramPresentationData/Sources/PresentationThemeCodable.swift`,
//! `DefaultDayPresentationTheme.swift`, and `DefaultDarkPresentationTheme.swift`.

use std::collections::BTreeMap;

#[path = "ios_theme_palette.rs"]
mod palette;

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
    let rgb = token.split_once(':').map_or(token, |(color, _)| color);
    let hex = rgb.strip_prefix('#').unwrap_or(rgb);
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
/// - "builtin" -> bundled wallpaper with the classic reference colors
/// - `"RRGGBB"` / `"AARRGGBB"` -> solid color
/// - `"c1 c2 [c3] [c4] [rotation] [motion] [blur]"` -> gradient
/// - `"<slug> [c1] [intensity] [c2] [c3] [c4] [rotation] [motion] [blur]"` -> cloud/pattern wallpaper
fn parse_wallpaper_value(raw: &str) -> Option<ParsedWallpaper> {
    let cleaned = unquote(raw);
    let cleaned = if cleaned.eq_ignore_ascii_case("builtin") {
        palette::WALLPAPERS[BaseTheme::Classic as usize]
    } else {
        cleaned
    };
    if cleaned.is_empty() || cleaned.len() > 512 {
        return None;
    }

    // A dash can be part of a slug or a signed intensity. Only split pure
    // colour runs, including the dash/tilde notation used in wallpaper links.
    let mut slug = None;
    let mut colors = Vec::with_capacity(4);
    let mut numbers = Vec::with_capacity(2);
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
        } else if index == 0 && cleaned == token && parse_ios_color(token).is_some() {
            colors.push(parse_ios_color(token)?);
        } else if index == 0 && token.len() > 3 {
            if token.len() > 256
                || !token
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_'))
            {
                return None;
            }
            slug = Some(token.to_owned());
        } else {
            if token.len() > 4 || numbers.len() == 2 {
                return None;
            }
            numbers.push(token.parse::<i32>().ok()?);
        }
    }
    if slug.is_none()
        && (colors.is_empty() || (colors.len() == 1 && cleaned.split_whitespace().count() > 1))
    {
        return None;
    }
    // The Swift encoder omits intensity for linear wallpapers, while the
    // decoder also accepts two numbers (intensity then rotation).
    let (intensity, mut rotation) = if slug.is_some() {
        let strength = numbers
            .first()
            .map(|&n| if (-100..=100).contains(&n) { n } else { 50 });
        (strength, numbers.get(1).copied())
    } else {
        (None, numbers.last().copied())
    };
    if rotation.is_some_and(|n| !(0..360).contains(&n)) {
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
        let parsed =
            serde_json::from_str::<serde_json::Value>(text).map_err(|_| "Malformed JSON theme")?;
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
                let value = value
                    .strip_prefix('[')
                    .and_then(|v| v.strip_suffix(']'))
                    .unwrap_or(value);
                map.insert(path, value.to_owned());
            }
        }
    }
    normalize_keys(&mut map);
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
                if !token.split(['-', '~']).all(is_strict_hex_color)
                    && parse_ios_color(token).is_none()
                {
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
            let scalar = value
                .as_str()
                .map_or_else(|| value.to_string(), str::to_owned);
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

type Fields = BTreeMap<String, String>;
type AndroidColors = BTreeMap<&'static str, i32>;

// Normalize pre-v2 input field names and older editor spellings once. A native
// CodingKey wins regardless of the order in which the two names occurred.
fn normalize_keys(fields: &mut Fields) {
    let mut aliases = Vec::new();
    for key in fields.keys() {
        let canonical = match key.as_str() {
            "wallpaper" => "chat.defaultWallpaper".to_owned(),
            "chat.inputPanel.inputText"
            | "chat.inputPanel.inputPlaceholder"
            | "chat.inputPanel.inputControl"
            | "chat.inputPanel.panelControl" => format!("{key}_v2"),
            _ if key.contains(".withWallpaper.") => key.replace(".withWallpaper.", ".withWp."),
            _ if key.contains(".withoutWallpaper.") => {
                key.replace(".withoutWallpaper.", ".withoutWp.")
            }
            _ => continue,
        };
        aliases.push((key.clone(), canonical));
    }
    for (alias, canonical) in aliases {
        if let Some(value) = fields.remove(&alias) {
            fields.entry(canonical).or_insert(value);
        }
    }
}

fn has_theme_fields(kv: &Fields) -> bool {
    explicit_dark(kv).is_some()
        || BaseTheme::from_fields(kv).is_some()
        || wallpaper_override(kv).is_some()
        || kv.iter().any(|(key, value)| {
            if key == "chat.animateMessageColors" {
                return matches!(value.as_str(), "true" | "false");
            }
            if let Some((prefix, _)) = key.split_once(".bgList") {
                return matches!(
                    prefix,
                    "chat.message.incoming.bubble.withWp"
                        | "chat.message.incoming.bubble.withoutWp"
                        | "chat.message.outgoing.bubble.withWp"
                        | "chat.message.outgoing.bubble.withoutWp"
                ) && color_list(kv, &format!("{prefix}.bgList")).is_some();
            }
            palette::COLORS
                .binary_search_by_key(&key.as_str(), |&(name, _)| name)
                .is_ok()
                && parse_ios_color(value).is_some()
        })
}

fn base_theme(kv: &Fields) -> BaseTheme {
    // Swift decodes the reference independently of the dark appearance flag.
    if let Some(base) = BaseTheme::from_fields(kv) {
        return base;
    }
    let dark = explicit_dark(kv).unwrap_or_else(|| {
        [
            "chatList.bg",
            "list.itemBlocksBg",
            "list.plainBg",
            "list.blocksBg",
            "root.navBar.opaqueBackground",
        ]
        .iter()
        .filter_map(|key| parse_ios_color(kv.get(*key)?))
        .find(|&color| (color as u32) >> 24 >= 0xc0)
        .is_some_and(|color| relative_luminance(color) < 0.18)
    });
    if dark {
        BaseTheme::Night
    } else {
        BaseTheme::Classic
    }
}

struct Palette<'a> {
    // These paths are generated from Swift CodingKeys, not the (sometimes
    // different) internal property names of PresentationTheme.
    colors: BTreeMap<&'static str, i32>,
    fields: &'a Fields,
}

impl<'a> Palette<'a> {
    fn new(base: BaseTheme, fields: &'a Fields) -> Self {
        let mut colors: BTreeMap<_, _> = palette::COLORS
            .iter()
            .map(|&(name, defaults)| (name, defaults[base as usize] as i32))
            .collect();
        let explicit = |key: &str| fields.get(key).and_then(|s| parse_ios_color(s));
        // PresentationThemeDecodingContainer looks in the source document
        // for a fallback path *before* consulting the reference theme.
        for &(key, fallback) in palette::FALLBACKS {
            if let Some(value) = explicit(fallback) {
                colors.insert(key, value);
            }
        }
        for (name, color) in &mut colors {
            if let Some(value) = explicit(name) {
                *color = value;
            }
        }
        Self { colors, fields }
    }

    fn explicit(&self, name: &str) -> Option<i32> {
        self.fields.get(name).and_then(|s| parse_ios_color(s))
    }

    fn color(&self, name: &str) -> i32 {
        self.colors[name]
    }

    // Android sometimes has a single surface where iOS offers translucent
    // and opaque alternatives. Prefer an explicit match over either default.
    fn pick(&self, names: &[&str]) -> i32 {
        names
            .iter()
            .find_map(|name| self.explicit(name))
            .unwrap_or_else(|| self.color(names[0]))
    }
}

// Check the entire array. A missing or invalid stop must not shift every
// following color, or splice stops from a different wallpaper variant.
fn color_list(kv: &Fields, path: &str) -> Option<Vec<i32>> {
    let mut colors = Vec::with_capacity(4);
    if let Some(raw) = kv.get(path) {
        for value in raw.split(',') {
            if colors.len() == 4 {
                return None;
            }
            colors.push(parse_ios_color(value)?);
        }
    } else {
        let prefix = format!("{path}.");
        for (key, value) in kv.range(prefix.clone()..) {
            let Some(index) = key.strip_prefix(&prefix) else {
                break;
            };
            if colors.len() == 4 || index != colors.len().to_string() {
                return None;
            }
            colors.push(parse_ios_color(value)?);
        }
    }
    (!colors.is_empty()).then_some(colors)
}

fn wallpaper_override(kv: &Fields) -> Option<ParsedWallpaper> {
    kv.get("chat.defaultWallpaper")
        .and_then(|s| parse_wallpaper_value(s))
}

fn apply_wallpaper(out: &mut AndroidColors, wp: &ParsedWallpaper) -> Option<String> {
    if let Some(link) = build_wls_url(wp) {
        return Some(link);
    }
    for (name, value) in [
        ("chat_wallpaper", wp.color),
        ("chat_wallpaper_gradient_to", wp.gradient1),
        ("key_chat_wallpaper_gradient_to2", wp.gradient2),
        ("key_chat_wallpaper_gradient_to3", wp.gradient3),
        ("chat_wallpaper_gradient_rotation", wp.rotation),
    ] {
        if let Some(value) = value {
            out.insert(name, value);
        }
    }
    None
}

// The right-hand side uses serialized .attheme names from ThemeColors.java.
// Order in a source group is the preference for a shared Android color.
#[rustfmt::skip]
static MAPPING: &[(&[&str], &[&str])] = &[
    (&["root.navBar.primaryText"], &["actionBarDefaultTitle", "actionBarDefaultArchivedTitle", "profile_title", "chat_topPanelTitle"]),
    (&["root.navBar.secondaryText"], &["actionBarDefaultSubtitle", "profile_status", "chat_topPanelMessage", "actionBarTabUnactiveText", "profile_tabText"]),
    (&["root.navBar.button", "root.navBar.control"], &["actionBarDefaultIcon", "actionBarDefaultArchivedIcon", "chat_topPanelClose", "chat_replyPanelClose"]),
    (&["root.navBar.accentText"], &["actionBarTabActiveText", "actionBarTabLine", "profile_tabSelectedText", "profile_tabSelectedLine", "chat_topPanelLine", "chat_replyPanelLine", "chat_replyPanelName"]),
    (&["root.searchBar.inputText"], &["actionBarDefaultSearch", "dialogSearchText"]),
    (&["root.searchBar.inputPlaceholderText"], &["actionBarDefaultSearchPlaceholder", "dialogSearchHint"]),
    (&["root.searchBar.inputFill"], &["dialogSearchBackground"]),
    (&["root.searchBar.inputIcon"], &["dialogSearchIcon"]),
    (&["root.tabBar.badgeBackground"], &["chats_tabUnreadActiveBackground"]),
    (&["list.primaryText"], &["windowBackgroundWhiteBlackText"]),
    (&["list.secondaryText"], &["windowBackgroundWhiteGrayText", "windowBackgroundWhiteGrayText2", "key_graySectionText"]),
    (&["list.disabledText"], &["windowBackgroundWhiteGrayText4"]),
    (&["list.accent"], &["windowBackgroundWhiteBlueText", "windowBackgroundWhiteBlueText2", "windowBackgroundWhiteBlueText3", "windowBackgroundWhiteBlueText4", "windowBackgroundWhiteBlueText5", "windowBackgroundWhiteBlueText6", "windowBackgroundWhiteBlueText7", "windowBackgroundWhiteBlueButton", "windowBackgroundChecked", "windowBackgroundWhiteBlueIcon", "windowBackgroundWhiteLinkText", "windowBackgroundWhiteValueText", "dialogTextBlue", "dialogTextBlue2", "dialogFloatingButton", "dialogCheckboxSquareBackground", "checkboxSquareBackground", "switch2TrackChecked", "featuredStickers_addButton", "featuredStickers_addButton2", "featuredStickers_addButtonPressed", "chats_actionBackground", "chats_actionPressedBackground", "radioBackgroundChecked", "player_progress", "profile_verifiedBackground"]),
    (&["list.itemHighlightedBg", "list.highlighted"], &["listSelectorSDK21"]),
    (&["list.sectionHeaderText"], &["windowBackgroundWhiteBlueHeader"]),
    (&["list.freeMonoIcon"], &["windowBackgroundWhiteGrayIcon"]),
    (&["list.freeTextSuccess"], &["windowBackgroundWhiteGreenText", "windowBackgroundWhiteGreenText2"]),
    (&["list.destructive", "list.freeTextError"], &["color_red", "text_RedRegular"]),
    (&["list.blocksSeparator", "list.plainSeparator"], &["divider"]),
    (&["list.switch.frame"], &["switchTrack", "switchTrackBlue"]),
    (&["list.switch.positive"], &["switchTrackChecked", "switchTrackBlueChecked"]),
    (&["list.check.bg"], &["checkbox"]),
    (&["list.check.fg"], &["checkboxCheck"]),
    (&["list.check.stroke"], &["radioBackground"]),
    (&["actionSheet.opaqueItemBg", "actionSheet.itemBg"], &["dialogBackground"]),
    (&["actionSheet.opaqueItemHighlightedBg", "actionSheet.itemHighlightedBg"], &["dialogBackgroundGray"]),
    (&["actionSheet.opaqueItemSeparator"], &["dialogShadowLine"]),
    (&["actionSheet.primaryText"], &["dialogTextBlack"]),
    (&["actionSheet.secondaryText"], &["dialogTextGray2", "dialogIcon"]),
    (&["actionSheet.standardActionText", "actionSheet.controlAccent"], &["dialogButton", "dialogTextLink"]),
    (&["actionSheet.destructiveActionText"], &["text_RedBold"]),
    (&["contextMenu.background"], &["actionBarDefaultSubmenuBackground"]),
    (&["contextMenu.primary"], &["actionBarDefaultSubmenuItem", "actionBarDefaultSubmenuItemIcon"]),
    (&["contextMenu.itemSeparator", "contextMenu.sectionSeparator"], &["actionBarDefaultSubmenuSeparator"]),
    (&["chatList.pinnedItemBg"], &["chats_pinnedOverlay"]),
    (&["chatList.title"], &["chats_name"]),
    (&["chatList.secretTitle"], &["chats_secretName"]),
    (&["chatList.secretIcon"], &["chats_secretIcon"]),
    (&["chatList.messageText"], &["chats_message"]),
    (&["chatList.authorName"], &["chats_nameMessage"]),
    (&["chatList.dateText"], &["chats_date"]),
    (&["chatList.messageDraftText"], &["chats_draft"]),
    (&["chatList.checkmark"], &["chats_sentCheck", "chats_sentReadCheck"]),
    (&["chatList.pendingIndicator"], &["chats_sentClock"]),
    (&["chatList.failedFill"], &["chats_sentError"]),
    (&["chatList.failedFg"], &["chats_sentErrorIcon"]),
    (&["chatList.muteIcon"], &["chats_muteIcon"]),
    (&["chatList.pinnedBadge"], &["chats_pinnedIcon"]),
    (&["chatList.unreadBadgeActiveBg"], &["chats_unreadCounter"]),
    (&["chatList.unreadBadgeActiveText"], &["chats_unreadCounterText"]),
    (&["chatList.unreadBadgeInactiveBg"], &["chats_unreadCounterMuted", "chats_tabUnreadUnactiveBackground"]),
    (&["chatList.onlineDot"], &["chats_onlineCircle"]),
    (&["chatList.verifiedIconBg"], &["chats_verifiedBackground"]),
    (&["chatList.verifiedIconFg"], &["chats_verifiedCheck"]),
    (&["chatList.pinnedArchiveAvatar.background.bottom", "chatList.pinnedArchiveAvatar.background.top"], &["chats_archivePinBackground"]),
    (&["chatList.unpinnedArchiveAvatar.background.bottom", "chatList.unpinnedArchiveAvatar.background.top"], &["chats_archiveBackground"]),
    (&["chatList.pinnedArchiveAvatar.foreground", "chatList.unpinnedArchiveAvatar.foreground"], &["chats_archiveIcon"]),
    (&["chat.message.incoming.primaryText"], &["chat_messageTextIn", "chat_inReplyMessageText"]),
    (&["chat.message.incoming.secondaryText"], &["chat_inTimeText", "chat_inViews", "chat_inMenu", "chat_inReplyMediaMessageText"]),
    (&["chat.message.incoming.linkText"], &["chat_messageLinkIn"]),
    (&["chat.message.incoming.accentText"], &["chat_inReplyNameText", "chat_inReplyLine", "chat_inForwardedNameText", "chat_inViaBotNameText", "chat_inSiteNameText", "chat_inContactNameText", "chat_inPreviewLine"]),
    (&["chat.message.incoming.mediaActiveControl", "chat.message.incoming.accentControl"], &["chat_inLoader", "chat_inAudioSeekbarFill", "chat_inVoiceSeekbarFill", "chat_inAudioProgress"]),
    (&["chat.message.incoming.mediaInactiveControl"], &["chat_inAudioSeekbar", "chat_inVoiceSeekbar"]),
    (&["chat.message.incoming.fileTitle"], &["chat_inFileNameText", "chat_inAudioTitleText"]),
    (&["chat.message.incoming.fileDescription"], &["chat_inFileInfoText", "chat_inAudioPerfomerText"]),
    (&["chat.message.incoming.fileDuration"], &["chat_inAudioDurationText"]),
    (&["chat.message.incoming.textSelection"], &["chat_inTextSelectionHighlight", "chat_textSelectBackground"]),
    (&["chat.message.incoming.textSelectionKnob"], &["chat_TextSelectionCursor"]),
    (&["chat.message.outgoing.primaryText"], &["chat_messageTextOut", "chat_outReplyMessageText"]),
    (&["chat.message.outgoing.secondaryText"], &["chat_outTimeText", "chat_outSentClock", "chat_outViews", "chat_outMenu", "chat_outReplyMediaMessageText"]),
    (&["chat.message.outgoing.linkText"], &["chat_messageLinkOut"]),
    (&["chat.message.outgoing.accentText"], &["chat_outReplyNameText", "chat_outReplyLine", "chat_outForwardedNameText", "chat_outViaBotNameText", "chat_outSiteNameText", "chat_outContactNameText", "chat_outPreviewLine"]),
    (&["chat.message.outgoing.mediaActiveControl", "chat.message.outgoing.accentControl"], &["chat_outLoader", "chat_outAudioSeekbarFill", "chat_outVoiceSeekbarFill", "chat_outAudioProgress"]),
    (&["chat.message.outgoing.mediaInactiveControl"], &["chat_outAudioSeekbar", "chat_outVoiceSeekbar"]),
    (&["chat.message.outgoing.fileTitle"], &["chat_outFileNameText", "chat_outAudioTitleText"]),
    (&["chat.message.outgoing.fileDescription"], &["chat_outFileInfoText", "chat_outAudioPerfomerText"]),
    (&["chat.message.outgoing.fileDuration"], &["chat_outAudioDurationText"]),
    (&["chat.message.outgoing.textSelection"], &["chat_outTextSelectionHighlight"]),
    (&["chat.message.outgoing.textSelectionKnob"], &["chat_outTextSelectionCursor"]),
    (&["chat.message.outgoingCheck"], &["chat_outSentCheck", "chat_outSentCheckRead"]),
    (&["chat.message.mediaDateAndStatusBg"], &["chat_mediaTimeBackground"]),
    (&["chat.message.mediaDateAndStatusText"], &["chat_mediaTimeText", "chat_mediaSentCheck", "chat_mediaSentClock", "chat_mediaViews", "chat_mediaMenu"]),
    (&["chat.serviceMessage.unreadBarBg"], &["chat_unreadMessagesStartBackground"]),
    (&["chat.serviceMessage.unreadBarText"], &["chat_unreadMessagesStartText"]),
    (&["chat.inputPanel.panelSeparator"], &["chat_messagePanelShadow"]),
    (&["chat.inputPanel.inputText_v2"], &["chat_messagePanelText"]),
    (&["chat.inputPanel.inputPlaceholder_v2"], &["chat_messagePanelHint"]),
    (&["chat.inputPanel.panelControl_v2"], &["chat_messagePanelIcons", "chat_replyPanelIcons"]),
    (&["chat.inputPanel.actionControlBg", "chat.inputPanel.panelControlAccent"], &["chat_messagePanelSend"]),
    (&["chat.inputPanel.panelControlAccent"], &["chat_messagePanelCursor"]),
    (&["chat.inputPanel.mediaRecordDot"], &["chat_recordedVoiceDot"]),
    (&["chat.inputPanel.mediaRecordControl.button"], &["chat_messagePanelVoiceBackground", "chat_messagePanelVoicePressed"]),
    (&["chat.inputMediaPanel.stickersBg", "chat.inputMediaPanel.gifsBg"], &["chat_emojiPanelBackground"]),
    (&["chat.inputMediaPanel.panelSeparator"], &["chat_emojiPanelShadowLine"]),
    (&["chat.inputMediaPanel.panelIcon"], &["chat_emojiPanelIcon", "chat_emojiSearchIcon", "chat_emojiPanelEmptyText"]),
    (&["chat.inputMediaPanel.stickersSearchBg"], &["chat_emojiSearchBackground"]),
    (&["chat.inputButtonPanel.buttonBg"], &["chat_botKeyboardButtonBackground"]),
    (&["chat.inputButtonPanel.buttonHighlightedBg"], &["chat_botKeyboardButtonBackgroundPressed"]),
    (&["chat.inputButtonPanel.buttonText"], &["chat_botKeyboardButtonText"]),
    (&["chat.historyNav.bg"], &["chat_goDownButton"]),
    (&["chat.historyNav.badgeBg"], &["chat_goDownButtonCounterBackground"]),
    (&["chat.historyNav.badgeText"], &["chat_goDownButtonCounter"]),
    (&["root.tabBar.selectedIcon"], &["glass_tabSelected"]),
    (&["root.tabBar.selectedText"], &["glass_tabSelectedText"]),
    (&["root.tabBar.icon"], &["glass_tabUnselected"]),
    (&["root.tabBar.badgeText"], &["chats_tabBadgeText"]),
    (&["chatList.itemSelectedBg"], &["chats_tabletSelectedOverlay"]),
    (&["chatList.itemSeparator"], &["chats_separator"]),
    (&["chat.message.deliveryFailed.bg"], &["chat_sentError"]),
    (&["chat.message.deliveryFailed.fg"], &["chat_sentErrorIcon"]),
    (&["chat.inputPanel.inputBg"], &["chat_messageInputBackground"]),
    (&["chat.inputPanel.inputControl_v2"], &["chat_messagePanelCancelInlineBot"]),
    (&["chat.inputPanel.inputStroke"], &["chat_compact_inputGlassOutline"]),
    (&["chat.inputPanel.panelControlDestructive"], &["chat_messagePanelVoiceDelete"]),
];

fn apply_bubble(out: &mut AndroidColors, p: &Palette<'_>, outgoing: bool, plain: bool) {
    let direction = if outgoing { "outgoing" } else { "incoming" };
    let variant = if plain { "withoutWp" } else { "withWp" };
    let prefix = format!("chat.message.{direction}.bubble.{variant}");
    let mut fill = color_list(p.fields, &format!("{prefix}.bgList")).unwrap_or_else(|| {
        let mut first = p.color(&format!("{prefix}.bg"));
        let mut last = p.color(&format!("{prefix}.gradientBg"));
        // PresentationThemeBubbleColorComponents.init(from:) makes *only*
        // legacy gradients with different RGB components fully opaque.
        if (first ^ last) & 0xffffff != 0 {
            first |= 0xff00_0000u32 as i32;
            last |= 0xff00_0000u32 as i32;
        }
        vec![first, last]
    });
    if fill.iter().all(|&c| c == fill[0]) {
        fill.truncate(1);
    }
    let animated = fill.len() >= 3
        && p.fields
            .get("chat.animateMessageColors")
            .is_some_and(|s| s == "true");
    // MessageDrawable builds its vertical shader from the final gradient
    // stop down to the base. MotionBackgroundDrawable takes natural order.
    if !animated {
        fill.reverse();
    }
    let keys = if outgoing {
        [
            "chat_outBubble",
            "chat_outBubbleGradient",
            "chat_outBubbleGradient2",
            "chat_outBubbleGradient3",
        ]
    } else {
        [
            "chat_inBubble",
            "chat_inBubbleGradient",
            "chat_inBubbleGradient2",
            "chat_inBubbleGradient3",
        ]
    };
    for (name, color) in keys.into_iter().zip(fill) {
        out.insert(name, color);
    }
    if animated {
        out.insert(
            if outgoing {
                "chat_outBubbleGradientAnimated"
            } else {
                "chat_inBubbleGradientAnimated"
            },
            1,
        );
    }
    for (field, incoming_key, outgoing_key) in [
        (
            "highlightedBg",
            "chat_inBubbleSelected",
            "chat_outBubbleSelected",
        ),
        (
            "reactionActiveBg",
            "chat_inReactionButtonBackground",
            "chat_outReactionButtonBackground",
        ),
        (
            "reactionInactiveFg",
            "chat_inReactionButtonText",
            "chat_outReactionButtonText",
        ),
        (
            "reactionActiveFg",
            "chat_inReactionButtonTextSelected",
            "chat_outReactionButtonTextSelected",
        ),
    ] {
        out.insert(
            if outgoing { outgoing_key } else { incoming_key },
            p.color(&format!("{prefix}.{field}")),
        );
    }
    // Swift's bubble shadow is optional; fall back to an explicit stroke border.
    if let Some(color) = p
        .explicit(&format!("{prefix}.shadow.color"))
        .or_else(|| p.explicit(&format!("{prefix}.stroke")))
    {
        if ((color as u32) >> 24) != 0 {
            out.insert(
                if outgoing {
                    "chat_outBubbleShadow"
                } else {
                    "chat_inBubbleShadow"
                },
                color,
            );
        }
    }
}

fn apply_service(out: &mut AndroidColors, p: &Palette<'_>, wp: &ParsedWallpaper) {
    // serviceMessageColorHasDefaultWallpaper only matches a solid white
    // color. WallpaperUtils.isEmpty also counts a single white pattern.
    let white = wp.color == Some(-1) && wp.gradient1.is_none();
    let variant = if white && wp.slug.is_none() {
        "withDefaultWp"
    } else {
        "withCustomWp"
    };
    let prefix = format!("chat.serviceMessage.components.{variant}");
    out.insert("chat_serviceBackground", p.color(&format!("{prefix}.bg")));
    out.insert(
        "chat_serviceBackgroundSelected",
        p.color(&format!("{prefix}.dateFillFloat")),
    );
    let text = p.pick(&[
        &format!("{prefix}.primaryText"),
        if white {
            "chat.serviceMessage.dateText.withoutWp"
        } else {
            "chat.serviceMessage.dateText.withWp"
        },
    ]);
    for key in ["chat_serviceText", "chat_serviceIcon", "chat_serviceLink"] {
        out.insert(key, text);
    }
}

fn apply_surfaces(out: &mut AndroidColors, p: &Palette<'_>, plain: bool) {
    // The same Android window color used to overwrite both the dialog list
    // and the grouped settings cards. Resolve each on its own underlay.
    let blocks = alpha_blend(p.color("list.blocksBg"), p.color("list.plainBg"));
    let card = alpha_blend(p.color("list.itemBlocksBg"), blocks);
    let list = alpha_blend(p.color("chatList.bg"), p.color("list.plainBg"));
    let row = alpha_blend(p.color("chatList.itemBg"), list);
    out.insert("windowBackgroundGray", blocks);
    out.insert("graySection", blocks);
    out.insert("dialogBackgroundGray", blocks);
    out.insert("windowBackgroundWhite", card);
    out.insert("chats_listBackground", list);
    out.insert("chats_itemBackground", row);
    out.insert("chats_menuBackground", card);
    out.insert("player_background", card);
    out.insert("inappPlayerBackground", card);
    out.insert("profile_actionBackground", card);
    out.insert("actionBarActionModeDefault", card);
    out.insert("chat_stickersHintPanel", card);
    out.insert("chats_menuItemText", p.color("list.primaryText"));
    out.insert("chats_menuItemIcon", p.color("list.freeMonoIcon"));
    out.insert("player_actionBarTitle", p.color("root.navBar.primaryText"));
    out.insert("player_button", p.color("root.navBar.button"));
    out.insert("profile_actionIcon", p.color("root.navBar.button"));
    out.insert("chat_inFileBackground", p.color("list.itemHighlightedBg"));
    let out_variant = if plain { "withoutWp" } else { "withWp" };
    let out_bg = p.color(&format!("chat.message.outgoing.bubble.{out_variant}.bg"));
    let out_fg = p.color("chat.message.outgoing.primaryText");
    let out_card = mix_rgb(out_bg, out_fg, 0.08, ((out_bg as u32) >> 24).max(200));
    out.insert("chat_outFileBackground", out_card);
    out.insert("chat_inCodeBackground", p.color("list.itemHighlightedBg"));
    out.insert("chat_outCodeBackground", out_card);
    let modal_blocks = p
        .explicit("list.modalBlocksBg")
        .map(|c| alpha_blend(c, blocks))
        .unwrap_or(blocks);
    let modal_card = p
        .explicit("list.itemModalBlocksBg")
        .map(|c| alpha_blend(c, modal_blocks))
        .unwrap_or(card);
    if modal_card == card {
        let lift_target = if relative_luminance(card) < 0.179 {
            0xFFFF_FFFFu32 as i32
        } else {
            0xFF00_0000u32 as i32
        };
        out.insert("dialogBackground", mix_rgb(card, lift_target, 0.04, 255));
        if p.explicit("contextMenu.background").is_none() {
            out.insert(
                "actionBarDefaultSubmenuBackground",
                mix_rgb(card, lift_target, 0.08, 255),
            );
        }
    } else {
        out.insert("dialogBackground", modal_card);
    }
    if modal_blocks != blocks {
        out.insert("dialogBackgroundGray", modal_blocks);
    }
    let header = alpha_blend(
        p.pick(&["root.navBar.opaqueBackground", "root.navBar.background"]),
        list,
    );
    for key in [
        "actionBarDefault",
        "actionBarDefaultArchived",
        "chat_topPanelBackground",
        "glass_targetMainTopPanel",
    ] {
        out.insert(key, header);
    }
    out.insert(
        "glass_targetMainTabs",
        alpha_blend(p.color("root.tabBar.background"), list),
    );
    let tab_sel = p.color("root.tabBar.selectedIcon");
    let tab_unsel = p.color("root.tabBar.icon");
    if tab_unsel == tab_sel {
        // Telegram-iOS Night defaults set both selected and unselected icons to white.
        out.insert(
            "glass_tabUnselected",
            if (tab_sel & 0x00ff_ffff) > 0x0080_8080 { 0xff9b_9ba1_u32 as i32 } else { 0xff8e_8e93_u32 as i32 },
        );
    }
    let panel = p.color("chat.inputPanel.panelBg");
    let panel = if plain {
        p.explicit("chat.inputPanel.panelBgNoWallpaper")
            .unwrap_or(panel)
    } else {
        panel
    };
    out.insert("chat_messagePanelBackground", panel);
}

/// Converts a Telegram iOS theme to the signed ARGB keys understood by Android.
pub fn convert_ios_theme_to_attheme(raw: &str) -> Result<String, String> {
    let kv = parse_flat_kv(raw)?;
    let base = base_theme(&kv);
    let is_dark = explicit_dark(&kv).unwrap_or_else(|| base.is_dark());
    let p = Palette::new(base, &kv);
    let wp = wallpaper_override(&kv)
        .or_else(|| parse_wallpaper_value(palette::WALLPAPERS[base as usize]))
        .ok_or("Invalid wallpaper in reference palette")?;
    let plain = wp.color == Some(-1) && wp.gradient1.is_none();
    let mut out = AndroidColors::new();
    for &(paths, destinations) in MAPPING {
        let color = p.pick(paths);
        for &key in destinations {
            out.insert(key, color);
        }
    }
    let wallpaper_link = apply_wallpaper(&mut out, &wp);
    apply_surfaces(&mut out, &p, plain);
    apply_bubble(&mut out, &p, false, plain);
    apply_bubble(&mut out, &p, true, plain);
    apply_service(&mut out, &p, &wp);

    // Keep the compact Android chrome legible where iOS has no equivalent.
    if is_dark {
        out.insert("chat_compact_glassOutline", 0x2EFF_FFFFu32 as i32);
        out.insert("chat_compact_glassHairline", 0x1CFF_FFFFu32 as i32);
    } else {
        out.insert("chat_compact_glassOutline", 0x1F00_0000u32 as i32);
        out.insert("chat_compact_glassHairline", 0x1200_0000u32 as i32);
    }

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
    let window = out.get("windowBackgroundWhite").copied().unwrap_or(bg);
    let wallpaper = out.get("chat_wallpaper").copied().unwrap_or(window);
    let underlay = match bg_key {
        "chat_inBubble" | "chat_outBubble" | "chat_messagePanelBackground" => wallpaper,
        "chat_messageInputBackground" => alpha_blend(out["chat_messagePanelBackground"], wallpaper),
        _ => window,
    };
    let effective_bg = alpha_blend(bg, underlay);
    let cur_alpha = (fg as u32) >> 24;
    let composed = alpha_blend(fg, effective_bg);
    // Retain the source palette, including intentional translucent hints. Only
    // rescue near-invisible text in inconsistent custom themes.
    if cur_alpha == 0 || contrast_ratio(composed, effective_bg) >= 1.6 {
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
        if contrast_ratio(
            alpha_blend(mix_rgb(fg, target, 1.0, alpha), effective_bg),
            effective_bg,
        ) < min_ratio
        {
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
        (
            "windowBackgroundWhiteBlackText",
            "windowBackgroundWhite",
            4.5,
            0xFF,
        ),
        (
            "windowBackgroundWhiteGrayText",
            "windowBackgroundWhite",
            3.2,
            0xC8,
        ),
        (
            "windowBackgroundWhiteGrayText2",
            "windowBackgroundWhite",
            3.2,
            0xC8,
        ),
        ("chats_name", "chats_itemBackground", 4.5, 0xFF),
        ("chats_message", "chats_itemBackground", 3.2, 0xC8),
        ("chats_nameMessage", "chats_itemBackground", 3.2, 0xD0),
        ("chats_date", "chats_itemBackground", 3.2, 0xC0),
        ("chat_messageTextIn", "chat_inBubble", 4.0, 0xFF),
        ("chat_messageTextOut", "chat_outBubble", 4.0, 0xFF),
        ("chat_inTimeText", "chat_inBubble", 3.2, 0xC0),
        ("chat_inViews", "chat_inBubble", 3.2, 0xC0),
        ("chat_outTimeText", "chat_outBubble", 3.2, 0xC0),
        ("chat_outViews", "chat_outBubble", 3.2, 0xC0),
        ("chat_messageLinkIn", "chat_inBubble", 3.5, 0xFF),
        ("chat_messageLinkOut", "chat_outBubble", 3.5, 0xFF),
        (
            "chat_messagePanelText",
            "chat_messageInputBackground",
            4.5,
            0xFF,
        ),
        (
            "chat_messagePanelHint",
            "chat_messageInputBackground",
            3.2,
            0xC0,
        ),
        (
            "chat_messagePanelIcons",
            "chat_messagePanelBackground",
            3.2,
            0xC8,
        ),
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
                    out.entry("chat_inBubbleShadow").or_insert(subtle_stroke);
                }
            }
            if let Some(&out_b) = out.get("chat_outBubble") {
                if contrast_ratio(alpha_blend(out_b, wp), wp) < 1.15 {
                    out.entry("chat_outBubbleShadow").or_insert(subtle_stroke);
                }
            }
            if let Some(&panel_bg) = out.get("chat_messagePanelBackground") {
                if contrast_ratio(alpha_blend(panel_bg, wp), wp) < 1.15 {
                    out.entry("chat_messagePanelShadow")
                        .or_insert(subtle_stroke);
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
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustIosThemeBridge_nativeConvertToAtTheme<
    'local,
>(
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

    // Android's instrumentation probe reads this same independently checked
    // manifest after loading the theme. The digest binds it to the real file,
    // including its line endings, instead of a reduced/reformatted example.
    fn assert_public(file: &str, source: &str) {
        use sha2::{Digest, Sha256};
        let manifest: serde_json::Value =
            serde_json::from_str(include_str!("../testdata/ios_theme/expectations.json")).unwrap();
        let expected = manifest["fixtures"]
            .as_array()
            .unwrap()
            .iter()
            .find(|f| f["file"] == file)
            .unwrap();
        assert_eq!(
            format!("{:x}", Sha256::digest(source.as_bytes())),
            expected["sha256"].as_str().unwrap()
        );
        assert!(is_ios_theme_content(source));
        let att = convert_ios_theme_to_attheme(source).unwrap();
        assert!(!att.contains("WLS="));
        let map = parse_attheme(&att);
        for (id, value) in expected["colors"].as_object().unwrap() {
            let key = match id.as_str() {
                "chat_wallpaper_gradient_to1" => "chat_wallpaper_gradient_to",
                "chat_wallpaper_gradient_to2" => "key_chat_wallpaper_gradient_to2",
                "chat_wallpaper_gradient_to3" => "key_chat_wallpaper_gradient_to3",
                key => key,
            };
            let color = u32::from_str_radix(value.as_str().unwrap(), 16).unwrap() as i32;
            if color == 0 {
                assert!(!map.contains_key(key), "unexpected stop {file}: {key}");
            } else {
                assert_eq!(map.get(key), Some(&color), "{file}: {key}");
            }
        }
    }

    #[test]
    fn public_dark_shell_preserves_alpha_and_wallpaper() {
        assert_public(
            "DarkShell.tgios-theme",
            include_str!("../testdata/ios_theme/DarkShell.tgios-theme"),
        );
    }

    #[test]
    fn public_roveliese_light_preserves_outgoing_gradient() {
        assert_public(
            "roveliese-light.tgios-theme",
            include_str!("../testdata/ios_theme/roveliese-light.tgios-theme"),
        );
    }

    #[test]
    fn public_roveliese_storm_keeps_dark_bubbles_solid() {
        assert_public(
            "roveliese-storm.tgios-theme",
            include_str!("../testdata/ios_theme/roveliese-storm.tgios-theme"),
        );
    }

    #[test]
    fn mapping_is_unambiguous_and_uses_generated_coding_keys() {
        let mut targets = std::collections::BTreeSet::new();
        assert!(palette::COLORS.windows(2).all(|pair| pair[0].0 < pair[1].0));
        for &(paths, destinations) in MAPPING {
            assert!(!paths.is_empty() && !destinations.is_empty());
            for &path in paths {
                assert!(
                    palette::COLORS
                        .binary_search_by_key(&path, |&(name, _)| name)
                        .is_ok(),
                    "unknown CodingKey {path}"
                );
            }
            for &key in destinations {
                assert!(targets.insert(key), "duplicate Android key {key}");
            }
        }
    }

    #[test]
    fn each_swift_reference_applies_before_partial_overrides() {
        for (name, accent, card, incoming, outgoing, stop, pattern) in [
            (
                "classic",
                0xff0088ffu32,
                0xffffffffu32,
                0xffffffffu32,
                0xffe1ffc7u32,
                None,
                Some("intensity=50&bg_color=dbddbb~6ba587~d5d88d~88b884"),
            ),
            (
                "day",
                0xff0088ff,
                0xffffffff,
                0xfff1f1f4,
                0xff0088ff,
                Some(0xff57b2e0u32),
                None,
            ),
            (
                "night",
                0xffffffff,
                0xff1c1c1d,
                0xe51d1d1d,
                0xff0088ff,
                Some(0xff61bcf9),
                Some("intensity=-34&bg_color=598bf6~7a5eef~d67cff~f38b58"),
            ),
            (
                "nighttinted",
                0xff2ea6ff,
                0xff21303f,
                0xe521303f,
                0xff3c6a96,
                Some(0xff5d7f93),
                Some("intensity=50&bg_color=1b2836~121a22~1b2836~121a22"),
            ),
        ] {
            let att = convert_ios_theme_to_attheme(&format!(
                "basedOn: {name}\nchatList.itemSeparator: 123456"
            ))
            .unwrap();
            let colors = parse_attheme(&att);
            for (key, expected) in [
                ("windowBackgroundWhiteBlueText", accent),
                ("windowBackgroundWhite", card),
                ("chat_inBubble", incoming),
                ("chat_outBubble", outgoing),
            ] {
                assert_eq!(colors[key] as u32, expected, "{name} {key}");
            }
            assert_eq!(
                colors.get("chat_outBubbleGradient").map(|v| *v as u32),
                stop,
                "{name}"
            );
            if let Some(options) = pattern {
                assert!(
                    att.contains(&format!("slug=fqv01SQemVIBAAAApND8LDRUhRU&{options}")),
                    "{name}"
                );
                assert!(!colors.contains_key("chat_wallpaper"));
            } else {
                assert_eq!(colors["chat_wallpaper"], -1);
                assert!(!att.contains("WLS="));
            }
        }
    }

    #[test]
    fn decoder_fallback_precedes_reference_and_explicit_key_wins() {
        let mut kv = parse_flat_kv("basedOn: night\nlist.itemBlocksBg: 010203").unwrap();
        let path = "list.itemModalBlocksBg";
        assert_eq!(
            Palette::new(BaseTheme::Night, &kv).color(path) as u32,
            0xff010203
        );
        kv.insert(path.into(), "112233".into());
        assert_eq!(
            Palette::new(BaseTheme::Night, &kv).color(path) as u32,
            0xff112233
        );
        let input =
            "basedOn: day\nchat.inputPanel.inputText_v2: 000011\nchat.inputPanel.inputText: 002200";
        assert_eq!(
            parse_attheme(&convert_ios_theme_to_attheme(input).unwrap())["chat_messagePanelText"]
                as u32,
            0xff000011
        );
    }

    #[test]
    fn distinct_underlays_for_translucent_chat_rows_and_settings() {
        let input = "basedOn: day\nchatList.bg: 000000\nchatList.itemBg: ff0000:0.5\nlist.blocksBg: ffffff\nlist.itemBlocksBg: 80000000";
        let map = parse_attheme(&convert_ios_theme_to_attheme(input).unwrap());
        assert_eq!(map["chats_itemBackground"] as u32, 0xff800000);
        assert_eq!(map["windowBackgroundWhite"] as u32, 0xff7f7f7f);
    }

    #[test]
    fn white_pattern_and_white_color_have_different_service_variants() {
        let input = "basedOn: day\nchat.message.incoming.bubble.withoutWp.bg: 111111\nchat.message.incoming.bubble.withWp.bg: 222222\nchat.serviceMessage.components.withDefaultWp.bg: 333333\nchat.serviceMessage.components.withCustomWp.bg: 444444";
        for (wp, bubble, service) in [
            ("ffffff", 0xff111111u32, 0xff333333u32),
            ("pattern_123 ffffff 55", 0xff111111, 0xff444444),
            ("eeeeee", 0xff222222, 0xff444444),
        ] {
            let out = convert_ios_theme_to_attheme(&format!("{input}\nwallpaper: {wp}")).unwrap();
            let map = parse_attheme(&out);
            assert_eq!(map["chat_inBubble"] as u32, bubble, "{wp}");
            assert_eq!(map["chat_serviceBackground"] as u32, service, "{wp}");
        }
    }

    #[test]
    fn sparse_array_does_not_replace_legacy_opaque_gradient() {
        let input = "basedOn: day\nchat.message.incoming.bubble.withoutWp:\n  bgList:\n    0: 123456\n    2: 010203\n  bg: 80aabbcc\n  gradientBg: 20ddeeff";
        let map = parse_attheme(&convert_ios_theme_to_attheme(input).unwrap());
        assert_eq!(map["chat_inBubble"] as u32, 0xffddeeff);
        assert_eq!(map["chat_inBubbleGradient"] as u32, 0xffaabbcc);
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
        let ios =
            "name: Ocean\nbasedOn: night\ndark: true\nroot:\n  navBar:\n    background: 101820\n";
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
        assert_eq!(
            map.get("windowBackgroundWhiteBlueText"),
            Some(&(0xFF00_A884u32 as i32))
        );
        assert_eq!(map.get("chat_wallpaper"), Some(&(0xFFDB_DDBBu32 as i32)));
        assert_eq!(
            map.get("chat_wallpaper_gradient_to"),
            Some(&(0xFF6B_A587u32 as i32))
        );
        assert_eq!(
            map.get("key_chat_wallpaper_gradient_to2"),
            Some(&(0xFFD5_D88Du32 as i32))
        );
        assert_eq!(map.get("chat_wallpaper_gradient_rotation"), Some(&45));
        assert_eq!(map.get("chat_outBubble"), Some(&(0xFFC2_F0BCu32 as i32)));
        assert_eq!(
            map.get("chat_outBubbleGradient"),
            Some(&(0xFFD9_FDD3u32 as i32))
        );
        // Missing input panel inherits Day base palette.
        assert_eq!(
            map.get("chat_messagePanelText"),
            Some(&(0xFF00_0000u32 as i32))
        );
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
        assert_eq!(
            map.get("chat_goDownButtonCounterBackground"),
            Some(&(0xFF3E_A6FFu32 as i32))
        );
        assert_eq!(
            map.get("actionBarDefaultSubmenuBackground"),
            Some(&(0xC625_2525u32 as i32))
        );
        assert_eq!(
            map.get("actionBarDefaultSubmenuItem"),
            Some(&(0xFFFF_FFFFu32 as i32))
        );
    }

    // Public wallpaper fields from Psalms and -TATA- (see testdata/ios_theme/README.md).
    #[test]
    fn public_wallpapers_preserve_argb_stops_and_photo_slug() {
        let convert = |value: &str| {
            convert_ios_theme_to_attheme(&format!(
                "basedOn: day\ndark: false\nchat:\n  defaultWallpaper: {value}\n"
            ))
            .unwrap()
        };
        let gradient = parse_attheme(&convert("fffff4e6 fffffdeb 0"));
        assert_eq!(gradient["chat_wallpaper"], 0xffff_f4e6u32 as i32);
        assert_eq!(gradient["chat_wallpaper_gradient_to"], 0xffff_fdebu32 as i32);
        assert_eq!(gradient["chat_wallpaper_gradient_rotation"], 180);
        assert!(!gradient.contains_key("key_chat_wallpaper_gradient_to2"));

        let photo = convert("bi4aC5DLQFMUAAAAxtTgH0UOmOU");
        assert!(photo.lines().any(|line| {
            line == "WLS=https://attheme.org?slug=bi4aC5DLQFMUAAAAxtTgH0UOmOU&intensity=50"
        }));
        assert!(!parse_attheme(&photo).contains_key("chat_wallpaper"));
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
        assert_eq!(map.get("chat_outBubble"), Some(&(0xFF44_4444u32 as i32)));
        assert_eq!(
            map.get("chat_outBubbleGradient"),
            Some(&(0xFF33_3333u32 as i32))
        );
        assert_eq!(
            map.get("chat_outBubbleGradient2"),
            Some(&(0xFF22_2222u32 as i32))
        );
        assert_eq!(
            map.get("chat_outBubbleGradient3"),
            Some(&(0xFF11_1111u32 as i32))
        );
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
            assert_eq!(map["chat_outBubble"], 0xff22_3344u32 as i32);
            assert_eq!(map["chat_outBubbleGradient"], 0xc011_2233u32 as i32);
        }
    }

    #[test]
    fn based_on_selects_the_reference_independently_of_the_dark_flag() {
        for (source, expected) in [
            ("basedOn: day", BaseTheme::Day),
            ("basedOn: classic", BaseTheme::Classic),
            ("basedOn: NightTinted", BaseTheme::NightTinted),
            ("basedOn: night", BaseTheme::Night),
            ("basedOn: Day\ndark: true", BaseTheme::Day),
            ("basedOn: night\ndark: false", BaseTheme::Night),
            ("chatList.bg: #171717", BaseTheme::Night),
            ("chatList.bg: #fafafa", BaseTheme::Classic),
        ] {
            assert_eq!(
                base_theme(&parse_flat_kv(source).unwrap()),
                expected,
                "{source}"
            );
        }
        let input =
            "basedOn: night\nroot.navBar.background: 000000\nroot.navBar.primaryText: 80ffffff";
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
        for angle in [0, 1, 27, 45, 89, 90, 135, 180, 225, 270, 315, 359] {
            let android = (angle + 180) % 360;
            let input = format!("chat.defaultWallpaper: 123456 abcdef {angle}");
            let map = parse_attheme(&convert_ios_theme_to_attheme(&input).unwrap());
            assert_eq!(map["chat_wallpaper_gradient_rotation"], android);

            let input =
                format!("chat.defaultWallpaper: pattern_1 123456 -20 abcdef {angle} motion");
            let output = convert_ios_theme_to_attheme(&input).unwrap();
            assert!(output.contains(&format!(
                "&bg_color=123456-abcdef&rotation={android}&mode=motion"
            )));
        }
        assert_eq!(
            parse_wallpaper_value("123456 abcdef").unwrap().rotation,
            Some(180)
        );
        assert_eq!(parse_wallpaper_value("123456").unwrap().rotation, None);
    }

    #[test]
    fn builtin_resolves_to_local_pattern_and_complex_colors_keep_their_stops() {
        let builtin =
            convert_ios_theme_to_attheme("basedOn: night\nchat.defaultWallpaper: builtin").unwrap();
        assert!(builtin.contains("WLS=https://attheme.org?slug=fqv01SQemVIBAAAApND8LDRUhRU&intensity=50&bg_color=dbddbb~6ba587~d5d88d~88b884\n"));
        let bg = parse_wallpaper_value("#223344:0.5 #80112233:0.25 27").unwrap();
        assert_eq!(bg.color, Some(0x80223344u32 as i32));
        assert_eq!(bg.gradient1, Some(0x20112233));
        assert_eq!(bg.rotation, Some(207));
        assert!(parse_wallpaper_value("112233:NaN 000000 27").is_none());
        assert!(parse_wallpaper_value("112233 000000:2.0 27").is_none());
    }

    #[test]
    fn keeps_signed_pattern_intensity_and_rejects_non_slug_characters() {
        for intensity in [-75, 0, 75] {
            let input = format!("chat.defaultWallpaper: a-b_c-d_001 223344 {intensity} 567890 678901 abcdef 270 motion");
            let output = convert_ios_theme_to_attheme(&input).unwrap();
            assert!(output.contains(&format!("slug=a-b_c-d_001&intensity={intensity}&bg_color=223344~567890~678901~abcdef&rotation=270&mode=motion")));
        }
        for invalid in [
            "myWallpaper&other=1",
            "example.com/a.png",
            "abcde?slug=test",
            "../images/wall",
        ] {
            assert!(parse_wallpaper_value(invalid).is_none());
        }
    }

    #[test]
    fn rejects_malformed_or_unbounded_input() {
        for input in [
            "{\"chat\":[",
            "{\"dark\":true,}",
            "foo: abc",
            "list: abc",
            "name: hello",
            "dark: true\0",
        ] {
            assert!(convert_ios_theme_to_attheme(input).is_err(), "{input:?}");
        }
        let nested = format!(
            "{{\"dark\":true,\"chat\":{}0{}}}",
            "[".repeat(MAX_DEPTH),
            "]".repeat(MAX_DEPTH)
        );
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
        assert_eq!(
            map.get("windowBackgroundWhiteBlueText"),
            Some(&(0xFFFF_6B00u32 as i32))
        );
        assert_eq!(
            map.get("windowBackgroundWhite"),
            Some(&(0xFF1C_1C1Du32 as i32))
        );
        assert_eq!(
            map.get("windowBackgroundWhiteBlackText"),
            Some(&(0xFFFF_FFFFu32 as i32))
        );
        assert_eq!(
            map.get("chat_messageTextIn"),
            Some(&(0xFFFF_FFFFu32 as i32))
        );
        assert_eq!(map.get("chat_inBubble"), Some(&(0xE51D_1D1Du32 as i32)));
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
        assert_eq!(
            map.get("windowBackgroundWhiteBlackText"),
            Some(&(0xFFFF_FFFFu32 as i32))
        );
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
        assert_eq!(
            map.get("windowBackgroundWhite"),
            Some(&(0xFF00_0000u32 as i32))
        );
        assert_eq!(map.get("chat_wallpaper"), Some(&(0xFF00_0000u32 as i32)));
        assert_eq!(map.get("chat_inBubble"), Some(&(0xFF00_0000u32 as i32)));
        assert_eq!(map.get("chat_outBubble"), Some(&(0xFF00_0000u32 as i32)));
        assert_eq!(
            map.get("chat_messageTextIn"),
            Some(&(0xFF60_7080u32 as i32))
        );
        assert_eq!(
            map.get("chat_messageTextOut"),
            Some(&(0xFFFF_FFFFu32 as i32))
        );
        assert_eq!(
            map.get("windowBackgroundWhiteBlueText"),
            Some(&(0xFF70_90A0u32 as i32))
        );
        assert_eq!(
            map.get("chat_compact_glassOutline"),
            Some(&(0x2EFF_FFFFu32 as i32))
        );
        // Blending black bubbles on black wallpaper must gain subtle Liquid Glass shadow separation.
        assert_eq!(
            map.get("chat_inBubbleShadow"),
            Some(&(0x2EFF_FFFFu32 as i32))
        );
        assert_eq!(
            map.get("chat_outBubbleShadow"),
            Some(&(0x2EFF_FFFFu32 as i32))
        );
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
  itemBg: 000000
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
    inputBg: 000000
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
