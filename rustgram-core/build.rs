use std::collections::BTreeMap;
use std::env;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};

#[derive(Clone, Debug)]
struct TlEntry {
    id: u32,
    name: String,
    return_type: String,
    is_function: bool,
}

fn crc32(bytes: &[u8]) -> u32 {
    let mut crc: u32 = 0xFFFF_FFFF;
    for &b in bytes {
        crc ^= u32::from(b);
        for _ in 0..8 {
            let mask = (crc & 1).wrapping_neg();
            crc = (crc >> 1) ^ (0xEDB8_8320 & mask);
        }
    }
    !crc
}

fn sanitize_ident(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for ch in raw.chars() {
        if ch.is_ascii_alphanumeric() {
            out.push(ch.to_ascii_uppercase());
        } else {
            out.push('_');
        }
    }
    if out.starts_with(|c: char| c.is_ascii_digit()) {
        out.insert(0, '_');
    }
    out
}

fn parse_tl_file(path: &Path, entries: &mut BTreeMap<(bool, String), TlEntry>) {
    let Ok(content) = fs::read_to_string(path) else {
        return;
    };
    let mut is_function = false;
    for raw_line in content.lines() {
        let trimmed = raw_line.trim();
        if trimmed.is_empty() || trimmed.starts_with("//") {
            continue;
        }
        if trimmed == "---functions---" {
            is_function = true;
            continue;
        }
        if trimmed == "---types---" {
            is_function = false;
            continue;
        }
        let Some(no_semi) = trimmed.strip_suffix(';') else {
            continue;
        };
        let Some((lhs, rhs)) = no_semi.split_once('=') else {
            continue;
        };
        let return_type = rhs.trim();
        let lhs = lhs.trim();
        if lhs.is_empty() || return_type.is_empty() {
            continue;
        }
        let mut parts = lhs.split_whitespace();
        let Some(head) = parts.next() else {
            continue;
        };
        let (name, explicit_id) = if let Some((n, hex_str)) = head.split_once('#') {
            if n.is_empty() {
                continue;
            }
            let parsed = u32::from_str_radix(hex_str, 16).ok();
            (n, parsed)
        } else {
            if head == "int"
                || head == "long"
                || head == "double"
                || head == "string"
                || head == "bytes"
                || head == "int128"
                || head == "int256"
                || head == "vector"
                || head == "dummyHttpWait"
                || head == "rsa_public_key"
            {
                continue;
            }
            (head, None)
        };
        let id = match explicit_id {
            Some(v) => v,
            None => {
                let normalized = no_semi
                    .replace('{', "")
                    .replace('}', "")
                    .replace("?true", "true");
                crc32(normalized.as_bytes())
            }
        };
        entries.insert(
            (is_function, name.to_string()),
            TlEntry {
                id,
                name: name.to_string(),
                return_type: return_type.to_string(),
                is_function,
            },
        );
    }
}

fn parse_cpp_constructors(path: &Path, entries: &mut BTreeMap<(bool, String), TlEntry>) {
    let Ok(content) = fs::read_to_string(path) else {
        return;
    };
    let mut current_class = String::new();
    let mut constructor = None;
    let mut is_function = false;
    for raw_line in content.lines() {
        let trimmed = raw_line.trim();
        if let Some(rest) = trimmed.strip_prefix("class ") {
            if let Some(name) = rest.split_whitespace().next() {
                current_class = name.trim_end_matches(':').to_string();
                constructor = None;
                is_function = false;
            }
        }
        if let Some(rest) = trimmed.strip_prefix("static const uint32_t constructor = 0x") {
            let hex_part = rest.trim_end_matches(';').trim();
            if let Ok(id) = u32::from_str_radix(hex_part, 16) {
                constructor = Some(id);
            }
        }
        // The checked-in C++ schemas omit TL section markers. A request declares
        // deserializeResponse; classify after reading its complete class body.
        if trimmed.starts_with("TLObject *deserializeResponse(") {
            is_function = true;
        }
        if trimmed == "};" {
            if let Some(id) = constructor.take() {
                if !current_class.is_empty() {
                    let clean_name = current_class.strip_prefix("TL_").unwrap_or(&current_class);
                    let tl_name = clean_name.replacen('_', ".", 1);
                    entries
                        .entry((is_function, format!("tgnet.{}", clean_name)))
                        .or_insert(TlEntry {
                            id,
                            name: tl_name,
                            return_type: current_class.clone(),
                            is_function,
                        });
                }
            }
            current_class.clear();
        }
    }
}

fn parse_layer(tlrpc_path: &Path) -> i32 {
    let Ok(content) = fs::read_to_string(tlrpc_path) else {
        return 233;
    };
    for line in content.lines() {
        let trimmed = line.trim();
        if let Some(rest) = trimmed.strip_prefix("public static final int LAYER = ") {
            if let Some(num_str) = rest.strip_suffix(';') {
                if let Ok(layer) = num_str.trim().parse::<i32>() {
                    return layer;
                }
            }
        }
    }
    233
}

fn main() {
    let manifest_dir = match env::var("CARGO_MANIFEST_DIR") {
        Ok(v) => PathBuf::from(v),
        Err(_) => return,
    };
    if env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("android") {
        println!("cargo:rustc-link-lib=jnigraphics");
        println!("cargo:rustc-link-lib=android");
        println!("cargo:rustc-link-lib=GLESv2");
    }
    let out_dir = match env::var("OUT_DIR") {
        Ok(v) => PathBuf::from(v),
        Err(_) => return,
    };

    let candidates = [
        manifest_dir.join("../TMessagesProj/jni/tgnet/scheme.tl"),
        manifest_dir.join("../TMessagesProj/jni/td/td/generate/scheme/mtproto_api.tl"),
        manifest_dir.join("../TMessagesProj/jni/td/td/generate/scheme/telegram_api.tl"),
    ];
    let cpp_candidates = [
        manifest_dir.join("../TMessagesProj/jni/tgnet/MTProtoScheme.h"),
        manifest_dir.join("../TMessagesProj/jni/tgnet/ApiScheme.h"),
    ];
    let tlrpc_path = manifest_dir.join("../TMessagesProj/src/main/java/org/telegram/tgnet/TLRPC.java");

    for path in candidates.iter().chain(cpp_candidates.iter()) {
        if path.exists() {
            println!("cargo:rerun-if-changed={}", path.display());
        }
    }
    if tlrpc_path.exists() {
        println!("cargo:rerun-if-changed={}", tlrpc_path.display());
    }

    let mut entries = BTreeMap::new();
    for path in &candidates {
        if path.exists() {
            parse_tl_file(path, &mut entries);
        }
    }
    for path in &cpp_candidates {
        if path.exists() {
            parse_cpp_constructors(path, &mut entries);
        }
    }

    let layer = parse_layer(&tlrpc_path);
    let out_file = out_dir.join("tl_generated.rs");
    let mut file = match fs::File::create(&out_file) {
        Ok(f) => f,
        Err(_) => std::process::exit(1),
    };

    let mut buf = String::with_capacity(65536);
    buf.push_str(&format!("pub const TELEGRAM_LAYER: i32 = {};\n\n", layer));
    buf.push_str("#[derive(Clone, Copy, Debug, PartialEq, Eq)]\n");
    buf.push_str("pub struct TlConstructorMeta {\n");
    buf.push_str("    pub id: u32,\n");
    buf.push_str("    pub name: &'static str,\n");
    buf.push_str("    pub return_type: &'static str,\n");
    buf.push_str("    pub is_function: bool,\n");
    buf.push_str("}\n\n");

    let mut seen_consts = std::collections::HashSet::new();
    for entry in entries.values() {
        let prefix = if entry.is_function { "TL_FN_" } else { "TL_TYPE_" };
        let const_name = format!("{}{}", prefix, sanitize_ident(&entry.name));
        if seen_consts.insert(const_name.clone()) {
            buf.push_str(&format!(
                "pub const {}: u32 = 0x{:08x};\n",
                const_name, entry.id
            ));
        }
    }

    buf.push_str("\npub const TL_CONSTRUCTORS: &[TlConstructorMeta] = &[\n");
    for entry in entries.values() {
        buf.push_str(&format!(
            "    TlConstructorMeta {{ id: 0x{:08x}, name: {:?}, return_type: {:?}, is_function: {} }},\n",
            entry.id, entry.name, entry.return_type, entry.is_function
        ));
    }
    buf.push_str("];\n\n");

    buf.push_str("pub fn lookup_constructor(id: u32) -> Option<&'static TlConstructorMeta> {\n");
    buf.push_str("    TL_CONSTRUCTORS.iter().find(|item| item.id == id)\n");
    buf.push_str("}\n\n");
    buf.push_str("pub fn lookup_constructor_by_name(name: &str) -> Option<u32> {\n");
    buf.push_str("    TL_CONSTRUCTORS.iter().find(|item| item.name == name).map(|item| item.id)\n");
    buf.push_str("}\n");

    if file.write_all(buf.as_bytes()).is_err() {
        std::process::exit(1);
    }
}
