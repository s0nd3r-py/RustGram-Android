//! Host fixture: production image modules and JNI exports, with NDK calls mocked.
#![allow(dead_code)]

mod bitmap_blur;
mod image_fx;
mod jni_buffers;
mod jni_image;

// Only the project's existing error variants used by these modules are needed.
// UniFFI generation and the production JNI_OnLoad remain separate CI checks.
mod error {
    #[derive(Debug)]
    pub enum RustGramError {
        InvalidArgument { reason: String },
        Runtime { reason: String },
    }
    pub type RustResult<T> = Result<T, RustGramError>;
}

mod runtime {
    use crate::error::{RustGramError, RustResult};
    use std::sync::OnceLock;

    pub fn rayon_pool() -> RustResult<&'static rayon::ThreadPool> {
        static POOL: OnceLock<rayon::ThreadPool> = OnceLock::new();
        if let Some(pool) = POOL.get() {
            return Ok(pool);
        }
        let pool = rayon::ThreadPoolBuilder::new().num_threads(2).build()
            .map_err(|error| RustGramError::Runtime { reason: error.to_string() })?;
        let _ = POOL.set(pool);
        POOL.get().ok_or_else(|| RustGramError::Runtime { reason: "Missing fixture pool".into() })
    }
}

use jni::{
    objects::{JByteArray, JByteBuffer, JClass, JObject, JValue},
    sys::{jbyteArray, jint, jobject, JNIEnv as RawEnv},
    JNIEnv,
};
use std::ffi::c_void;
use std::ptr;

fn increment(env: &mut JNIEnv, bitmap: &JObject, field: &str) -> jni::errors::Result<()> {
    let count = env.get_field(bitmap, field, "I")?.i()?;
    env.set_field(bitmap, field, "I", JValue::Int(count.saturating_add(1)))
}

#[no_mangle]
pub unsafe extern "C" fn AndroidBitmap_getInfo(
    raw_env: *mut RawEnv,
    object: jobject,
    output: *mut jni_image::AndroidBitmapInfo,
) -> i32 {
    let Ok(mut env) = JNIEnv::from_raw(raw_env) else { return -1; };
    let bitmap = JObject::from_raw(object);
    let info = (|| -> jni::errors::Result<jni_image::AndroidBitmapInfo> {
        increment(&mut env, &bitmap, "infoCalls")?;
        Ok(jni_image::AndroidBitmapInfo {
            width: env.get_field(&bitmap, "width", "I")?.i()? as u32,
            height: env.get_field(&bitmap, "height", "I")?.i()? as u32,
            stride: env.get_field(&bitmap, "stride", "I")?.i()? as u32,
            format: env.get_field(&bitmap, "format", "I")?.i()?,
            flags: 0,
        })
    })();
    match info {
        Ok(info) if !output.is_null() => { output.write(info); 0 }
        _ => -1,
    }
}

#[no_mangle]
pub unsafe extern "C" fn AndroidBitmap_lockPixels(
    raw_env: *mut RawEnv,
    object: jobject,
    output: *mut *mut c_void,
) -> i32 {
    let Ok(mut env) = JNIEnv::from_raw(raw_env) else { return -1; };
    let bitmap = JObject::from_raw(object);
    let pixels = (|| -> jni::errors::Result<*mut u8> {
        increment(&mut env, &bitmap, "lockCalls")?;
        if env.get_field(&bitmap, "failLock", "Z")?.z()? {
            return Ok(ptr::null_mut());
        }
        let buffer = JByteBuffer::from(env.get_field(&bitmap, "pixels", "Ljava/nio/ByteBuffer;")?.l()?);
        env.get_direct_buffer_address(&buffer)
    })();
    match pixels {
        Ok(pixels) if !output.is_null() && !pixels.is_null() => {
            output.write(pixels.cast::<c_void>());
            0
        }
        _ => -1,
    }
}

#[no_mangle]
pub unsafe extern "C" fn AndroidBitmap_unlockPixels(raw_env: *mut RawEnv, object: jobject) -> i32 {
    let Ok(mut env) = JNIEnv::from_raw(raw_env) else { return -1; };
    let bitmap = JObject::from_raw(object);
    if increment(&mut env, &bitmap, "unlockCalls").is_ok() { 0 } else { -1 }
}

#[no_mangle]
pub extern "system" fn Java_JniBoundaryTest_downscale(
    mut env: JNIEnv,
    _class: JClass,
    rgba: JByteArray,
    sw: jint,
    sh: jint,
    dw: jint,
    dh: jint,
) -> jbyteArray {
    let Ok(input) = env.convert_byte_array(&rgba) else { return ptr::null_mut(); };
    match image_fx::downscale_rgba_bilinear(&input, sw as u32, sh as u32, dw as u32, dh as u32) {
        Ok(output) => env.byte_array_from_slice(&output)
            .map(|array| array.into_raw()).unwrap_or(ptr::null_mut()),
        Err(error::RustGramError::InvalidArgument { reason }) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", reason);
            ptr::null_mut()
        }
        Err(error::RustGramError::Runtime { reason }) => {
            let _ = env.throw_new("java/lang/IllegalStateException", reason);
            ptr::null_mut()
        }
    }
}
