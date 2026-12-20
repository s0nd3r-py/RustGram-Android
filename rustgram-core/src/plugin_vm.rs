use crate::error::{RustGramError, RustResult};
use rusqlite::{params, Connection, OpenFlags};
use std::collections::HashMap;
use std::path::Path;
use std::sync::{Mutex, OnceLock};

#[derive(uniffi::Record, Clone, Debug)]
pub struct RustPluginInfo {
    pub id: String,
    pub name: String,
    pub description: String,
    pub author: String,
    pub version: String,
    pub min_version: String,
    pub enabled: bool,
    pub hook_count: u32,
}

#[derive(uniffi::Record, Clone, Debug)]
pub struct RustPluginSettingItem {
    pub kind: String,
    pub key: String,
    pub title: String,
    pub subtext: String,
    pub default_value: String,
    pub current_value: String,
    pub options_csv: String,
}

#[derive(uniffi::Record, Clone, Debug)]
pub struct RustPluginHookOutcome {
    pub cancelled: bool,
    pub modified: bool,
    pub text: String,
    pub triggered_plugins: Vec<String>,
}

#[derive(Clone, Debug)]
enum SendAction {
    Replace { from: String, to: String },
    Prefix { text: String },
    Suffix { text: String },
    UpperCase,
    LowerCase,
    BlockIfContains { needle: String },
}

#[derive(Clone, Debug)]
struct CompiledPlugin {
    info: RustPluginInfo,
    settings: Vec<RustPluginSettingItem>,
    send_actions: Vec<(Option<String>, SendAction)>,
}

struct PluginState {
    conn: Connection,
    cache: HashMap<String, CompiledPlugin>,
}

static PLUGIN_STATE: OnceLock<Mutex<PluginState>> = OnceLock::new();

fn unquote(raw: &str) -> String {
    let s = raw.trim();
    if (s.starts_with('"') && s.ends_with('"') && s.len() >= 2)
        || (s.starts_with('\'') && s.ends_with('\'') && s.len() >= 2)
    {
        return s[1..s.len() - 1]
            .replace("\\\\", "\\")
            .replace("\\n", "\n")
            .replace("\\\"", "\"")
            .replace("\\'", "'");
    }
    if (s.starts_with("\"\"\"") && s.ends_with("\"\"\"") && s.len() >= 6)
        || (s.starts_with("'''") && s.ends_with("'''") && s.len() >= 6)
    {
        return s[3..s.len() - 3].to_string();
    }
    s.to_string()
}

fn extract_meta_var(code: &str, var_name: &str) -> Option<String> {
    let prefix_eq = format!("{} =", var_name);
    let prefix_eq_tight = format!("{}=", var_name);
    for line in code.lines() {
        let trimmed = line.trim();
        if let Some(rest) = trimmed.strip_prefix(&prefix_eq) {
            return Some(unquote(rest));
        }
        if let Some(rest) = trimmed.strip_prefix(&prefix_eq_tight) {
            return Some(unquote(rest));
        }
    }
    None
}

fn extract_named_arg(block: &str, name: &str) -> Option<String> {
    let key_pattern = format!("{}=", name);
    let idx = block.find(&key_pattern)?;
    let after = &block[idx + key_pattern.len()..].trim_start();
    if let Some(first) = after.chars().next() {
        if first == '"' || first == '\'' {
            let mut end = 1usize;
            let bytes = after.as_bytes();
            let q = first as u8;
            while end < bytes.len() {
                if bytes[end] == b'\\' {
                    end += 2;
                    continue;
                }
                if bytes[end] == q {
                    return Some(unquote(&after[..=end]));
                }
                end += 1;
            }
        } else if first == '[' {
            if let Some(close) = after.find(']') {
                let inner = &after[1..close];
                let items: Vec<String> = inner
                    .split(',')
                    .map(|p| unquote(p))
                    .filter(|p| !p.is_empty())
                    .collect();
                return Some(items.join("|"));
            }
        } else {
            let end = after
                .find(|c: char| c == ',' || c == ')' || c == '\n')
                .unwrap_or(after.len());
            return Some(after[..end].trim().to_string());
        }
    }
    None
}

fn parse_two_args(args_str: &str) -> Option<(String, String)> {
    let mut parts = Vec::new();
    let mut cur = String::new();
    let mut quote: Option<char> = None;
    let mut escaped = false;
    for ch in args_str.chars() {
        if escaped {
            cur.push(ch);
            escaped = false;
            continue;
        }
        if ch == '\\' && quote.is_some() {
            cur.push(ch);
            escaped = true;
            continue;
        }
        if let Some(q) = quote {
            cur.push(ch);
            if ch == q {
                quote = None;
            }
        } else if ch == '"' || ch == '\'' {
            quote = Some(ch);
            cur.push(ch);
        } else if ch == ',' {
            parts.push(unquote(&cur));
            cur.clear();
        } else {
            cur.push(ch);
        }
    }
    if !cur.trim().is_empty() {
        parts.push(unquote(&cur));
    }
    if parts.len() >= 2 {
        Some((parts[0].clone(), parts[1].clone()))
    } else {
        None
    }
}

fn compile_plugin_source(
    fallback_name: &str,
    code: &str,
    enabled: bool,
    stored_values: &HashMap<String, String>,
) -> RustResult<CompiledPlugin> {
    let fallback_id = fallback_name
        .strip_suffix(".plugin")
        .or_else(|| fallback_name.strip_suffix(".py"))
        .unwrap_or(fallback_name)
        .to_ascii_lowercase()
        .replace(' ', "_");
    let id = extract_meta_var(code, "__id__").unwrap_or_else(|| fallback_id.clone());
    if id.is_empty() {
        return Err(RustGramError::InvalidArgument {
            reason: "Plugin __id__ is empty".to_string(),
        });
    }
    let name = extract_meta_var(code, "__name__").unwrap_or_else(|| id.clone());
    let description = extract_meta_var(code, "__description__").unwrap_or_default();
    let author = extract_meta_var(code, "__author__").unwrap_or_else(|| "Unknown".to_string());
    let version = extract_meta_var(code, "__version__").unwrap_or_else(|| "1.0.0".to_string());
    let min_version = extract_meta_var(code, "__min_version__").unwrap_or_else(|| "11.0.0".to_string());

    let mut settings = Vec::new();
    let widget_kinds = ["Header(", "Switch(", "Input(", "Selector(", "Text(", "Divider("];
    let lines: Vec<&str> = code.lines().collect();
    let mut i = 0usize;
    while i < lines.len() {
        let trimmed = lines[i].trim();
        let matched = widget_kinds.iter().find(|&&k| trimmed.contains(k));
        if let Some(&kw) = matched {
            let mut block = String::from(trimmed);
            let mut depth = block.matches('(').count() as i32 - block.matches(')').count() as i32;
            while depth > 0 && i + 1 < lines.len() {
                i += 1;
                block.push(' ');
                block.push_str(lines[i].trim());
                depth = block.matches('(').count() as i32 - block.matches(')').count() as i32;
            }
            let kind = kw.trim_end_matches('(').to_ascii_lowercase();
            let key = extract_named_arg(&block, "key").unwrap_or_default();
            let title = extract_named_arg(&block, "text")
                .or_else(|| extract_named_arg(&block, "title"))
                .unwrap_or_else(|| key.clone());
            let subtext = extract_named_arg(&block, "subtext").unwrap_or_default();
            let default_value = extract_named_arg(&block, "default").unwrap_or_else(|| {
                if kind == "switch" {
                    "True".to_string()
                } else {
                    String::new()
                }
            });
            let options_csv = extract_named_arg(&block, "items").unwrap_or_default();
            let current_value = if !key.is_empty() {
                stored_values
                    .get(&key)
                    .cloned()
                    .unwrap_or_else(|| default_value.clone())
            } else {
                default_value.clone()
            };
            settings.push(RustPluginSettingItem {
                kind,
                key,
                title,
                subtext,
                default_value,
                current_value,
                options_csv,
            });
        }
        i += 1;
    }

    let mut send_actions: Vec<(Option<String>, SendAction)> = Vec::new();
    let mut current_guard_key: Option<String> = None;
    for raw_line in &lines {
        let trimmed = raw_line.trim();
        if let Some(pos) = trimmed.find("get_setting(") {
            let after = &trimmed[pos + "get_setting(".len()..];
            if let Some(end) = after.find(')') {
                let inner = &after[..end];
                let k = inner.split(',').next().map(unquote).unwrap_or_default();
                if !k.is_empty() {
                    current_guard_key = Some(k);
                }
            }
        }
        if let Some(pos) = trimmed.find(".replace(") {
            let after = &trimmed[pos + ".replace(".len()..];
            if let Some(end) = after.rfind(')') {
                if let Some((from, to)) = parse_two_args(&after[..end]) {
                    send_actions.push((current_guard_key.clone(), SendAction::Replace { from, to }));
                }
            }
        }
        if trimmed.contains(".upper()") {
            send_actions.push((current_guard_key.clone(), SendAction::UpperCase));
        }
        if trimmed.contains(".lower()") {
            send_actions.push((current_guard_key.clone(), SendAction::LowerCase));
        }
        if trimmed.contains("Strategy.CANCEL") {
            if let Some(pos) = trimmed.find("if ") {
                let cond = &trimmed[pos + 3..];
                if let Some((q1, _)) = cond.split_once(" in ") {
                    let needle = unquote(q1);
                    if !needle.is_empty() {
                        send_actions.push((
                            current_guard_key.clone(),
                            SendAction::BlockIfContains { needle },
                        ));
                    }
                }
            }
        }
        if let Some(pos) = trimmed.find("params.message = ") {
            let expr = trimmed[pos + "params.message = ".len()..].trim();
            if let Some((left, right)) = expr.split_once('+') {
                let l = left.trim();
                let r = right.trim();
                if l.ends_with("message") && (r.starts_with('"') || r.starts_with('\'')) {
                    send_actions.push((
                        current_guard_key.clone(),
                        SendAction::Suffix { text: unquote(r) },
                    ));
                } else if r.ends_with("message") && (l.starts_with('"') || l.starts_with('\'')) {
                    send_actions.push((
                        current_guard_key.clone(),
                        SendAction::Prefix { text: unquote(l) },
                    ));
                }
            }
        }
        if trimmed.starts_with("def ") {
            current_guard_key = None;
        }
    }

    let hook_count = (send_actions.len() as u32)
        .max(code.matches("HookResult(").count() as u32)
        .max(code.matches("def on_").count() as u32);

    Ok(CompiledPlugin {
        info: RustPluginInfo {
            id,
            name,
            description,
            author,
            version,
            min_version,
            enabled,
            hook_count,
        },
        settings,
        send_actions,
    })
}

fn load_all_from_db(conn: &Connection) -> RustResult<HashMap<String, CompiledPlugin>> {
    let mut cache = HashMap::new();
    let mut settings_by_plugin: HashMap<String, HashMap<String, String>> = HashMap::new();
    {
        let mut s_stmt = conn.prepare("SELECT plugin_id, key, value FROM plugin_settings")?;
        let mut s_rows = s_stmt.query([])?;
        while let Some(row) = s_rows.next()? {
            let pid: String = row.get(0)?;
            let k: String = row.get(1)?;
            let v: String = row.get(2)?;
            settings_by_plugin.entry(pid).or_default().insert(k, v);
        }
    }

    let mut stmt = conn.prepare("SELECT id, code, enabled FROM plugins ORDER BY id ASC")?;
    let mut rows = stmt.query([])?;
    while let Some(row) = rows.next()? {
        let id: String = row.get(0)?;
        let code: String = row.get(1)?;
        let enabled: bool = row.get::<_, i32>(2)? != 0;
        let stored = settings_by_plugin.get(&id).cloned().unwrap_or_default();
        if let Ok(compiled) = compile_plugin_source(&id, &code, enabled, &stored) {
            cache.insert(compiled.info.id.clone(), compiled);
        }
    }
    Ok(cache)
}

pub fn init_plugin_engine(db_path: &str) -> RustResult<()> {
    let path = Path::new(db_path);
    if let Some(parent) = path.parent() {
        if !parent.as_os_str().is_empty() {
            std::fs::create_dir_all(parent)?;
        }
    }
    let conn = Connection::open_with_flags(
        path,
        OpenFlags::SQLITE_OPEN_READ_WRITE
            | OpenFlags::SQLITE_OPEN_CREATE
            | OpenFlags::SQLITE_OPEN_FULL_MUTEX,
    )?;
    conn.execute_batch(
        "PRAGMA journal_mode=WAL;
         PRAGMA synchronous=NORMAL;
         CREATE TABLE IF NOT EXISTS plugins (
             id TEXT PRIMARY KEY,
             code TEXT NOT NULL,
             enabled INTEGER NOT NULL DEFAULT 1
         );
         CREATE TABLE IF NOT EXISTS plugin_settings (
             plugin_id TEXT NOT NULL,
             key TEXT NOT NULL,
             value TEXT NOT NULL,
             PRIMARY KEY (plugin_id, key)
         );",
    )?;
    let cache = load_all_from_db(&conn)?;
    if let Some(lock) = PLUGIN_STATE.get() {
        let mut st = lock.lock().map_err(|_| RustGramError::Storage {
            reason: "Plugin state lock poisoned".to_string(),
        })?;
        st.conn = conn;
        st.cache = cache;
    } else {
        let _ = PLUGIN_STATE.set(Mutex::new(PluginState { conn, cache }));
    }
    Ok(())
}

fn with_state<F, R>(f: F) -> RustResult<R>
where
    F: FnOnce(&mut PluginState) -> RustResult<R>,
{
    let lock = PLUGIN_STATE.get().ok_or_else(|| RustGramError::Storage {
        reason: "Plugin engine not initialized".to_string(),
    })?;
    let mut guard = lock.lock().map_err(|_| RustGramError::Storage {
        reason: "Plugin state lock poisoned".to_string(),
    })?;
    f(&mut guard)
}

pub fn install_script_plugin(source_name: &str, code: &str) -> RustResult<RustPluginInfo> {
    with_state(|st| {
        let prelim = compile_plugin_source(source_name, code, true, &HashMap::new())?;
        let pid = prelim.info.id.clone();
        st.conn.execute(
            "INSERT OR REPLACE INTO plugins(id, code, enabled) VALUES(?1, ?2, 1)",
            params![pid, code],
        )?;
        st.cache = load_all_from_db(&st.conn)?;
        st.cache
            .get(&pid)
            .map(|c| c.info.clone())
            .ok_or_else(|| RustGramError::Storage {
                reason: "Failed to reload installed plugin".to_string(),
            })
    })
}

pub fn set_plugin_enabled(plugin_id: &str, enabled: bool) -> RustResult<()> {
    with_state(|st| {
        st.conn.execute(
            "UPDATE plugins SET enabled = ?1 WHERE id = ?2",
            params![if enabled { 1 } else { 0 }, plugin_id],
        )?;
        if let Some(plugin) = st.cache.get_mut(plugin_id) {
            plugin.info.enabled = enabled;
        }
        Ok(())
    })
}

pub fn remove_plugin(plugin_id: &str) -> RustResult<()> {
    with_state(|st| {
        st.conn
            .execute("DELETE FROM plugin_settings WHERE plugin_id = ?1", params![plugin_id])?;
        st.conn
            .execute("DELETE FROM plugins WHERE id = ?1", params![plugin_id])?;
        st.cache.remove(plugin_id);
        Ok(())
    })
}

pub fn list_plugins() -> RustResult<Vec<RustPluginInfo>> {
    with_state(|st| {
        let mut out: Vec<RustPluginInfo> = st.cache.values().map(|p| p.info.clone()).collect();
        out.sort_by(|a, b| a.name.cmp(&b.name));
        Ok(out)
    })
}

pub fn get_plugin_settings(plugin_id: &str) -> RustResult<Vec<RustPluginSettingItem>> {
    with_state(|st| {
        Ok(st
            .cache
            .get(plugin_id)
            .map(|p| p.settings.clone())
            .unwrap_or_default())
    })
}

pub fn set_plugin_setting(plugin_id: &str, key: &str, value: &str) -> RustResult<()> {
    with_state(|st| {
        st.conn.execute(
            "INSERT OR REPLACE INTO plugin_settings(plugin_id, key, value) VALUES(?1, ?2, ?3)",
            params![plugin_id, key, value],
        )?;
        if let Some(p) = st.cache.get_mut(plugin_id) {
            for item in &mut p.settings {
                if item.key == key {
                    item.current_value = value.to_string();
                }
            }
        }
        Ok(())
    })
}

fn setting_is_truthy(plugin: &CompiledPlugin, key: &str) -> bool {
    if let Some(item) = plugin.settings.iter().find(|s| s.key == key) {
        let v = item.current_value.trim().to_ascii_lowercase();
        return v == "true" || v == "1" || v == "yes";
    }
    true
}

pub fn run_send_message_hooks(message: &str) -> RustResult<RustPluginHookOutcome> {
    with_state(|st| {
        let mut text = message.to_string();
        let mut cancelled = false;
        let mut modified = false;
        let mut triggered = Vec::new();

        let mut ids: Vec<String> = st.cache.keys().cloned().collect();
        ids.sort();
        for id in ids {
            let Some(plugin) = st.cache.get(&id) else {
                continue;
            };
            if !plugin.info.enabled || plugin.send_actions.is_empty() {
                continue;
            }
            let mut plugin_ran = false;
            for (guard, action) in &plugin.send_actions {
                if let Some(gk) = guard {
                    if !setting_is_truthy(plugin, gk) {
                        continue;
                    }
                }
                match action {
                    SendAction::Replace { from, to } => {
                        if !from.is_empty() && text.contains(from.as_str()) {
                            text = text.replace(from.as_str(), to.as_str());
                            modified = true;
                            plugin_ran = true;
                        }
                    }
                    SendAction::Prefix { text: p } => {
                        if !p.is_empty() && !text.starts_with(p.as_str()) {
                            text = format!("{}{}", p, text);
                            modified = true;
                            plugin_ran = true;
                        }
                    }
                    SendAction::Suffix { text: s } => {
                        if !s.is_empty() && !text.ends_with(s.as_str()) {
                            text.push_str(s.as_str());
                            modified = true;
                            plugin_ran = true;
                        }
                    }
                    SendAction::UpperCase => {
                        let up = text.to_uppercase();
                        if up != text {
                            text = up;
                            modified = true;
                            plugin_ran = true;
                        }
                    }
                    SendAction::LowerCase => {
                        let lo = text.to_lowercase();
                        if lo != text {
                            text = lo;
                            modified = true;
                            plugin_ran = true;
                        }
                    }
                    SendAction::BlockIfContains { needle } => {
                        if text.contains(needle.as_str()) {
                            cancelled = true;
                            plugin_ran = true;
                            break;
                        }
                    }
                }
            }
            if plugin_ran {
                triggered.push(plugin.info.id.clone());
            }
            if cancelled {
                break;
            }
        }

        Ok(RustPluginHookOutcome {
            cancelled,
            modified,
            text,
            triggered_plugins: triggered,
        })
    })
}

/// Action returned by a native Rust plugin hook.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum NativeHookAction {
    Continue,
    Modify(String),
    Cancel,
}

/// Public trait implemented by native RustGram plugins.
pub trait NativeRustPlugin: Send + Sync {
    fn id(&self) -> &'static str;
    fn name(&self) -> &'static str;
    fn version(&self) -> &'static str;
    fn on_send_message(&self, text: &str) -> NativeHookAction;
}

/// Panic-isolated registry for native RustGram plugins.
#[derive(Default)]
pub struct NativePluginRegistry {
    plugins: Vec<Box<dyn NativeRustPlugin>>,
}

impl NativePluginRegistry {
    pub fn new() -> Self {
        Self { plugins: Vec::new() }
    }

    pub fn register(&mut self, plugin: Box<dyn NativeRustPlugin>) {
        let id = plugin.id();
        self.plugins.retain(|p| p.id() != id);
        self.plugins.push(plugin);
    }

    pub fn len(&self) -> usize {
        self.plugins.len()
    }

    pub fn is_empty(&self) -> bool {
        self.plugins.is_empty()
    }

    pub fn run_on_send_message(&self, input: &str) -> RustPluginHookOutcome {
        let mut text = input.to_string();
        let mut modified = false;
        let mut cancelled = false;
        let mut triggered = Vec::new();
        for plugin in &self.plugins {
            let outcome = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                plugin.on_send_message(&text)
            }));
            match outcome {
                Ok(NativeHookAction::Continue) => {}
                Ok(NativeHookAction::Modify(next)) => {
                    if next != text {
                        text = next;
                        modified = true;
                        triggered.push(plugin.id().to_string());
                    }
                }
                Ok(NativeHookAction::Cancel) => {
                    cancelled = true;
                    triggered.push(plugin.id().to_string());
                    break;
                }
                Err(_) => {
                    // Isolate panicking plugins so one buggy extension never crashes the client.
                    continue;
                }
            }
        }
        RustPluginHookOutcome {
            cancelled,
            modified,
            text,
            triggered_plugins: triggered,
        }
    }
}

/// Built-in reference native Rust plugin demonstrating safe message transformation.
pub struct QuickMacrosNativePlugin;

impl NativeRustPlugin for QuickMacrosNativePlugin {
    fn id(&self) -> &'static str {
        "rustgram.native.quick_macros"
    }

    fn name(&self) -> &'static str {
        "RustGram Quick Macros"
    }

    fn version(&self) -> &'static str {
        "1.0.0"
    }

    fn on_send_message(&self, text: &str) -> NativeHookAction {
        if !text.contains(".shrug") && !text.contains(".check") {
            return NativeHookAction::Continue;
        }
        let next = text
            .replace(".shrug", r#"¯\_(ツ)_/¯"#)
            .replace(".check", "✅");
        NativeHookAction::Modify(next)
    }
}

#[cfg(test)]
mod native_plugin_tests {
    use super::*;

    struct PanickingPlugin;
    impl NativeRustPlugin for PanickingPlugin {
        fn id(&self) -> &'static str { "test.panic" }
        fn name(&self) -> &'static str { "Panic" }
        fn version(&self) -> &'static str { "0.1.0" }
        fn on_send_message(&self, _text: &str) -> NativeHookAction {
            panic!("boom");
        }
    }

    #[test]
    fn native_registry_transforms_and_isolates_panics() {
        let mut reg = NativePluginRegistry::new();
        reg.register(Box::new(PanickingPlugin));
        reg.register(Box::new(QuickMacrosNativePlugin));
        assert_eq!(reg.len(), 2);
        let out = reg.run_on_send_message("hello .check .shrug");
        assert!(!out.cancelled);
        assert!(out.modified);
        assert_eq!(out.text, r#"hello ✅ ¯\_(ツ)_/¯"#);
        assert_eq!(out.triggered_plugins, vec!["rustgram.native.quick_macros".to_string()]);
    }
}
