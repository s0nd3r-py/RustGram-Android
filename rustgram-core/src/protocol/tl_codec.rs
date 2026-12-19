use bytes::{BufMut, BytesMut};
use crate::error::{RustGramError, RustResult};

pub struct TlWriter {
    buf: BytesMut,
}

impl TlWriter {
    pub fn with_capacity(cap: usize) -> Self {
        Self {
            buf: BytesMut::with_capacity(cap),
        }
    }

    pub fn write_u32(&mut self, v: u32) {
        self.buf.put_u32_le(v);
    }

    pub fn write_i32(&mut self, v: i32) {
        self.buf.put_i32_le(v);
    }

    pub fn write_i64(&mut self, v: i64) {
        self.buf.put_i64_le(v);
    }

    pub fn write_f64(&mut self, v: f64) {
        self.buf.put_f64_le(v);
    }

    pub fn write_bool(&mut self, v: bool) {
        self.write_u32(if v { 0x9972_75b5 } else { 0xbc79_9737 });
    }

    pub fn write_bytes(&mut self, data: &[u8]) {
        let len = data.len();
        let header_len = if len <= 253 {
            self.buf.put_u8(len as u8);
            1
        } else {
            self.buf.put_u8(254);
            self.buf.put_u8((len & 0xFF) as u8);
            self.buf.put_u8(((len >> 8) & 0xFF) as u8);
            self.buf.put_u8(((len >> 16) & 0xFF) as u8);
            4
        };
        self.buf.extend_from_slice(data);
        let pad = (4 - ((header_len + len) % 4)) % 4;
        for _ in 0..pad {
            self.buf.put_u8(0);
        }
    }

    pub fn write_str(&mut self, text: &str) {
        self.write_bytes(text.as_bytes());
    }

    pub fn into_vec(self) -> Vec<u8> {
        self.buf.to_vec()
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
        let v = u32::from_le_bytes([
            self.data[self.pos],
            self.data[self.pos + 1],
            self.data[self.pos + 2],
            self.data[self.pos + 3],
        ]);
        self.pos += 4;
        Ok(v)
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
        let v = i64::from_le_bytes([
            self.data[self.pos],
            self.data[self.pos + 1],
            self.data[self.pos + 2],
            self.data[self.pos + 3],
            self.data[self.pos + 4],
            self.data[self.pos + 5],
            self.data[self.pos + 6],
            self.data[self.pos + 7],
        ]);
        self.pos += 8;
        Ok(v)
    }

    pub fn read_f64(&mut self) -> RustResult<f64> {
        let bits = self.read_i64()? as u64;
        Ok(f64::from_bits(bits))
    }

    pub fn read_bool(&mut self) -> RustResult<bool> {
        match self.read_u32()? {
            0x9972_75b5 => Ok(true),
            0xbc79_9737 => Ok(false),
            other => Err(RustGramError::Protocol {
                reason: format!("Invalid TL bool constructor 0x{:08x}", other),
            }),
        }
    }

    pub fn read_bytes(&mut self) -> RustResult<&'a [u8]> {
        if self.remaining() < 1 {
            return Err(RustGramError::Protocol {
                reason: "Unexpected EOF reading bytes length".to_string(),
            });
        }
        let first = self.data[self.pos];
        let (len, header_len) = if first <= 253 {
            self.pos += 1;
            (first as usize, 1usize)
        } else {
            if self.remaining() < 4 {
                return Err(RustGramError::Protocol {
                    reason: "Unexpected EOF reading extended bytes length".to_string(),
                });
            }
            let l = (self.data[self.pos + 1] as usize)
                | ((self.data[self.pos + 2] as usize) << 8)
                | ((self.data[self.pos + 3] as usize) << 16);
            self.pos += 4;
            (l, 4usize)
        };
        if self.remaining() < len {
            return Err(RustGramError::Protocol {
                reason: "Truncated TL byte payload".to_string(),
            });
        }
        let slice = &self.data[self.pos..self.pos + len];
        self.pos += len;
        let pad = (4 - ((header_len + len) % 4)) % 4;
        if self.remaining() < pad {
            return Err(RustGramError::Protocol {
                reason: "Truncated TL padding".to_string(),
            });
        }
        self.pos += pad;
        Ok(slice)
    }

    pub fn read_str(&mut self) -> RustResult<String> {
        let raw = self.read_bytes()?;
        String::from_utf8(raw.to_vec()).map_err(|_| RustGramError::Protocol {
            reason: "Invalid UTF-8 in TL string".to_string(),
        })
    }
}
