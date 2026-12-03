#![allow(dead_code)]
use crate::error::{RustGramError, RustResult};

include!(concat!(env!("OUT_DIR"), "/tl_generated.rs"));

pub struct TlWriter {
    buf: Vec<u8>,
}

impl TlWriter {
    pub fn with_capacity(cap: usize) -> Self {
        Self {
            buf: Vec::with_capacity(cap),
        }
    }

    pub fn write_u32(&mut self, v: u32) {
        self.buf.extend_from_slice(&v.to_le_bytes());
    }

    pub fn write_i32(&mut self, v: i32) {
        self.buf.extend_from_slice(&v.to_le_bytes());
    }

    pub fn write_i64(&mut self, v: i64) {
        self.buf.extend_from_slice(&v.to_le_bytes());
    }

    pub fn write_u64(&mut self, v: u64) {
        self.buf.extend_from_slice(&v.to_le_bytes());
    }

    pub fn write_raw(&mut self, data: &[u8]) {
        self.buf.extend_from_slice(data);
    }

    pub fn write_bytes(&mut self, data: &[u8]) {
        let len = data.len();
        if len <= 253 {
            self.buf.push(len as u8);
            self.buf.extend_from_slice(data);
            let total = 1 + len;
            let pad = (4 - (total % 4)) % 4;
            for _ in 0..pad {
                self.buf.push(0);
            }
        } else {
            self.buf.push(254);
            self.buf.push((len & 0xFF) as u8);
            self.buf.push(((len >> 8) & 0xFF) as u8);
            self.buf.push(((len >> 16) & 0xFF) as u8);
            self.buf.extend_from_slice(data);
            let total = 4 + len;
            let pad = (4 - (total % 4)) % 4;
            for _ in 0..pad {
                self.buf.push(0);
            }
        }
    }

    pub fn write_string(&mut self, s: &str) {
        self.write_bytes(s.as_bytes());
    }

    pub fn finish(self) -> Vec<u8> {
        self.buf
    }
}

pub struct TlReader<'a> {
    data: &'a [u8],
    pos: usize,
}

impl<'a> TlReader<'a> {
    pub fn new(data: &'a [u8]) -> Self {
        Self { data, pos: 0 }
    }

    pub fn remaining(&self) -> usize {
        self.data.len().saturating_sub(self.pos)
    }

    pub fn read_u32(&mut self) -> RustResult<u32> {
        if self.remaining() < 4 {
            return Err(RustGramError::Protocol {
                reason: "Unexpected EOF reading u32".to_string(),
            });
        }
        let slice = &self.data[self.pos..self.pos + 4];
        self.pos += 4;
        Ok(u32::from_le_bytes([slice[0], slice[1], slice[2], slice[3]]))
    }

    pub fn read_i32(&mut self) -> RustResult<i32> {
        Ok(self.read_u32()? as i32)
    }

    pub fn read_i64(&mut self) -> RustResult<i64> {
        if self.remaining() < 8 {
            return Err(RustGramError::Protocol {
                reason: "Unexpected EOF reading i64".to_string(),
            });
        }
        let slice = &self.data[self.pos..self.pos + 8];
        self.pos += 8;
        Ok(i64::from_le_bytes([
            slice[0], slice[1], slice[2], slice[3], slice[4], slice[5], slice[6], slice[7],
        ]))
    }

    pub fn read_raw(&mut self, len: usize) -> RustResult<&'a [u8]> {
        if self.remaining() < len {
            return Err(RustGramError::Protocol {
                reason: "Unexpected EOF reading raw slice".to_string(),
            });
        }
        let slice = &self.data[self.pos..self.pos + len];
        self.pos += len;
        Ok(slice)
    }

    pub fn read_bytes(&mut self) -> RustResult<Vec<u8>> {
        if self.remaining() < 1 {
            return Err(RustGramError::Protocol {
                reason: "Unexpected EOF reading TL bytes length".to_string(),
            });
        }
        let first = self.data[self.pos];
        self.pos += 1;
        let (len, header_len) = if first < 254 {
            (usize::from(first), 1usize)
        } else {
            if self.remaining() < 3 {
                return Err(RustGramError::Protocol {
                    reason: "Unexpected EOF reading extended TL bytes length".to_string(),
                });
            }
            let b1 = usize::from(self.data[self.pos]);
            let b2 = usize::from(self.data[self.pos + 1]);
            let b3 = usize::from(self.data[self.pos + 2]);
            self.pos += 3;
            (b1 | (b2 << 8) | (b3 << 16), 4usize)
        };
        if self.remaining() < len {
            return Err(RustGramError::Protocol {
                reason: "Unexpected EOF reading TL bytes payload".to_string(),
            });
        }
        let out = self.data[self.pos..self.pos + len].to_vec();
        self.pos += len;
        let pad = (4 - ((header_len + len) % 4)) % 4;
        if self.remaining() < pad {
            return Err(RustGramError::Protocol {
                reason: "Unexpected EOF reading TL bytes padding".to_string(),
            });
        }
        self.pos += pad;
        Ok(out)
    }
}

pub fn build_ping_delay_disconnect(ping_id: i64, disconnect_delay: i32) -> Vec<u8> {
    let mut w = TlWriter::with_capacity(16);
    w.write_u32(TL_FN_PING_DELAY_DISCONNECT);
    w.write_i64(ping_id);
    w.write_i32(disconnect_delay);
    w.finish()
}

pub fn build_get_difference(pts: i32, date: i32, qts: i32) -> Vec<u8> {
    let ctor = lookup_constructor_by_name("updates.getDifference").unwrap_or(0x19c2f763);
    let mut w = TlWriter::with_capacity(24);
    w.write_u32(ctor);
    w.write_i32(0);
    w.write_i32(pts);
    w.write_i32(date);
    w.write_i32(qts);
    w.finish()
}

pub fn build_upload_get_file(
    location_tl: &[u8],
    offset: i64,
    limit: i32,
    cdn_supported: bool,
) -> Vec<u8> {
    let ctor = lookup_constructor_by_name("upload.getFile").unwrap_or(0xbe5335be);
    let mut w = TlWriter::with_capacity(24 + location_tl.len());
    w.write_u32(ctor);
    let flags = if cdn_supported { 1i32 << 1 } else { 0 };
    w.write_i32(flags);
    w.write_raw(location_tl);
    w.write_i64(offset);
    w.write_i32(limit);
    w.finish()
}
