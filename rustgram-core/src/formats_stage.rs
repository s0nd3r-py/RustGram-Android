//! Allocation-light, byte-oriented parsers for the formats migration stage.
//!
//! The attheme wire format deliberately preserves each complete source line and
//! its byte offset. Android remains responsible for theme-key lookup, color
//! parsing, Monet resolution, and all UI effects.

#[derive(Debug, PartialEq, Eq)]
struct AtthemeLine<'a> {
    offset: usize,
    raw: &'a [u8],
    key: &'a [u8],
    value: &'a [u8],
}

fn parse_attheme_lines(input: &[u8]) -> Vec<AtthemeLine<'_>> {
    let mut result = Vec::new();
    let mut position = 0usize;

    loop {
        let window_end = position.saturating_add(1024).min(input.len());
        let mut line_start = position;
        let previous_position = position;
        let mut stopped_at_marker = false;
        for index in previous_position..window_end {
            if input[index] != b'\n' {
                continue;
            }
            let raw = &input[line_start..index];
            let (key, value) = if raw.starts_with(b"WPS") {
                (&raw[0..0], &raw[0..0])
            } else if let Some(equals) = raw.iter().position(|byte| *byte == b'=') {
                (&raw[..equals], &raw[equals + 1..])
            } else {
                (&raw[0..0], &raw[0..0])
            };
            result.push(AtthemeLine {
                offset: line_start,
                raw,
                key,
                value,
            });
            position = index + 1;
            line_start = position;
            if raw.starts_with(b"WPS") {
                stopped_at_marker = true;
                break;
            }
        }
        if stopped_at_marker {
            break;
        }
        // Each legacy read is a 1024-byte window beginning at the byte after
        // the last complete newline. Re-seeking that point lets a split line
        // continue in the next window; a line >1024 bytes remains unparsed.
        if position == previous_position {
            break;
        }
    }

    result
}

/// Encode complete lines as a stable little-endian JNI payload.
///
/// Layout: record-count u32, followed by records containing source-offset,
/// raw-length, key-length, and value-length (all u32), then those three byte
/// slices. WPS lines have empty key/value fields and remain present so Java can
/// derive the exact wallpaper payload offset.
pub fn parse_attheme(input: &[u8]) -> Option<Vec<u8>> {
    let lines = parse_attheme_lines(input);
    let count = u32::try_from(lines.len()).ok()?;
    let capacity = lines.iter().try_fold(4usize, |size, line| {
        size.checked_add(16)?
            .checked_add(line.raw.len())?
            .checked_add(line.key.len())?
            .checked_add(line.value.len())
    })?;
    let mut output = Vec::with_capacity(capacity);
    put_u32(&mut output, count);
    for line in lines {
        put_u32(&mut output, u32::try_from(line.offset).ok()?);
        put_u32(&mut output, u32::try_from(line.raw.len()).ok()?);
        put_u32(&mut output, u32::try_from(line.key.len()).ok()?);
        put_u32(&mut output, u32::try_from(line.value.len()).ok()?);
        output.extend_from_slice(line.raw);
        output.extend_from_slice(line.key);
        output.extend_from_slice(line.value);
    }
    Some(output)
}

fn put_u32(output: &mut Vec<u8>, value: u32) {
    output.extend_from_slice(&value.to_le_bytes());
}

const SVG_DECODE: &[u8] = b"AACAAAAHAAALMAAAQASTAVAAAZaacaaaahaaalmaaaqastava.az0123456789-,";

/// Decompress Telegram's compact SVG path bytes into the ASCII path string.
pub fn decompress_svg_path(input: &[u8]) -> Option<Vec<u8>> {
    let capacity = input.len().checked_mul(3)?.checked_add(2)?;
    let mut output = Vec::with_capacity(capacity);
    output.push(b'M');
    for &encoded in input {
        if encoded >= 192 {
            output.push(*SVG_DECODE.get((encoded - 192) as usize)?);
        } else {
            if encoded >= 128 {
                output.push(b',');
            } else if encoded >= 64 {
                output.push(b'-');
            }
            output.extend_from_slice((encoded & 63).to_string().as_bytes());
        }
    }
    output.push(b'z');
    Some(output)
}

#[cfg(target_os = "android")]
mod jni_bridge {
    use super::{decompress_svg_path, parse_attheme};
    use jni::objects::{JByteArray, JClass};
    use jni::sys::jbyteArray;
    use jni::JNIEnv;
    use std::ptr;

    #[no_mangle]
    pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustFormatsStage8_nativeParseAttheme(
        env: JNIEnv,
        _class: JClass,
        input: JByteArray,
    ) -> jbyteArray {
        if input.is_null() {
            return ptr::null_mut();
        }
        let bytes = match env.convert_byte_array(&input) {
            Ok(bytes) => bytes,
            Err(_) => {
                let _ = env.exception_clear();
                return ptr::null_mut();
            }
        };
        let Some(output) = parse_attheme(&bytes) else {
            return ptr::null_mut();
        };
        match env.byte_array_from_slice(&output) {
            Ok(array) => array.into_raw(),
            Err(_) => {
                let _ = env.exception_clear();
                ptr::null_mut()
            }
        }
    }

    #[no_mangle]
    pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustFormatsStage8_nativeDecompressSvgPath(
        env: JNIEnv,
        _class: JClass,
        input: JByteArray,
    ) -> jbyteArray {
        if input.is_null() {
            return ptr::null_mut();
        }
        let bytes = match env.convert_byte_array(&input) {
            Ok(bytes) => bytes,
            Err(_) => {
                let _ = env.exception_clear();
                return ptr::null_mut();
            }
        };
        let Some(output) = decompress_svg_path(&bytes) else {
            return ptr::null_mut();
        };
        match env.byte_array_from_slice(&output) {
            Ok(array) => array.into_raw(),
            Err(_) => {
                let _ = env.exception_clear();
                ptr::null_mut()
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::{decompress_svg_path, parse_attheme};

    #[test]
    fn attheme_keeps_exact_offsets_and_stops_after_wps() {
        let input = b"key=1\nWLS=https://example.test/a\nWPS=ignored\nkey=2\n";
        let output = parse_attheme(input).unwrap();
        let records = u32::from_le_bytes(output[..4].try_into().unwrap());
        assert_eq!(records, 3);
        let wps_offset = input.windows(3).position(|part| part == b"WPS").unwrap();
        assert_eq!(wps_offset, 33);
        assert_eq!(wps_offset + b"WPS=ignored\n".len(), 45);
        assert!(output.windows(3).any(|part| part == b"WPS"));
    }

    #[test]
    fn attheme_replays_1024_byte_read_window_and_preserves_malformed_values() {
        let mut input = vec![b'x'; 1018];
        input.extend_from_slice(b"\na=\xff\r\nWPSx=\nignored=1\n");
        let output = parse_attheme(&input).unwrap();
        let records = u32::from_le_bytes(output[..4].try_into().unwrap());
        assert_eq!(records, 3);
        assert!(output.windows(2).any(|part| part == b"\xff\r"));
    }

    #[test]
    fn svg_path_decoder_handles_all_byte_classes() {
        let output = decompress_svg_path(&[0, 64, 127, 128, 191, 192, 255]).unwrap();
        assert_eq!(output, b"M0-0-63,0,63A,z");
    }
}
