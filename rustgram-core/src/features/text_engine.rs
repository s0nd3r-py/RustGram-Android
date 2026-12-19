#[derive(uniffi::Record, Clone, Debug, PartialEq, Eq)]
pub struct RustTextEntity {
    pub kind: u8,
    pub offset_utf16: u32,
    pub length_utf16: u32,
}

fn utf16_len(s: &str) -> u32 {
    s.encode_utf16().count() as u32
}

fn is_token_char(c: char) -> bool {
    c.is_alphanumeric() || c == '_'
}

pub fn scan_text_entities(text: &str) -> Vec<RustTextEntity> {
    let mut entities = Vec::new();
    let bytes = text.as_bytes();
    let len = bytes.len();
    let mut i = 0usize;
    let mut utf16_pos = 0u32;

    while i < len {
        let rest = &text[i..];
        if rest.starts_with("https://") || rest.starts_with("http://") {
            let mut end = i;
            while end < len {
                let Some(ch) = text[end..].chars().next() else {
                    break;
                };
                if ch.is_whitespace() || matches!(ch, '<' | '>' | '"' | '\'' | ')' | ']') {
                    break;
                }
                end += ch.len_utf8();
            }
            let slice = &text[i..end];
            let l16 = utf16_len(slice);
            entities.push(RustTextEntity {
                kind: 0,
                offset_utf16: utf16_pos,
                length_utf16: l16,
            });
            utf16_pos += l16;
            i = end;
            continue;
        }

        let Some(ch) = rest.chars().next() else {
            break;
        };

        if (ch == '@' || ch == '#' || ch == '/')
            && (i == 0 || text[..i].chars().next_back().map_or(true, |p| p.is_whitespace()))
        {
            let mut end = i + ch.len_utf8();
            while end < len {
                let Some(nc) = text[end..].chars().next() else {
                    break;
                };
                if !is_token_char(nc) {
                    break;
                }
                end += nc.len_utf8();
            }
            if end > i + ch.len_utf8() {
                let l16 = utf16_len(&text[i..end]);
                let kind = match ch {
                    '@' => 1,
                    '#' => 2,
                    _ => 3,
                };
                entities.push(RustTextEntity {
                    kind,
                    offset_utf16: utf16_pos,
                    length_utf16: l16,
                });
                utf16_pos += l16;
                i = end;
                continue;
            }
        }

        if ch == '`' && !rest.starts_with("```") {
            if let Some(close_rel) = text[i + 1..].find('`') {
                let close_idx = i + 1 + close_rel + 1;
                let l16 = utf16_len(&text[i..close_idx]);
                entities.push(RustTextEntity {
                    kind: 4,
                    offset_utf16: utf16_pos,
                    length_utf16: l16,
                });
                utf16_pos += l16;
                i = close_idx;
                continue;
            }
        }

        utf16_pos += ch.len_utf16() as u32;
        i += ch.len_utf8();
    }

    entities
}

pub fn normalize_search_query(query: &str) -> String {
    let mut out = String::with_capacity(query.len());
    let mut prev_space = true;
    for ch in query.trim().chars() {
        let lower = ch.to_lowercase();
        for lc in lower {
            if lc.is_whitespace() {
                if !prev_space {
                    out.push(' ');
                    prev_space = true;
                }
            } else {
                out.push(lc);
                prev_space = false;
            }
        }
    }
    if out.ends_with(' ') {
        out.pop();
    }
    out
}

pub fn crc32_bytes(data: &[u8]) -> u32 {
    let mut crc: u32 = 0xFFFF_FFFF;
    for &b in data {
        crc ^= u32::from(b);
        for _ in 0..8 {
            let mask = (crc & 1).wrapping_neg();
            crc = (crc >> 1) ^ (0xEDB8_8320 & mask);
        }
    }
    !crc
}
