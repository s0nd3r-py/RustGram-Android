//! NativeByteBuffer, thread-safe bucketed BuffersStorage, ByteStream, and TLObject trait.
//!
//! Matches `TMessagesProj/jni/tgnet/NativeByteBuffer.cpp`, `BuffersStorage.cpp`,
//! `ByteStream.cpp`, and `TLObject.cpp` binary semantics bit-for-bit, while eliminating
//! unnecessary JNI `ByteBuffer.allocateDirect` round-trips for internal native buffers.

use std::collections::VecDeque;
use std::ops::{Deref, DerefMut};
use std::ptr::NonNull;
use std::sync::{Mutex, OnceLock};

use jni::objects::GlobalRef;
use jni::sys::jobject;
use jni::JNIEnv;

use super::TgNetError;

pub const BOOL_TRUE_CONSTRUCTOR: u32 = 0x9972_75b5;
pub const BOOL_FALSE_CONSTRUCTOR: u32 = 0xbc79_9737;

/// Pooled or size-calculator byte buffer matching C++ `NativeByteBuffer`.
pub struct NativeByteBuffer {
    storage: Box<[u8]>,
    calculate_size_only: bool,
    position: usize,
    limit: usize,
    capacity: usize,
    java_byte_buffer: Option<GlobalRef>,
}

impl NativeByteBuffer {
    pub fn new(size: usize) -> Self {
        let alloc_size = size;
        let storage = vec![0u8; alloc_size].into_boxed_slice();
        Self {
            storage,
            calculate_size_only: false,
            position: 0,
            limit: alloc_size,
            capacity: alloc_size,
            java_byte_buffer: None,
        }
    }

    pub fn new_size_calculator() -> Self {
        Self {
            storage: Box::new([]),
            calculate_size_only: true,
            position: 0,
            limit: 0,
            capacity: 0,
            java_byte_buffer: None,
        }
    }

    pub fn from_slice(data: &[u8]) -> Self {
        let mut buf = Self::new(data.len());
        buf.storage.copy_from_slice(data);
        buf
    }

    #[inline]
    pub fn position(&self) -> usize {
        self.position
    }

    #[inline]
    pub fn set_position(&mut self, position: usize) {
        if position <= self.limit {
            self.position = position;
        }
    }

    #[inline]
    pub fn capacity(&self) -> usize {
        self.capacity
    }

    #[inline]
    pub fn limit(&self) -> usize {
        self.limit
    }

    #[inline]
    pub fn set_limit(&mut self, limit: usize) {
        if limit > self.capacity {
            return;
        }
        if self.position > limit {
            self.position = limit;
        }
        self.limit = limit;
    }

    #[inline]
    pub fn remaining(&self) -> usize {
        self.limit.saturating_sub(self.position)
    }

    #[inline]
    pub fn has_remaining(&self) -> bool {
        self.position < self.limit
    }

    #[inline]
    pub fn clear_capacity(&mut self) {
        if self.calculate_size_only {
            self.capacity = 0;
        }
    }

    #[inline]
    pub fn flip(&mut self) {
        self.limit = self.position;
        self.position = 0;
    }

    #[inline]
    pub fn clear(&mut self) {
        self.position = 0;
        self.limit = self.capacity;
    }

    #[inline]
    pub fn rewind(&mut self) {
        self.position = 0;
    }

    pub fn compact(&mut self) {
        let rem = self.limit - self.position;
        self.storage.copy_within(self.position..self.limit, 0);
        self.position = rem;
        self.limit = self.capacity;
    }

    pub fn skip(&mut self, length: usize) {
        if !self.calculate_size_only {
            if length > self.limit.saturating_sub(self.position) {
                return;
            }
            self.position += length;
        } else {
            self.capacity += length;
        }
    }

    #[inline]
    pub fn as_bytes(&self) -> &[u8] {
        &self.storage[..self.limit]
    }

    #[inline]
    pub fn as_bytes_mut(&mut self) -> &mut [u8] {
        &mut self.storage[..self.limit]
    }

    #[inline]
    pub fn as_full_bytes(&self) -> &[u8] {
        &self.storage
    }

    #[inline]
    pub fn as_full_bytes_mut(&mut self) -> &mut [u8] {
        &mut self.storage
    }

    #[inline]
    pub fn as_written_slice(&self) -> &[u8] {
        &self.storage[..self.position]
    }

    #[inline]
    pub fn as_remaining_slice(&self) -> &[u8] {
        &self.storage[self.position..self.limit]
    }

    #[inline]
    pub fn as_remaining_slice_mut(&mut self) -> &mut [u8] {
        &mut self.storage[self.position..self.limit]
    }

    pub fn write_int32(&mut self, x: i32) -> Result<(), TgNetError> {
        if self.calculate_size_only {
            self.capacity += 4;
            return Ok(());
        }
        if self.position + 4 > self.limit {
            return Err(TgNetError::BufferOverflow("write int32"));
        }
        self.storage[self.position..self.position + 4].copy_from_slice(&x.to_le_bytes());
        self.position += 4;
        Ok(())
    }

    pub fn write_uint32(&mut self, x: u32) -> Result<(), TgNetError> {
        self.write_int32(x as i32)
    }

    pub fn write_int64(&mut self, x: i64) -> Result<(), TgNetError> {
        if self.calculate_size_only {
            self.capacity += 8;
            return Ok(());
        }
        if self.position + 8 > self.limit {
            return Err(TgNetError::BufferOverflow("write int64"));
        }
        self.storage[self.position..self.position + 8].copy_from_slice(&x.to_le_bytes());
        self.position += 8;
        Ok(())
    }

    pub fn write_uint64(&mut self, x: u64) -> Result<(), TgNetError> {
        self.write_int64(x as i64)
    }

    pub fn write_bool(&mut self, value: bool) -> Result<(), TgNetError> {
        if self.calculate_size_only {
            self.capacity += 4;
            return Ok(());
        }
        self.write_uint32(if value {
            BOOL_TRUE_CONSTRUCTOR
        } else {
            BOOL_FALSE_CONSTRUCTOR
        })
    }

    pub fn write_byte(&mut self, byte: u8) -> Result<(), TgNetError> {
        if self.calculate_size_only {
            self.capacity += 1;
            return Ok(());
        }
        if self.position + 1 > self.limit {
            return Err(TgNetError::BufferOverflow("write byte"));
        }
        self.storage[self.position] = byte;
        self.position += 1;
        Ok(())
    }

    pub fn write_bytes(&mut self, bytes: &[u8]) -> Result<(), TgNetError> {
        if self.calculate_size_only {
            self.capacity += bytes.len();
            return Ok(());
        }
        if self.position + bytes.len() > self.limit {
            return Err(TgNetError::BufferOverflow("write bytes"));
        }
        self.storage[self.position..self.position + bytes.len()].copy_from_slice(bytes);
        self.position += bytes.len();
        Ok(())
    }

    pub fn write_buffer_remaining(&mut self, other: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        let len = other.remaining();
        if len == 0 {
            return Ok(());
        }
        if self.calculate_size_only {
            self.capacity += len;
            return Ok(());
        }
        if self.position + len > self.limit {
            return Err(TgNetError::BufferOverflow("write bytes from buffer"));
        }
        self.storage[self.position..self.position + len]
            .copy_from_slice(&other.storage[other.position..other.limit]);
        self.position += len;
        other.position = other.limit;
        Ok(())
    }

    pub fn write_string(&mut self, s: &str) -> Result<(), TgNetError> {
        self.write_byte_array(s.as_bytes())
    }

    pub fn write_byte_array(&mut self, b: &[u8]) -> Result<(), TgNetError> {
        // The long TL prefix stores exactly 24 bits. Check the entire field
        // before advancing the cursor or modifying an existing frame.
        if b.len() > 0x00ff_ffff {
            return Err(TgNetError::BufferOverflow("TL byte array length"));
        }
        let header = if b.len() <= 253 { 1 } else { 4 };
        let total = (header + b.len() + 3) & !3;
        if self.calculate_size_only {
            self.capacity = self.capacity.checked_add(total)
                .ok_or(TgNetError::BufferOverflow("TL byte array size"))?;
            return Ok(());
        }
        if self.remaining() < total {
            return Err(TgNetError::BufferOverflow("write byte array"));
        }
        let field = &mut self.storage[self.position..self.position + total];
        if header == 1 {
            field[0] = b.len() as u8;
        } else {
            let prefix = ((b.len() as u32) << 8) | 254;
            field[..4].copy_from_slice(&prefix.to_le_bytes());
        }
        field[header..header + b.len()].copy_from_slice(b);
        field[header + b.len()..].fill(0);
        self.position += total;
        Ok(())
    }

    pub fn write_byte_buffer(&mut self, b: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        b.rewind();
        self.write_byte_array(b.as_bytes())
    }

    pub fn write_double(&mut self, d: f64) -> Result<(), TgNetError> {
        self.write_int64(d.to_bits() as i64)
    }

    pub fn read_int32(&mut self) -> Result<i32, TgNetError> {
        if self.calculate_size_only || self.position + 4 > self.limit {
            return Err(TgNetError::BufferUnderflow("read int32"));
        }
        let v = i32::from_le_bytes([
            self.storage[self.position],
            self.storage[self.position + 1],
            self.storage[self.position + 2],
            self.storage[self.position + 3],
        ]);
        self.position += 4;
        Ok(v)
    }

    pub fn read_uint32(&mut self) -> Result<u32, TgNetError> {
        Ok(self.read_int32()? as u32)
    }

    pub fn read_big_int32(&mut self) -> Result<i32, TgNetError> {
        if self.calculate_size_only || self.position + 4 > self.limit {
            return Err(TgNetError::BufferUnderflow("read big int32"));
        }
        let v = i32::from_be_bytes([
            self.storage[self.position],
            self.storage[self.position + 1],
            self.storage[self.position + 2],
            self.storage[self.position + 3],
        ]);
        self.position += 4;
        Ok(v)
    }

    pub fn read_int64(&mut self) -> Result<i64, TgNetError> {
        if self.calculate_size_only || self.position + 8 > self.limit {
            return Err(TgNetError::BufferUnderflow("read int64"));
        }
        let mut bytes = [0u8; 8];
        bytes.copy_from_slice(&self.storage[self.position..self.position + 8]);
        self.position += 8;
        Ok(i64::from_le_bytes(bytes))
    }

    pub fn read_uint64(&mut self) -> Result<u64, TgNetError> {
        Ok(self.read_int64()? as u64)
    }

    pub fn read_byte(&mut self) -> Result<u8, TgNetError> {
        if self.calculate_size_only || self.position + 1 > self.limit {
            return Err(TgNetError::BufferUnderflow("read byte"));
        }
        let b = self.storage[self.position];
        self.position += 1;
        Ok(b)
    }

    pub fn read_bool(&mut self) -> Result<bool, TgNetError> {
        let constructor = self.read_uint32()?;
        match constructor {
            BOOL_TRUE_CONSTRUCTOR => Ok(true),
            BOOL_FALSE_CONSTRUCTOR => Ok(false),
            other => Err(TgNetError::InvalidConstructor(other)),
        }
    }

    pub fn read_bytes_into(&mut self, dst: &mut [u8]) -> Result<(), TgNetError> {
        if self.calculate_size_only || dst.len() > self.limit.saturating_sub(self.position) {
            return Err(TgNetError::BufferUnderflow("read bytes"));
        }
        dst.copy_from_slice(&self.storage[self.position..self.position + dst.len()]);
        self.position += dst.len();
        Ok(())
    }

    pub fn read_bytes_vec(&mut self, length: usize) -> Result<Vec<u8>, TgNetError> {
        if self.calculate_size_only || length > self.limit.saturating_sub(self.position) {
            return Err(TgNetError::BufferUnderflow("read bytes vec"));
        }
        let out = self.storage[self.position..self.position + length].to_vec();
        self.position += length;
        Ok(out)
    }

    fn read_tl_byte_range(&mut self, context: &'static str) -> Result<(usize, usize, usize), TgNetError> {
        if self.calculate_size_only || self.remaining() == 0 {
            return Err(TgNetError::BufferUnderflow(context));
        }
        let field = self.as_remaining_slice();
        let (length, header) = if field[0] >= 254 {
            if field.len() < 4 {
                return Err(TgNetError::BufferUnderflow(context));
            }
            (u32::from_le_bytes([field[1], field[2], field[3], 0]) as usize, 4)
        } else {
            (usize::from(field[0]), 1)
        };
        let total = (header + length + 3) & !3;
        if field.len() < total {
            return Err(TgNetError::BufferUnderflow(context));
        }
        let start = self.position + header;
        self.position += total;
        Ok((start, length, total - header - length))
    }

    pub fn read_string(&mut self) -> Result<String, TgNetError> {
        let (start, length, _) = self.read_tl_byte_range("read string")?;
        Ok(String::from_utf8_lossy(&self.storage[start..start + length]).into_owned())
    }

    pub fn read_byte_array(&mut self) -> Result<Vec<u8>, TgNetError> {
        let (start, length, _) = self.read_tl_byte_range("read byte array")?;
        Ok(self.storage[start..start + length].to_vec())
    }

    pub fn read_byte_buffer_copy(&mut self) -> Result<PooledBuffer, TgNetError> {
        let (start, length, _) = self.read_tl_byte_range("read byte buffer")?;
        let mut pooled = BuffersStorage::global().get_free_buffer(length);
        pooled.as_full_bytes_mut()[..length]
            .copy_from_slice(&self.storage[start..start + length]);
        Ok(pooled)
    }

    pub fn read_double(&mut self) -> Result<f64, TgNetError> {
        let bits = self.read_uint64()?;
        Ok(f64::from_bits(bits))
    }

    pub fn get_or_init_java_byte_buffer(&mut self, env: &mut JNIEnv<'_>) -> Result<jobject, TgNetError> {
        if let Some(ref global_ref) = self.java_byte_buffer {
            return Ok(global_ref.as_raw());
        }
        let ptr = self.storage.as_mut_ptr();
        let jbb = unsafe { env.new_direct_byte_buffer(ptr, self.capacity) }
            .map_err(|e| TgNetError::Jni(format!("new_direct_byte_buffer failed: {e}")))?;
        let global = env
            .new_global_ref(&jbb)
            .map_err(|e| TgNetError::Jni(format!("new_global_ref failed: {e}")))?;
        let raw = global.as_raw();
        self.java_byte_buffer = Some(global);
        Ok(raw)
    }
}

const MAX_POOLED_CAPACITY: usize = 160_000;

/// Thread-safe bucketed pool mirroring `BuffersStorage.cpp`.
pub struct BuffersStorage {
    buckets: Mutex<BufferBuckets>,
}

struct BufferBuckets {
    b8: Vec<Box<NativeByteBuffer>>,
    b128: Vec<Box<NativeByteBuffer>>,
    b1024: Vec<Box<NativeByteBuffer>>,
    b4096: Vec<Box<NativeByteBuffer>>,
    b16384: Vec<Box<NativeByteBuffer>>,
    b32768: Vec<Box<NativeByteBuffer>>,
    b_big: Vec<Box<NativeByteBuffer>>,
}

impl BufferBuckets {
    fn new() -> Self {
        let mut b8 = Vec::with_capacity(80);
        for _ in 0..5 {
            b8.push(Box::new(NativeByteBuffer::new(8)));
        }
        let mut b128 = Vec::with_capacity(80);
        for _ in 0..5 {
            b128.push(Box::new(NativeByteBuffer::new(128)));
        }
        Self {
            b8,
            b128,
            b1024: Vec::new(),
            b4096: Vec::new(),
            b16384: Vec::new(),
            b32768: Vec::new(),
            b_big: Vec::new(),
        }
    }

    fn select_bucket(&mut self, byte_count: usize) -> Option<(&mut Vec<Box<NativeByteBuffer>>, usize, usize)> {
        if byte_count <= 8 {
            Some((&mut self.b8, 8, 80))
        } else if byte_count <= 128 {
            Some((&mut self.b128, 128, 80))
        } else if byte_count <= 1024 + 200 {
            Some((&mut self.b1024, 1024 + 200, 10))
        } else if byte_count <= 4096 + 200 {
            Some((&mut self.b4096, 4096 + 200, 10))
        } else if byte_count <= 16384 + 200 {
            Some((&mut self.b16384, 16384 + 200, 10))
        } else if byte_count <= 40000 {
            Some((&mut self.b32768, 40000, 10))
        } else if byte_count <= MAX_POOLED_CAPACITY {
            Some((&mut self.b_big, MAX_POOLED_CAPACITY, 10))
        } else {
            None
        }
    }
}

static GLOBAL_BUFFERS_STORAGE: OnceLock<BuffersStorage> = OnceLock::new();

impl BuffersStorage {
    pub fn new() -> Self {
        Self {
            buckets: Mutex::new(BufferBuckets::new()),
        }
    }

    pub fn global() -> &'static Self {
        GLOBAL_BUFFERS_STORAGE.get_or_init(Self::new)
    }

    pub fn get_free_buffer_boxed(&self, size: usize) -> Box<NativeByteBuffer> {
        let mut guard = self.buckets.lock().unwrap_or_else(|e| e.into_inner());
        let mut buf = if let Some((bucket, bucket_cap, _)) = guard.select_bucket(size) {
            if let Some(existing) = bucket.pop() {
                existing
            } else {
                drop(guard);
                Box::new(NativeByteBuffer::new(bucket_cap))
            }
        } else {
            drop(guard);
            Box::new(NativeByteBuffer::new(size))
        };
        buf.set_position(0);
        buf.set_limit(size);
        buf
    }

    pub fn get_free_buffer(&self, size: usize) -> PooledBuffer {
        PooledBuffer::from_boxed(self.get_free_buffer_boxed(size))
    }

    pub fn get_free_buffer_raw(&self, size: usize) -> *mut NativeByteBuffer {
        Box::into_raw(self.get_free_buffer_boxed(size))
    }

    pub fn reuse_free_buffer_boxed(&self, mut buf: Box<NativeByteBuffer>) {
        if buf.calculate_size_only {
            return;
        }
        let cap = buf.capacity();
        if cap > MAX_POOLED_CAPACITY {
            return;
        }
        buf.clear();
        let mut guard = self.buckets.lock().unwrap_or_else(|e| e.into_inner());
        if let Some((bucket, bucket_cap, max_count)) = guard.select_bucket(cap) {
            // from_boxed also accepts non-pool allocations. A short backing
            // store cannot serve another request in the same size class.
            if cap == bucket_cap && bucket.len() < max_count {
                bucket.push(buf);
            }
        }
    }

    /// Reclaims a raw pointer created via `get_free_buffer_raw` or `PooledBuffer::into_raw`.
    ///
    /// # Safety
    /// `ptr` must be a valid uniquely owned pointer previously returned by `into_raw` or
    /// `get_free_buffer_raw` and not yet reused.
    pub unsafe fn reuse_free_buffer_raw(&self, ptr: *mut NativeByteBuffer) {
        if ptr.is_null() {
            return;
        }
        let boxed = unsafe { Box::from_raw(ptr) };
        self.reuse_free_buffer_boxed(boxed);
    }
}

/// RAII handle wrapping a pooled `NativeByteBuffer` that automatically returns it to
/// `BuffersStorage::global()` on `Drop`, or releases ownership via `into_raw()` for JNI.
pub struct PooledBuffer {
    inner: Option<Box<NativeByteBuffer>>,
}

impl PooledBuffer {
    pub fn from_boxed(boxed: Box<NativeByteBuffer>) -> Self {
        Self { inner: Some(boxed) }
    }

    pub fn allocate(size: usize) -> Self {
        BuffersStorage::global().get_free_buffer(size)
    }

    /// Consuming JNI handoffs retain only the serialized bytes. Large upload
    /// chunks already own exact-size, unpooled allocations. Transfer those
    /// allocations directly into the actor and release the JNI view now.
    pub(crate) fn into_bytes(mut self) -> Vec<u8> {
        if self.capacity() > MAX_POOLED_CAPACITY && self.limit() == self.capacity() {
            let owned = self.inner.take().expect("PooledBuffer already moved");
            let NativeByteBuffer { storage, java_byte_buffer, .. } = *owned;
            drop(java_byte_buffer);
            storage.into_vec()
        } else {
            self.as_bytes().to_vec()
        }
    }

    pub fn into_raw(mut self) -> *mut NativeByteBuffer {
        let boxed = self.inner.take().expect("PooledBuffer already moved");
        Box::into_raw(boxed)
    }

    /// Reconstructs a `PooledBuffer` from a raw pointer.
    ///
    /// # Safety
    /// Caller guarantees exclusive ownership of `ptr`.
    pub unsafe fn from_raw(ptr: NonNull<NativeByteBuffer>) -> Self {
        Self {
            inner: Some(unsafe { Box::from_raw(ptr.as_ptr()) }),
        }
    }
}

impl Deref for PooledBuffer {
    type Target = NativeByteBuffer;

    fn deref(&self) -> &Self::Target {
        self.inner.as_deref().expect("PooledBuffer moved")
    }
}

impl DerefMut for PooledBuffer {
    fn deref_mut(&mut self) -> &mut Self::Target {
        self.inner.as_deref_mut().expect("PooledBuffer moved")
    }
}

impl Drop for PooledBuffer {
    fn drop(&mut self) {
        if let Some(boxed) = self.inner.take() {
            BuffersStorage::global().reuse_free_buffer_boxed(boxed);
        }
    }
}

impl std::fmt::Debug for PooledBuffer {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("PooledBuffer")
            .field("position", &self.position())
            .field("limit", &self.limit())
            .field("capacity", &self.capacity())
            .finish()
    }
}

/// Queue of pooled buffers matching `ByteStream.cpp`.
#[derive(Default)]
pub struct ByteStream {
    buffers: VecDeque<PooledBuffer>,
}

impl ByteStream {
    pub fn new() -> Self {
        Self {
            buffers: VecDeque::new(),
        }
    }

    pub fn append(&mut self, buffer: PooledBuffer) {
        self.buffers.push_back(buffer);
    }

    pub fn has_data(&self) -> bool {
        self.buffers.iter().any(|b| b.has_remaining())
    }

    pub fn total_remaining(&self) -> usize {
        self.buffers.iter().map(|b| b.remaining()).sum()
    }

    pub fn get(&mut self, dst: &mut NativeByteBuffer) {
        for buf in &self.buffers {
            let rem = buf.remaining();
            let dst_rem = dst.remaining();
            if dst_rem == 0 {
                break;
            }
            let copy_len = rem.min(dst_rem);
            if copy_len > 0 {
                let _ = dst.write_bytes(&buf.as_remaining_slice()[..copy_len]);
            }
            if !dst.has_remaining() {
                break;
            }
        }
    }

    pub fn discard(&mut self, mut count: usize) {
        while count > 0 {
            let Some(front) = self.buffers.front_mut() else {
                break;
            };
            let rem = front.remaining();
            if count < rem {
                let new_pos = front.position() + count;
                front.set_position(new_pos);
                break;
            }
            self.buffers.pop_front();
            count -= rem;
        }
    }

    pub fn clean(&mut self) {
        self.buffers.clear();
    }
}

/// Common TL serialization trait matching `TLObject.cpp`.
pub trait TlObject {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError>;

    fn get_object_size(&self) -> Result<usize, TgNetError> {
        let mut calc = NativeByteBuffer::new_size_calculator();
        self.serialize_to_stream(&mut calc)?;
        Ok(calc.capacity())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn large_consumed_jni_payload_moves_exact_storage_and_respects_a_shorter_limit() {
        let mut payload = PooledBuffer::allocate(MAX_POOLED_CAPACITY + 1);
        let storage = payload.as_bytes().as_ptr();
        payload.as_bytes_mut()[MAX_POOLED_CAPACITY] = 42;
        let data = payload.into_bytes();
        assert_eq!(data.as_ptr(), storage);
        assert_eq!(data.last(), Some(&42));

        let mut partial = PooledBuffer::allocate(MAX_POOLED_CAPACITY + 1);
        partial.write_bytes(&[7, 8]).unwrap();
        partial.flip();
        assert_eq!(partial.into_bytes(), [7, 8]);
    }

    #[test]
    fn pool_never_recycles_short_backing_store_into_larger_size_class() {
        let pool = BuffersStorage::new();
        pool.reuse_free_buffer_boxed(Box::new(NativeByteBuffer::new(9)));
        let mut buffer = pool.get_free_buffer_boxed(128);
        assert_eq!(buffer.limit(), 128);
        buffer.write_bytes(&[1; 128]).unwrap();
        buffer.compact();
        assert_eq!(buffer.position(), 0);
        assert_eq!(buffer.remaining(), 128);
    }

    #[test]
    fn tl_byte_arrays_preserve_padding_and_cursor_across_short_and_long_headers() {
        for size in [0, 1, 2, 3, 4, 252, 253, 254, 255, 256, 65_537] {
            let payload = vec![0x5a; size];
            let mut calc = NativeByteBuffer::new_size_calculator();
            calc.write_byte_array(&payload).unwrap();
            let header = if size <= 253 { 1 } else { 4 };
            let expected = (size + header + 3) / 4 * 4;
            assert_eq!(calc.capacity(), expected);
            let mut buf = NativeByteBuffer::from_slice(&vec![0xff; expected]);
            buf.set_limit(expected - 1);
            assert!(buf.write_byte_array(&payload).is_err());
            assert_eq!(buf.position(), 0);
            assert!(buf.as_bytes().iter().all(|&b| b == 0xff));
            buf.clear();
            buf.write_byte_array(&payload).unwrap();
            assert_eq!(buf.position(), expected);
            if header == 1 {
                assert_eq!(buf.as_bytes()[0], size as u8);
            } else {
                assert_eq!(&buf.as_bytes()[..4], &[254, size as u8, (size >> 8) as u8, (size >> 16) as u8]);
            }
            assert!(buf.as_bytes()[header + size..].iter().all(|&b| b == 0));
            buf.flip();
            buf.set_limit(expected - 1);
            assert!(buf.read_byte_array().is_err());
            assert_eq!(buf.position(), 0);
            buf.set_limit(expected);
            assert_eq!(buf.read_byte_array().unwrap(), payload);
            assert_eq!(buf.remaining(), 0);
        }
    }
}
