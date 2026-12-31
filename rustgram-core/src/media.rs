use crate::error::{RustGramError, RustResult};
use crate::runtime::rayon_pool;
use flate2::read::{GzDecoder, MultiGzDecoder};
use flate2::{Decompress, FlushDecompress, Status};
use rayon::prelude::*;
use std::fs::File;
use std::io::{Cursor, Read};

const MAX_TGS_UNCOMPRESSED_BYTES: usize = 16 * 1024 * 1024;
const MAX_WIDGET_BYTES: usize = 16 * 1024 * 1024;

pub fn inflate_widget(payload: &[u8]) -> RustResult<Vec<u8>> {
    let invalid = || RustGramError::Protocol {
        reason: "Invalid or oversized widget payload".into(),
    };
    if payload.is_empty() || payload.len() > MAX_WIDGET_BYTES {
        return Err(invalid());
    }
    let mut out = Vec::with_capacity(payload.len().min(65536));
    if payload.starts_with(&[0x1f, 0x8b]) {
        MultiGzDecoder::new(payload)
            .take((MAX_WIDGET_BYTES + 1) as u64)
            .read_to_end(&mut out)?;
        if out.len() > MAX_WIDGET_BYTES {
            return Err(invalid());
        }
        return Ok(out);
    }
    let mut stream = Decompress::new(true);
    let mut buffer = [0u8; 8192];
    loop {
        let offset = stream.total_in() as usize;
        let status = stream
            .decompress(&payload[offset..], &mut buffer, FlushDecompress::None)
            .map_err(|_| invalid())?;
        let written = stream.total_out() as usize - out.len();
        if written > MAX_WIDGET_BYTES - out.len() {
            return Err(invalid());
        }
        out.extend_from_slice(&buffer[..written]);
        if status == Status::StreamEnd {
            return Ok(out);
        }
        if written == 0 && stream.total_in() as usize == offset {
            return Err(invalid());
        }
    }
}

// Keep this byte-for-byte compatible with Bitmaps.header. In particular, SOF0
// starts at 158 and its height/width low bytes are at 164/166.
const STRIPPED_JPEG_HEADER: &[u8; 623] = &[
    0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10, 0x4a, 0x46, 0x49, 0x46, 0x00, 0x01, 0x01, 0x00, 0x00,
    0x01, 0x00, 0x01, 0x00, 0x00, 0xff, 0xdb, 0x00, 0x43, 0x00, 0x28, 0x1c, 0x1e, 0x23, 0x1e,
    0x19, 0x28, 0x23, 0x21, 0x23, 0x2d, 0x2b, 0x28, 0x30, 0x3c, 0x64, 0x41, 0x3c, 0x37, 0x37,
    0x3c, 0x7b, 0x58, 0x5d, 0x49, 0x64, 0x91, 0x80, 0x99, 0x96, 0x8f, 0x80, 0x8c, 0x8a, 0xa0,
    0xb4, 0xe6, 0xc3, 0xa0, 0xaa, 0xda, 0xad, 0x8a, 0x8c, 0xc8, 0xff, 0xcb, 0xda, 0xee, 0xf5,
    0xff, 0xff, 0xff, 0x9b, 0xc1, 0xff, 0xff, 0xff, 0xfa, 0xff, 0xe6, 0xfd, 0xff, 0xf8, 0xff,
    0xdb, 0x00, 0x43, 0x01, 0x2b, 0x2d, 0x2d, 0x3c, 0x35, 0x3c, 0x76, 0x41, 0x41, 0x76, 0xf8,
    0xa5, 0x8c, 0xa5, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8,
    0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8,
    0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8,
    0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xf8, 0xff, 0xc0, 0x00, 0x11, 0x08, 0x00, 0x1e, 0x00,
    0x28, 0x03, 0x01, 0x22, 0x00, 0x02, 0x11, 0x01, 0x03, 0x11,
    0x01, 0xff, 0xc4, 0x00, 0x1f, 0x00, 0x00, 0x01, 0x05, 0x01, 0x01, 0x01, 0x01, 0x01, 0x01,
    0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07,
    0x08, 0x09, 0x0a, 0x0b, 0xff, 0xc4, 0x00, 0xb5, 0x10, 0x00, 0x02, 0x01, 0x03, 0x03, 0x02,
    0x04, 0x03, 0x05, 0x05, 0x04, 0x04, 0x00, 0x00, 0x01, 0x7d, 0x01, 0x02, 0x03, 0x00, 0x04,
    0x11, 0x05, 0x12, 0x21, 0x31, 0x41, 0x06, 0x13, 0x51, 0x61, 0x07, 0x22, 0x71, 0x14, 0x32,
    0x81, 0x91, 0xa1, 0x08, 0x23, 0x42, 0xb1, 0xc1, 0x15, 0x52, 0xd1, 0xf0, 0x24, 0x33, 0x62,
    0x72, 0x82, 0x09, 0x0a, 0x16, 0x17, 0x18, 0x19, 0x1a, 0x25, 0x26, 0x27, 0x28, 0x29, 0x2a,
    0x34, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3a, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49, 0x4a,
    0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5a, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69,
    0x6a, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7a, 0x83, 0x84, 0x85, 0x86, 0x87, 0x88,
    0x89, 0x8a, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9a, 0xa2, 0xa3, 0xa4, 0xa5,
    0xa6, 0xa7, 0xa8, 0xa9, 0xaa, 0xb2, 0xb3, 0xb4, 0xb5, 0xb6, 0xb7, 0xb8, 0xb9, 0xba, 0xc2,
    0xc3, 0xc4, 0xc5, 0xc6, 0xc7, 0xc8, 0xc9, 0xca, 0xd2, 0xd3, 0xd4, 0xd5, 0xd6, 0xd7, 0xd8,
    0xd9, 0xda, 0xe1, 0xe2, 0xe3, 0xe4, 0xe5, 0xe6, 0xe7, 0xe8, 0xe9, 0xea, 0xf1, 0xf2, 0xf3,
    0xf4, 0xf5, 0xf6, 0xf7, 0xf8, 0xf9, 0xfa, 0xff, 0xc4, 0x00, 0x1f, 0x01, 0x00, 0x03, 0x01,
    0x01, 0x01, 0x01, 0x01, 0x01, 0x01, 0x01, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x01,
    0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0a, 0x0b, 0xff, 0xc4, 0x00, 0xb5, 0x11,
    0x00, 0x02, 0x01, 0x02, 0x04, 0x04, 0x03, 0x04, 0x07, 0x05, 0x04, 0x04, 0x00, 0x01, 0x02,
    0x77, 0x00, 0x01, 0x02, 0x03, 0x11, 0x04, 0x05, 0x21, 0x31, 0x06, 0x12, 0x41, 0x51, 0x07,
    0x61, 0x71, 0x13, 0x22, 0x32, 0x81, 0x08, 0x14, 0x42, 0x91, 0xa1, 0xb1, 0xc1, 0x09, 0x23,
    0x33, 0x52, 0xf0, 0x15, 0x62, 0x72, 0xd1, 0x0a, 0x16, 0x24, 0x34, 0xe1, 0x25, 0xf1, 0x17,
    0x18, 0x19, 0x1a, 0x26, 0x27, 0x28, 0x29, 0x2a, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3a, 0x43,
    0x44, 0x45, 0x46, 0x47, 0x48, 0x49, 0x4a, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5a,
    0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69, 0x6a, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79,
    0x7a, 0x82, 0x83, 0x84, 0x85, 0x86, 0x87, 0x88, 0x89, 0x8a, 0x92, 0x93, 0x94, 0x95, 0x96,
    0x97, 0x98, 0x99, 0x9a, 0xa2, 0xa3, 0xa4, 0xa5, 0xa6, 0xa7, 0xa8, 0xa9, 0xaa, 0xb2, 0xb3,
    0xb4, 0xb5, 0xb6, 0xb7, 0xb8, 0xb9, 0xba, 0xc2, 0xc3, 0xc4, 0xc5, 0xc6, 0xc7, 0xc8, 0xc9,
    0xca, 0xd2, 0xd3, 0xd4, 0xd5, 0xd6, 0xd7, 0xd8, 0xd9, 0xda, 0xe2, 0xe3, 0xe4, 0xe5, 0xe6,
    0xe7, 0xe8, 0xe9, 0xea, 0xf2, 0xf3, 0xf4, 0xf5, 0xf6, 0xf7, 0xf8, 0xf9, 0xfa, 0xff, 0xda,
    0x00, 0x0c, 0x03, 0x01, 0x00, 0x02, 0x11, 0x03, 0x11, 0x00, 0x3f, 0x00,
];

pub fn decompress_tgs_bytes(compressed: &[u8]) -> RustResult<Vec<u8>> {
    if compressed.is_empty() {
        return Err(RustGramError::InvalidArgument {
            reason: "Empty TGS payload".to_string(),
        });
    }
    if compressed.first() == Some(&b'{') {
        if compressed.len() > MAX_TGS_UNCOMPRESSED_BYTES {
            return Err(RustGramError::Protocol {
                reason: "TGS payload exceeds maximum uncompressed size".to_string(),
            });
        }
        return Ok(compressed.to_vec());
    }
    decompress_tgs_gzip(Cursor::new(compressed), compressed.len())
}

pub fn decompress_tgs_file(path: &str) -> RustResult<Vec<u8>> {
    let pool = rayon_pool()?;
    pool.install(|| {
        let mut f = File::open(path)?;
        let mut first = [0u8; 1];
        f.read_exact(&mut first)?;
        if first[0] == b'{' {
            let mut out = Vec::with_capacity(MAX_TGS_UNCOMPRESSED_BYTES.min(4096));
            out.push(first[0]);
            let mut limited = f.take(MAX_TGS_UNCOMPRESSED_BYTES as u64);
            limited.read_to_end(&mut out)?;
            if out.len() > MAX_TGS_UNCOMPRESSED_BYTES {
                return Err(RustGramError::Protocol {
                    reason: "TGS payload exceeds maximum uncompressed size".to_string(),
                });
            }
            return Ok(out);
        }
        decompress_tgs_gzip(Cursor::new(first).chain(f), 4096)
    })
}

fn decompress_tgs_gzip<R: Read>(reader: R, initial_capacity: usize) -> RustResult<Vec<u8>> {
    let decoder = GzDecoder::new(reader);
    let mut limited = decoder.take((MAX_TGS_UNCOMPRESSED_BYTES + 1) as u64);
    let mut out = Vec::with_capacity(initial_capacity.min(MAX_TGS_UNCOMPRESSED_BYTES + 1));
    limited.read_to_end(&mut out)?;
    if out.len() > MAX_TGS_UNCOMPRESSED_BYTES {
        return Err(RustGramError::Protocol {
            reason: "TGS payload exceeds maximum uncompressed size".to_string(),
        });
    }
    Ok(out)
}

pub fn decompress_tgs_batch(items: Vec<Vec<u8>>) -> RustResult<Vec<Vec<u8>>> {
    let pool = rayon_pool()?;
    pool.install(|| {
        items
            .par_iter()
            .map(|item| decompress_tgs_bytes(item))
            .collect()
    })
}

pub fn decode_stripped_thumb_jpeg(stripped: &[u8]) -> RustResult<Vec<u8>> {
    if stripped.len() <= 3 || stripped[0] != 0x01 || stripped[1] == 0 || stripped[2] == 0 {
        return Err(RustGramError::InvalidArgument {
            reason: "Invalid stripped thumb header".to_string(),
        });
    }
    let height = stripped[1];
    let width = stripped[2];
    let mut out = Vec::with_capacity(STRIPPED_JPEG_HEADER.len() + stripped.len() + 2);
    out.extend_from_slice(STRIPPED_JPEG_HEADER);
    out[164] = height;
    out[166] = width;
    out.extend_from_slice(&stripped[3..]);
    out.push(0xff);
    out.push(0xd9);
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn stripped_header_matches_android_fallback() {
        let java = include_str!("../../TMessagesProj/src/main/java/org/telegram/messenger/Bitmaps.java");
        let header = java.split("header = new byte[]{").nth(1).unwrap();
        let header = header.split("};").next().unwrap();
        let bytes: Vec<u8> = header
            .split("0x")
            .skip(1)
            .map(|value| u8::from_str_radix(&value[..2], 16).unwrap())
            .collect();
        assert_eq!(STRIPPED_JPEG_HEADER.as_slice(), bytes);
    }

    #[test]
    fn stripped_header_has_valid_segment_boundaries() {
        assert_eq!(&STRIPPED_JPEG_HEADER[..2], &[0xff, 0xd8]);
        let mut offset = 2;
        // Two quantization tables, SOF0, four Huffman tables, then SOS.
        for (marker, length) in [
            (0xe0, 16),
            (0xdb, 67),
            (0xdb, 67),
            (0xc0, 17),
            (0xc4, 31),
            (0xc4, 181),
            (0xc4, 31),
            (0xc4, 181),
            (0xda, 12),
        ] {
            assert_eq!(&STRIPPED_JPEG_HEADER[offset..offset + 2], &[0xff, marker]);
            let actual = u16::from_be_bytes([
                STRIPPED_JPEG_HEADER[offset + 2],
                STRIPPED_JPEG_HEADER[offset + 3],
            ]) as usize;
            assert_eq!(actual, length);
            offset += 2 + actual;
        }
        assert_eq!(offset, STRIPPED_JPEG_HEADER.len());
    }

    #[test]
    fn stripped_dimensions_and_scan_bytes_are_preserved() {
        for (height, width) in [(30, 40), (40, 30), (1, 255), (255, 1), (128, 200)] {
            let stripped = [1, height, width, 0x12, 0xff, 0x00, 0x34];
            let jpeg = decode_stripped_thumb_jpeg(&stripped).unwrap();
            let mut expected_header = *STRIPPED_JPEG_HEADER;
            expected_header[164] = height;
            expected_header[166] = width;
            assert_eq!(&jpeg[..623], &expected_header);
            assert_eq!(&jpeg[623..], &[0x12, 0xff, 0x00, 0x34, 0xff, 0xd9]);
            assert_eq!(u16::from_be_bytes([jpeg[163], jpeg[164]]), height as u16);
            assert_eq!(u16::from_be_bytes([jpeg[165], jpeg[166]]), width as u16);
        }
    }

    #[test]
    fn stripped_invalid_envelope_is_rejected() {
        for stripped in [
            &[][..],
            &[1],
            &[1, 30],
            &[1, 30, 40],
            &[0, 30, 40, 0],
            &[2, 30, 40, 0],
            &[1, 0, 40, 0],
            &[1, 30, 0, 0],
        ] {
            assert!(decode_stripped_thumb_jpeg(stripped).is_err(), "{stripped:?}");
        }
    }

    #[test]
    fn widget_streams_require_complete_data() {
        use flate2::write::{GzEncoder, ZlibEncoder};
        use flate2::Compression;
        use std::io::Write;
        let data = "Привет 🧩".repeat(2048);
        let mut gzip = GzEncoder::new(Vec::new(), Compression::fast());
        let mut zlib = ZlibEncoder::new(Vec::new(), Compression::fast());
        gzip.write_all(data.as_bytes()).unwrap();
        zlib.write_all(data.as_bytes()).unwrap();
        for mut payload in [gzip.finish().unwrap(), zlib.finish().unwrap()] {
            assert_eq!(inflate_widget(&payload).unwrap(), data.as_bytes());
            payload.pop();
            assert!(inflate_widget(&payload).is_err());
        }
        assert!(inflate_widget(b"invalid").is_err());
        assert!(inflate_widget(b"").is_err());
    }

    #[test]
    fn widget_limit_is_inclusive() {
        use flate2::write::ZlibEncoder;
        use flate2::Compression;
        use std::io::Write;
        for size in [MAX_WIDGET_BYTES, MAX_WIDGET_BYTES + 1] {
            let mut encoder = ZlibEncoder::new(Vec::new(), Compression::fast());
            encoder.write_all(&vec![0; size]).unwrap();
            let decoded = inflate_widget(&encoder.finish().unwrap());
            assert_eq!(decoded.ok().map(|v| v.len()), (size == MAX_WIDGET_BYTES).then_some(size));
        }
    }

    #[test]
    fn tgs_file_handles_raw_gzip_and_invalid_input() {
        use flate2::write::GzEncoder;
        use flate2::Compression;
        use std::io::Write;
        let path = std::env::temp_dir().join(format!("rustgram-{}-media.tgs", std::process::id()));
        let name = path.to_str().unwrap();
        let mut encoder = GzEncoder::new(Vec::new(), Compression::fast());
        encoder.write_all(b"{}").unwrap();
        for bytes in [b"{}".to_vec(), encoder.finish().unwrap()] {
            std::fs::write(&path, bytes).unwrap();
            assert_eq!(decompress_tgs_file(name).unwrap(), b"{}");
        }
        for bytes in [vec![], vec![0x1f, 0x8b], vec![b'{'; MAX_TGS_UNCOMPRESSED_BYTES + 1]] {
            std::fs::write(&path, bytes).unwrap();
            assert!(decompress_tgs_file(name).is_err());
        }
        std::fs::remove_file(path).unwrap();
    }

    #[test]
    fn oversized_plain_tgs_is_rejected() {
        let mut payload = vec![b'{'; MAX_TGS_UNCOMPRESSED_BYTES + 1];
        payload[1] = b'\"';
        assert!(decompress_tgs_bytes(&payload).is_err());
    }

    #[test]
    fn oversized_gzip_tgs_is_rejected() {
        use flate2::write::GzEncoder;
        use flate2::Compression;
        use std::io::Write;

        let mut encoder = GzEncoder::new(Vec::new(), Compression::fast());
        encoder
            .write_all(&vec![b'a'; MAX_TGS_UNCOMPRESSED_BYTES + 1])
            .unwrap();
        let compressed = encoder.finish().unwrap();
        assert!(decompress_tgs_bytes(&compressed).is_err());
    }
}
