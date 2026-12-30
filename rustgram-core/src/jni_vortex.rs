//! Panic-guarded JNI bridge for RustGram Vortex Storage (`me.s0nd3r.rustgram.vortex.VortexStorageBridge`).

#![allow(non_snake_case)]

use std::path::Path;

use jni::objects::{JClass, JObjectArray, JString};
use jni::sys::{jboolean, jint, jlong, jlongArray, jobjectArray, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

use crate::net_core::ffi_guard;
use crate::vortex::{self, OptimizeOutcome, CATEGORY_COUNT, MODE_STANDARD};

pub const OPT_RES_ERROR: jint = -1;
pub const OPT_RES_SKIPPED: jint = 0;
pub const OPT_RES_OPTIMIZED: jint = 1;
pub const OPT_RES_DEDUPED: jint = 2;

fn get_utf8(env: &mut JNIEnv<'_>, s: &JString<'_>) -> Option<String> {
    if s.is_null() {
        return None;
    }
    let val = env.get_string(s).ok()?;
    let out = val.to_string_lossy().into_owned();
    if out.is_empty() || out.contains('\0') {
        return None;
    }
    Some(out)
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_vortex_VortexStorageBridge_nativeInit(
    mut env: JNIEnv<'_>,
    _cls: JClass<'_>,
    vault_dir: JString<'_>,
) -> jboolean {
    ffi_guard("vortex_nativeInit", JNI_FALSE, || {
        let Some(dir) = get_utf8(&mut env, &vault_dir) else {
            return JNI_FALSE;
        };
        match vortex::init_global(Path::new(&dir)) {
            Ok(()) => JNI_TRUE,
            Err(e) => {
                log::warn!("[vortex] init failed: {e}");
                JNI_FALSE
            }
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_vortex_VortexStorageBridge_nativeGetMode(
    _env: JNIEnv<'_>,
    _cls: JClass<'_>,
) -> jint {
    ffi_guard("vortex_nativeGetMode", MODE_STANDARD, || {
        vortex::with_global(|e| e.get_mode()).unwrap_or(MODE_STANDARD)
    })
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_vortex_VortexStorageBridge_nativeSetMode(
    _env: JNIEnv<'_>,
    _cls: JClass<'_>,
    mode: jint,
) -> jboolean {
    ffi_guard("vortex_nativeSetMode", JNI_FALSE, || {
        let res = vortex::with_global(|e| e.set_mode(mode));
        match res {
            Some(Ok(())) => JNI_TRUE,
            _ => JNI_FALSE,
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_vortex_VortexStorageBridge_nativeIsOptimized(
    mut env: JNIEnv<'_>,
    _cls: JClass<'_>,
    path: JString<'_>,
) -> jboolean {
    ffi_guard("vortex_nativeIsOptimized", JNI_FALSE, || {
        let Some(p) = get_utf8(&mut env, &path) else {
            return JNI_FALSE;
        };
        if vortex::with_global(|e| e.is_optimized_path(Path::new(&p))).unwrap_or(false) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_vortex_VortexStorageBridge_nativeOptimizeFile(
    mut env: JNIEnv<'_>,
    _cls: JClass<'_>,
    path: JString<'_>,
    category: jint,
) -> jint {
    ffi_guard("vortex_nativeOptimizeFile", OPT_RES_ERROR, || {
        let Some(p) = get_utf8(&mut env, &path) else {
            return OPT_RES_ERROR;
        };
        let Some(result) = vortex::with_global(|e| e.optimize_file(Path::new(&p), category)) else {
            return OPT_RES_ERROR;
        };
        match result {
            Ok(OptimizeOutcome::Skipped { .. }) => OPT_RES_SKIPPED,
            Ok(OptimizeOutcome::Optimized { deduped: false, .. }) => OPT_RES_OPTIMIZED,
            Ok(OptimizeOutcome::Optimized { deduped: true, .. }) => OPT_RES_DEDUPED,
            Err(e) => {
                log::debug!("[vortex] optimize failed: {e}");
                OPT_RES_ERROR
            }
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_vortex_VortexStorageBridge_nativeMaterializeTo(
    mut env: JNIEnv<'_>,
    _cls: JClass<'_>,
    logical_path: JString<'_>,
    dest_path: JString<'_>,
) -> jlong {
    ffi_guard("vortex_nativeMaterializeTo", -1, || {
        let Some(lp) = get_utf8(&mut env, &logical_path) else {
            return -1;
        };
        let Some(dp) = get_utf8(&mut env, &dest_path) else {
            return -1;
        };
        match vortex::with_global(|e| e.materialize_to(Path::new(&lp), Path::new(&dp))) {
            Some(Ok(sz)) => sz.min(i64::MAX as u64) as jlong,
            Some(Err(e)) => {
                log::warn!("[vortex] materialize failed: {e}");
                -1
            }
            None => -1,
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_vortex_VortexStorageBridge_nativeRestoreFile(
    mut env: JNIEnv<'_>,
    _cls: JClass<'_>,
    logical_path: JString<'_>,
) -> jlong {
    ffi_guard("vortex_nativeRestoreFile", -1, || {
        let Some(lp) = get_utf8(&mut env, &logical_path) else {
            return -1;
        };
        match vortex::with_global(|e| e.restore_file(Path::new(&lp))) {
            Some(Ok(sz)) => sz.min(i64::MAX as u64) as jlong,
            Some(Err(e)) => {
                log::warn!("[vortex] restore failed: {e}");
                -1
            }
            None => -1,
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_vortex_VortexStorageBridge_nativePurgePrefix(
    mut env: JNIEnv<'_>,
    _cls: JClass<'_>,
    dir_prefix: JString<'_>,
) -> jlong {
    ffi_guard("vortex_nativePurgePrefix", -1, || {
        let Some(prefix) = get_utf8(&mut env, &dir_prefix) else {
            return -1;
        };
        match vortex::with_global(|e| e.purge_prefix(Path::new(&prefix))) {
            Some(Ok(count)) => count.min(i64::MAX as u64) as jlong,
            _ => -1,
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_vortex_VortexStorageBridge_nativeListOptimizedPaths(
    mut env: JNIEnv<'_>,
    _cls: JClass<'_>,
    limit: jint,
) -> jobjectArray {
    ffi_guard("vortex_nativeListOptimizedPaths", std::ptr::null_mut(), || {
        let cap = limit.clamp(1, 2000) as usize;
        let paths = vortex::with_global(|e| e.list_optimized_paths(cap)).unwrap_or_default();
        let Ok(str_cls) = env.find_class("java/lang/String") else {
            return std::ptr::null_mut();
        };
        let Ok(arr): Result<JObjectArray<'_>, _> =
            env.new_object_array(paths.len() as i32, str_cls, JString::default())
        else {
            return std::ptr::null_mut();
        };
        for (i, p) in paths.iter().enumerate() {
            if let Ok(js) = env.new_string(p) {
                let _ = env.set_object_array_element(&arr, i as i32, js);
            }
        }
        arr.into_raw()
    })
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_vortex_VortexStorageBridge_nativeGetStats(
    env: JNIEnv<'_>,
    _cls: JClass<'_>,
) -> jlongArray {
    ffi_guard("vortex_nativeGetStats", std::ptr::null_mut(), || {
        let mut buf = [0i64; 9 + CATEGORY_COUNT * 2];
        if let Some(st) = vortex::with_global(|e| e.stats()) {
            buf[0] = st.mode as i64;
            buf[1] = st.actual_vault_bytes.min(i64::MAX as u64) as i64;
            buf[2] = st.logical_optimized_bytes.min(i64::MAX as u64) as i64;
            buf[3] = st.saved_bytes.min(i64::MAX as u64) as i64;
            buf[4] = st.optimized_count.min(i64::MAX as u64) as i64;
            buf[5] = st.distinct_blob_count.min(i64::MAX as u64) as i64;
            buf[6] = st.dedup_count.min(i64::MAX as u64) as i64;
            buf[7] = st.skipped_count.min(i64::MAX as u64) as i64;
            buf[8] = st.error_count.min(i64::MAX as u64) as i64;
            for i in 0..CATEGORY_COUNT {
                buf[9 + i] = st.per_category_stored_bytes[i].min(i64::MAX as u64) as i64;
                buf[9 + CATEGORY_COUNT + i] =
                    st.per_category_saved_bytes[i].min(i64::MAX as u64) as i64;
            }
        }
        let Ok(out) = env.new_long_array(buf.len() as i32) else {
            return std::ptr::null_mut();
        };
        if env.set_long_array_region(&out, 0, &buf).is_err() {
            return std::ptr::null_mut();
        }
        out.into_raw()
    })
}
