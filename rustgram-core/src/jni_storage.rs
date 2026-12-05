//! Direct zero-copy JNI bridge for `MessagesStorage` and `MessagesController` hot paths.
//!
//! Reads and writes directly via `tgnet::buffers::NativeByteBuffer` addresses and direct
//! `ByteBuffer` memory instead of bouncing heap `byte[]` copies through UniFFI/JNA.

#![allow(non_snake_case)]

use jni::objects::{JByteBuffer, JClass, JIntArray, JString};
use jni::sys::{jboolean, jint, jlong, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

use crate::controller::{controller_state, sort_dialogs_in_buffer};
use crate::storage::CachedEntity;
use crate::tgnet::buffers::{BuffersStorage, NativeByteBuffer};

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustEventDispatcher_nativeCacheUserBuffer(
    _env: JNIEnv<'_>,
    _cls: JClass<'_>,
    account: jint,
    user_id: jlong,
    nb_address: jlong,
    status_expires: jint,
) {
    let ptr = nb_address as usize as *const NativeByteBuffer;
    if ptr.is_null() {
        return;
    }
    let Ok(storage) = crate::get_storage(account) else {
        return;
    };
    let raw = unsafe { (*ptr).as_bytes().to_vec() };
    let _ = storage.put_user_with_status(CachedEntity { id: user_id, raw_tl: raw }, status_expires);
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustEventDispatcher_nativeUpdateUserStatus(
    _env: JNIEnv<'_>,
    _cls: JClass<'_>,
    account: jint,
    user_id: jlong,
    status_expires: jint,
) {
    if let Ok(storage) = crate::get_storage(account) {
        storage.update_user_status(user_id, status_expires);
    }
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustEventDispatcher_nativeGetCachedUserBuffer(
    env: JNIEnv<'_>,
    _cls: JClass<'_>,
    account: jint,
    user_id: jlong,
    out_status: JIntArray<'_>,
) -> jlong {
    let Ok(storage) = crate::get_storage(account) else {
        return 0;
    };
    let Some((raw, status)) = storage.get_user_with_status(user_id) else {
        return 0;
    };
    if !out_status.is_null() {
        let _ = env.set_int_array_region(&out_status, 0, &[status]);
    }
    let len = raw.len();
    let mut pooled = BuffersStorage::global().get_free_buffer(len);
    pooled.as_bytes_mut()[..len].copy_from_slice(&raw);
    pooled.set_position(0);
    pooled.set_limit(len);
    pooled.into_raw() as usize as jlong
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustEventDispatcher_nativeCacheChatBuffer(
    _env: JNIEnv<'_>,
    _cls: JClass<'_>,
    account: jint,
    chat_id: jlong,
    nb_address: jlong,
) {
    let ptr = nb_address as usize as *const NativeByteBuffer;
    if ptr.is_null() {
        return;
    }
    let Ok(storage) = crate::get_storage(account) else {
        return;
    };
    let raw = unsafe { (*ptr).as_bytes().to_vec() };
    let _ = storage.put_chat(CachedEntity { id: chat_id, raw_tl: raw });
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustEventDispatcher_nativeGetCachedChatBuffer(
    _env: JNIEnv<'_>,
    _cls: JClass<'_>,
    account: jint,
    chat_id: jlong,
) -> jlong {
    let Ok(storage) = crate::get_storage(account) else {
        return 0;
    };
    let Some(raw) = storage.get_chat_l1(chat_id) else {
        return 0;
    };
    let len = raw.len();
    let mut pooled = BuffersStorage::global().get_free_buffer(len);
    pooled.as_bytes_mut()[..len].copy_from_slice(&raw);
    pooled.set_position(0);
    pooled.set_limit(len);
    pooled.into_raw() as usize as jlong
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustEventDispatcher_nativeValidateUpdateState(
    _env: JNIEnv<'_>,
    _cls: JClass<'_>,
    account: jint,
    channel_id: jlong,
    update_type: jint,
    seq_val: jint,
    pts_val: jint,
    pts_count: jint,
    update_count: jint,
) -> jint {
    let resolver = crate::get_resolver(account);
    resolver.validate_update_state(channel_id, update_type, seq_val, pts_val, pts_count, update_count)
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustEventDispatcher_nativeSortDialogsBuffer(
    env: JNIEnv<'_>,
    _cls: JClass<'_>,
    buffer: JByteBuffer<'_>,
    count: jint,
    mode: jint,
) -> jboolean {
    if buffer.is_null() || count <= 0 {
        return JNI_TRUE;
    }
    let Ok(ptr) = env.get_direct_buffer_address(&buffer) else {
        return JNI_FALSE;
    };
    let Ok(cap) = env.get_direct_buffer_capacity(&buffer) else {
        return JNI_FALSE;
    };
    let slice = unsafe { std::slice::from_raw_parts_mut(ptr, cap) };
    if sort_dialogs_in_buffer(slice, count as usize, mode) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustEventDispatcher_nativeIndexPeerUsernames(
    mut env: JNIEnv<'_>,
    _cls: JClass<'_>,
    account: jint,
    peer_id: jlong,
    usernames_csv: JString<'_>,
) {
    if usernames_csv.is_null() {
        return;
    }
    let Ok(js) = env.get_string(&usernames_csv) else {
        return;
    };
    let csv = js.to_string_lossy();
    controller_state(account).index_peer_usernames(peer_id, csv.as_ref());
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustEventDispatcher_nativeResolveUsernamePeerId(
    mut env: JNIEnv<'_>,
    _cls: JClass<'_>,
    account: jint,
    username: JString<'_>,
) -> jlong {
    if username.is_null() {
        return 0;
    }
    let Ok(js) = env.get_string(&username) else {
        return 0;
    };
    let name = js.to_string_lossy();
    controller_state(account)
        .resolve_username(name.as_ref())
        .unwrap_or(0)
}
