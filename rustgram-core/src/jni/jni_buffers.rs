//! Validate caller-owned direct memory before constructing Rust slices.

use jni::objects::JByteBuffer;
use jni::JNIEnv;

/// Read-only Java views are valid inputs; mutating users need a writable view.
pub(crate) fn readable_direct_buffer(
    env: &JNIEnv,
    buffer: &JByteBuffer,
    alignment: usize,
) -> Option<(*mut u8, usize)> {
    if buffer.is_null() || alignment == 0 {
        return None;
    }
    let ptr = env.get_direct_buffer_address(buffer).ok()?;
    let cap = env.get_direct_buffer_capacity(buffer).ok()?;
    if ptr.is_null() || cap > isize::MAX as usize || (ptr as usize) % alignment != 0 {
        return None;
    }
    (ptr as usize).checked_add(cap)?;
    Some((ptr, cap))
}

pub(crate) fn writable_direct_buffer(
    env: &mut JNIEnv,
    buffer: &JByteBuffer,
    alignment: usize,
) -> Option<(*mut u8, usize)> {
    if buffer.is_null()
        || env.call_method(buffer, "isReadOnly", "()Z", &[]).ok()?.z().ok()?
    {
        return None;
    }
    readable_direct_buffer(env, buffer, alignment)
}

/// Distinct Java ByteBuffer objects can be slices of the same native allocation.
/// Check addresses, not object identity, before borrowing both regions mutably.
pub(crate) fn disjoint_regions(a: (*mut u8, usize), b: (*mut u8, usize)) -> bool {
    let Some(a_end) = (a.0 as usize).checked_add(a.1) else { return false; };
    let Some(b_end) = (b.0 as usize).checked_add(b.1) else { return false; };
    a.0 as usize >= b_end || b.0 as usize >= a_end
}
