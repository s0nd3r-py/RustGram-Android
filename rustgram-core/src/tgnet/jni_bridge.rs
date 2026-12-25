//! Pure Rust JNI bridge replacing `TMessagesProj/jni/TgNetWrapper.cpp` and `tests.cpp`.
//!
//! Registers all native methods for `org/telegram/tgnet/NativeByteBuffer` and
//! `org/telegram/tgnet/ConnectionsManager` via `JNI_OnLoad`, and implements
//! `ConnectionsManagerDelegate` routing all engine events safely back to the JVM.

#![allow(non_snake_case)]

use std::cell::Cell;
use std::collections::HashMap;
use std::ffi::c_void;
use std::ptr::{self, NonNull};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};

use jni::objects::{GlobalRef, JByteArray, JClass, JMethodID, JObject, JStaticMethodID, JString, JValue};
use jni::signature::{Primitive, ReturnType};
use jni::sys::{jboolean, jbyte, jbyteArray, jint, jlong, jlongArray, jobject, JNI_FALSE, JNI_TRUE};
use jni::{JNIEnv, JavaVM, NativeMethod};
use num_bigint::BigUint;

use crate::net_core::{ffi_guard, ThrottledLogger};
use super::api_scheme::{AuthAuthorization, TlConfig};
use super::buffers::{BuffersStorage, NativeByteBuffer, PooledBuffer, TlObject};
use super::defines::{ConnectionState, MAX_ACCOUNT_COUNT};
use super::handshake::is_good_prime;
use super::manager::{get_instance, ConnectionsManagerDelegate, InitParams};
use super::tls_hello::TlsHello;

struct CachedJniIds {
    _class_request_time_delegate: GlobalRef,
    method_request_time_delegate_run: JMethodID,
    class_connections_manager: GlobalRef,
    on_request_clear: JStaticMethodID,
    on_request_complete: JStaticMethodID,
    on_request_write_to_socket: JStaticMethodID,
    on_request_quick_ack: JStaticMethodID,
    on_unparsed_message_received: JStaticMethodID,
    on_update: JStaticMethodID,
    on_session_created: JStaticMethodID,
    on_logout: JStaticMethodID,
    on_connection_state_changed: JStaticMethodID,
    on_internal_push_received: JStaticMethodID,
    on_update_config: JStaticMethodID,
    on_bytes_sent: JStaticMethodID,
    on_bytes_received: JStaticMethodID,
    on_request_new_server_ip_and_port: JStaticMethodID,
    on_proxy_error: JStaticMethodID,
    get_host_by_name: JStaticMethodID,
    get_init_flags: JStaticMethodID,
    on_premium_flood_wait: JStaticMethodID,
    on_integrity_check_classic: JStaticMethodID,
    on_captcha_check: JStaticMethodID,
}

static JVM: OnceLock<JavaVM> = OnceLock::new();
static CACHED_IDS: OnceLock<CachedJniIds> = OnceLock::new();
static NEXT_PROXY_CB_ID: AtomicU64 = AtomicU64::new(1);
static PROXY_DELEGATES: OnceLock<Mutex<HashMap<u64, GlobalRef>>> = OnceLock::new();
static CALLBACK_LOG: OnceLock<ThrottledLogger> = OnceLock::new();

fn proxy_delegates() -> &'static Mutex<HashMap<u64, GlobalRef>> {
    PROXY_DELEGATES.get_or_init(|| Mutex::new(HashMap::new()))
}

// Java coalesces lookups across accounts and returns only one opaque long per
// waiter. Per-actor counters start at one, so the counter alone is ambiguous.
fn encode_resolve_token(account: i32, token: i64) -> Option<i64> {
    if !valid_account(account) || token <= 0 {
        return None;
    }
    token.checked_mul(MAX_ACCOUNT_COUNT as i64)?.checked_add(i64::from(account))
}

fn decode_resolve_token(value: i64) -> Option<(i32, i64)> {
    let token = value / MAX_ACCOUNT_COUNT as i64;
    (token > 0).then_some(((value % MAX_ACCOUNT_COUNT as i64) as i32, token))
}

fn valid_account(account: jint) -> bool {
    (0..MAX_ACCOUNT_COUNT as jint).contains(&account)
}

fn account_ffi_guard<T: Default>(context: &'static str, account: jint, f: impl FnOnce() -> T) -> T {
    // get_instance clamps invalid ids to an existing account. Never redirect an
    // Android request, logout or network change to a different account.
    if !valid_account(account) {
        return T::default();
    }
    ffi_guard(context, T::default(), f)
}

struct DaemonDetachOnExit(Cell<*mut jni::sys::JavaVM>);

impl Drop for DaemonDetachOnExit {
    fn drop(&mut self) {
        let vm_ptr = self.0.get();
        if vm_ptr.is_null() {
            return;
        }
        unsafe {
            let Some(vtable) = (*vm_ptr).as_ref() else {
                return;
            };
            let mut env_ptr: *mut c_void = ptr::null_mut();
            let attached = vtable
                .GetEnv
                .map(|f| f(vm_ptr, &mut env_ptr, jni::sys::JNI_VERSION_1_4) == jni::sys::JNI_OK)
                .unwrap_or(false);
            if attached {
                if let Some(detach) = vtable.DetachCurrentThread {
                    let _ = detach(vm_ptr);
                }
            }
        }
    }
}

thread_local! {
    static DAEMON_DETACH_ON_EXIT: DaemonDetachOnExit = const {
        DaemonDetachOnExit(Cell::new(ptr::null_mut()))
    };
}

/// Attaches the current worker thread as a JNI daemon without `jni`'s
/// `InternalAttachGuard` TLS-replacement race (which calls `DetachCurrentThread`
/// when replacing a stale guard after attaching).
fn attach_daemon_env<'a>(vm: &'a JavaVM) -> Option<JNIEnv<'a>> {
    if let Ok(env) = vm.get_env() {
        return Some(env);
    }
    let vm_ptr = vm.get_java_vm_pointer();
    if vm_ptr.is_null() {
        return None;
    }
    unsafe {
        let vtable = (*vm_ptr).as_ref()?;
        let attach = vtable.AttachCurrentThreadAsDaemon?;
        let mut raw_env: *mut c_void = ptr::null_mut();
        let mut args = jni::sys::JavaVMAttachArgs {
            version: jni::sys::JNI_VERSION_1_4,
            name: b"rustgram-tgnet\0".as_ptr() as *mut _,
            group: ptr::null_mut(),
        };
        let res = attach(vm_ptr, &mut raw_env, &mut args as *mut _ as *mut c_void);
        if res != jni::sys::JNI_OK || raw_env.is_null() {
            return None;
        }
        DAEMON_DETACH_ON_EXIT.with(|slot| slot.0.set(vm_ptr));
        JNIEnv::from_raw(raw_env as *mut jni::sys::JNIEnv).ok()
    }
}

fn with_jni_env<R>(f: impl FnOnce(&mut JNIEnv<'_>, &CachedJniIds) -> R) -> Option<R> {
    let vm = JVM.get()?;
    let ids = CACHED_IDS.get()?;
    let mut env = attach_daemon_env(vm)?;
    // These daemon threads are reused by Tokio. An unchecked Java exception
    // would poison every later JNI call on the same worker, across accounts.
    let result = ffi_guard("tgnet callback", None, || Some(f(&mut env, ids)));
    if env.exception_check().unwrap_or(true) {
        let _ = env.exception_clear();
        CALLBACK_LOG
            .get_or_init(|| ThrottledLogger::new(std::time::Duration::from_secs(30)))
            .warn("jni_callback", "Java callback failed on a tgnet worker");
        return None;
    }
    result
}

fn read_jstring(env: &mut JNIEnv<'_>, s: &JString<'_>) -> String {
    if s.is_null() {
        return String::new();
    }
    env.get_string(s)
        .map(|js| js.to_string_lossy().into_owned())
        .unwrap_or_default()
}

// =========================================================================
// NativeByteBuffer JNI natives
// =========================================================================

extern "system" fn nb_get_free_buffer(_env: JNIEnv<'_>, _c: JClass<'_>, length: jint) -> jlong {
    ffi_guard("nb_get_free_buffer", 0, || {
        if length < 0 {
            return 0;
        }
        BuffersStorage::global().get_free_buffer_raw(length as usize) as usize as jlong
    })
}

extern "system" fn nb_limit(_env: JNIEnv<'_>, _c: JClass<'_>, address: jlong) -> jint {
    ffi_guard("nb_limit", 0, || {
        let ptr = address as usize as *const NativeByteBuffer;
        if ptr.is_null() {
            return 0;
        }
        unsafe { (*ptr).limit() as jint }
    })
}

extern "system" fn nb_position(_env: JNIEnv<'_>, _c: JClass<'_>, address: jlong) -> jint {
    ffi_guard("nb_position", 0, || {
        let ptr = address as usize as *const NativeByteBuffer;
        if ptr.is_null() {
            return 0;
        }
        unsafe { (*ptr).position() as jint }
    })
}

extern "system" fn nb_reuse(_env: JNIEnv<'_>, _c: JClass<'_>, address: jlong) {
    ffi_guard("nb_reuse", (), || {
        let ptr = address as usize as *mut NativeByteBuffer;
        if !ptr.is_null() {
            unsafe { BuffersStorage::global().reuse_free_buffer_raw(ptr) };
        }
    })
}

extern "system" fn nb_get_java_byte_buffer(
    mut env: JNIEnv<'_>,
    _c: JClass<'_>,
    address: jlong,
) -> jobject {
    ffi_guard("nb_get_java_byte_buffer", ptr::null_mut(), || {
        let ptr = address as usize as *mut NativeByteBuffer;
        if ptr.is_null() {
            return ptr::null_mut();
        }
        let buf = unsafe { &mut *ptr };
        buf.get_or_init_java_byte_buffer(&mut env)
            .unwrap_or(ptr::null_mut())
    })
}

// =========================================================================
// ConnectionsManager JNI natives
// =========================================================================

extern "system" fn cm_get_current_time_millis(
    _env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
) -> jlong {
    account_ffi_guard("cm_get_current_time_millis", instance_num, || {
        let mgr = get_instance(instance_num);
        mgr.current_time_millis() + i64::from(mgr.time_difference()) * 1000
    })
}

extern "system" fn cm_get_current_time(
    _env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
) -> jint {
    account_ffi_guard("cm_get_current_time", instance_num, || {
        get_instance(instance_num).current_time()
    })
}

extern "system" fn cm_get_current_ping_time(
    _env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
) -> jint {
    account_ffi_guard("cm_get_current_ping_time", instance_num, || {
        get_instance(instance_num).current_ping_time()
    })
}

extern "system" fn cm_get_current_datacenter_id(
    _env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
) -> jint {
    account_ffi_guard("cm_get_current_datacenter_id", instance_num, || {
        get_instance(instance_num).current_datacenter_id() as jint
    })
}

extern "system" fn cm_get_current_auth_key_id(
    _env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
) -> jlong {
    account_ffi_guard("cm_get_current_auth_key_id", instance_num, || {
        get_instance(instance_num).current_auth_key_id()
    })
}

extern "system" fn cm_is_test_backend(
    _env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
) -> jint {
    account_ffi_guard("cm_is_test_backend", instance_num, || {
        if get_instance(instance_num).is_test_backend() {
            1
        } else {
            0
        }
    })
}

extern "system" fn cm_get_time_difference(
    _env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
) -> jint {
    account_ffi_guard("cm_get_time_difference", instance_num, || {
        get_instance(instance_num).time_difference()
    })
}

extern "system" fn cm_send_request(
    mut env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    object: jlong,
    flags: jint,
    datacenter_id: jint,
    connection_type: jint,
    immediate: jboolean,
    token: jint,
    download_size: jint,
) {
    // This is a consuming handoff, even on rejection. Reclaim the detached
    // Java buffer before checking the account or entering the actor queue.
    let result: Result<(), &'static str> = ffi_guard("cm_send_request", Err("ffi_panic"), || {
        let Some(raw) = NonNull::new(object as usize as *mut NativeByteBuffer) else {
            log::warn!("tgnet acct={instance_num} cm_send_request reject=null_buffer token={token} flags={flags:#x} dc={datacenter_id} ct={connection_type:#x}");
            return Err("null_buffer");
        };
        let pooled = unsafe { PooledBuffer::from_raw(raw) };
        if !valid_account(instance_num) {
            log::warn!("tgnet acct={instance_num} cm_send_request reject=invalid_account token={token}");
            return Err("invalid_account");
        }
        let object_bytes = pooled.into_bytes();
        if get_instance(instance_num).send_java_request(
            object_bytes,
            flags as u32,
            datacenter_id as u32,
            connection_type as u32,
            immediate != 0,
            token,
            download_size.max(0) as u32,
        ) == 0 {
            return Err("send_java_request_zero");
        }
        Ok(())
    });
    if let Err(reason) = result {
        // Java's finally block must retire the listener instead of waiting
        // forever for a native completion that cannot arrive.
        let msg = format!("Native request rejected: {reason}");
        log::warn!("tgnet acct={instance_num} cm_send_request throwing {msg}");
        ffi_guard("cm_send_request rejection", (), || {
            let _ = env.throw_new("java/lang/IllegalStateException", msg);
        });
    }
}

extern "system" fn cm_cancel_request(
    _env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    token: jint,
    notify_server: jboolean,
) {
    account_ffi_guard("cm_cancel_request", instance_num, || {
        get_instance(instance_num).cancel_request(token, notify_server != 0);
    })
}

extern "system" fn cm_fail_not_running_request(
    _env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    token: jint,
) {
    account_ffi_guard("cm_fail_not_running_request", instance_num, || {
        get_instance(instance_num).fail_not_running_request(token);
    })
}

extern "system" fn cm_received_integrity_check_classic(
    mut env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    request_token: jint,
    nonce: JString<'_>,
    token: JString<'_>,
) {
    account_ffi_guard("cm_received_integrity_check_classic", instance_num, || {
        let nonce_str = read_jstring(&mut env, &nonce);
        let token_str = read_jstring(&mut env, &token);
        get_instance(instance_num).received_integrity_check_classic(request_token, nonce_str, token_str);
    })
}

extern "system" fn cm_received_captcha_result(
    mut env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    request_token: jint,
    generation: jint,
    token: JString<'_>,
) {
    account_ffi_guard("cm_received_captcha_result", instance_num, || {
        let token_str = if token.is_null() {
            "RECAPTCHA_FAILED_TOKEN_NULL".to_string()
        } else {
            let s = read_jstring(&mut env, &token);
            if s.is_empty() {
                "RECAPTCHA_FAILED_TOKEN_NULL".to_string()
            } else {
                s
            }
        };
        get_instance(instance_num).received_captcha_result(request_token, generation, token_str);
    })
}

extern "system" fn cm_is_good_prime(
    env: JNIEnv<'_>,
    _c: JClass<'_>,
    prime: JByteArray<'_>,
    g: jint,
) -> jboolean {
    ffi_guard("cm_is_good_prime", JNI_FALSE, || {
        if prime.is_null() || g < 0 {
            return JNI_FALSE;
        }
        let Ok(bytes) = env.convert_byte_array(&prime) else {
            return JNI_FALSE;
        };
        let bn = BigUint::from_bytes_be(&bytes);
        if is_good_prime(&bn, g as u32) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    })
}

extern "system" fn cm_clean_up(
    _env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    reset_keys: jboolean,
) {
    account_ffi_guard("cm_clean_up", instance_num, || {
        get_instance(instance_num).clean_up(reset_keys != 0, -1);
    })
}

extern "system" fn cm_cancel_requests_for_guid(
    _env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    guid: jint,
) {
    account_ffi_guard("cm_cancel_requests_for_guid", instance_num, || {
        get_instance(instance_num).cancel_requests_for_guid(guid);
    })
}

extern "system" fn cm_bind_request_to_guid(
    _env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    request_token: jint,
    guid: jint,
) {
    account_ffi_guard("cm_bind_request_to_guid", instance_num, || {
        get_instance(instance_num).bind_request_to_guid(request_token, guid);
    })
}

extern "system" fn cm_apply_datacenter_address(
    mut env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    datacenter_id: jint,
    ip_address: JString<'_>,
    port: jint,
) {
    account_ffi_guard("cm_apply_datacenter_address", instance_num, || {
        let ip = read_jstring(&mut env, &ip_address);
        get_instance(instance_num).apply_datacenter_address(datacenter_id as u32, ip, port);
    })
}

extern "system" fn cm_set_proxy_settings(
    mut env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    address: JString<'_>,
    port: jint,
    username: JString<'_>,
    password: JString<'_>,
    secret: JString<'_>,
) {
    account_ffi_guard("cm_set_proxy_settings", instance_num, || {
        let address = read_jstring(&mut env, &address);
        let username = read_jstring(&mut env, &username);
        let password = read_jstring(&mut env, &password);
        let secret = read_jstring(&mut env, &secret);
        get_instance(instance_num).set_proxy_settings(address, port as u16, username, password, secret);
    })
}

extern "system" fn cm_get_transport_stats(
    env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    token: jint,
) -> jlongArray {
    account_ffi_guard("cm_get_transport_stats", instance_num, || {
        let stats = get_instance(instance_num).transport_stats(token)?;
        let out = env.new_long_array(stats.len() as jint).ok()?;
        env.set_long_array_region(&out, 0, &stats).ok()?;
        Some(out.into_raw())
    }).unwrap_or(ptr::null_mut())
}

extern "system" fn cm_get_connection_state(
    _env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
) -> jint {
    account_ffi_guard("cm_get_connection_state", instance_num, || {
        get_instance(instance_num).connection_state()
    })
}

extern "system" fn cm_set_user_id(
    _env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    id: jlong,
) {
    account_ffi_guard("cm_set_user_id", instance_num, || {
        get_instance(instance_num).set_user_id(id);
    })
}

#[allow(clippy::too_many_arguments)]
extern "system" fn cm_init(
    mut env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    version: jint,
    layer: jint,
    api_id: jint,
    device_model: JString<'_>,
    system_version: JString<'_>,
    app_version: JString<'_>,
    lang_code: JString<'_>,
    system_lang_code: JString<'_>,
    config_path: JString<'_>,
    log_path: JString<'_>,
    reg_id: JString<'_>,
    cert_fingerprint: JString<'_>,
    installer_id: JString<'_>,
    package_id: JString<'_>,
    timezone_offset: jint,
    user_id: jlong,
    user_premium: jboolean,
    enable_push_connection: jboolean,
    has_network: jboolean,
    network_type: jint,
    performance_class: jint,
) {
    account_ffi_guard("cm_init", instance_num, || {
        let params = InitParams {
            version: version as u32,
            layer,
            api_id,
            device_model: read_jstring(&mut env, &device_model),
            system_version: read_jstring(&mut env, &system_version),
            app_version: read_jstring(&mut env, &app_version),
            lang_code: read_jstring(&mut env, &lang_code),
            system_lang_code: read_jstring(&mut env, &system_lang_code),
            config_path: read_jstring(&mut env, &config_path),
            log_path: read_jstring(&mut env, &log_path),
            reg_id: read_jstring(&mut env, &reg_id),
            cert_fingerprint: read_jstring(&mut env, &cert_fingerprint),
            installer_id: read_jstring(&mut env, &installer_id),
            package_id: read_jstring(&mut env, &package_id),
            timezone_offset,
            user_id,
            user_premium: user_premium != 0,
            enable_push_connection: enable_push_connection != 0,
            has_network: has_network != 0,
            network_type,
            performance_class,
            is_paused: true,
        };
        let _ = crate::get_mtproto(instance_num).set_network(params.has_network, Some(network_type));
        get_instance(instance_num).init(params);
    })
}

extern "system" fn cm_set_lang_code(
    mut env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    lang_code: JString<'_>,
) {
    account_ffi_guard("cm_set_lang_code", instance_num, || {
        let s = read_jstring(&mut env, &lang_code);
        get_instance(instance_num).set_lang_code(s);
    })
}

extern "system" fn cm_set_reg_id(
    mut env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    reg_id: JString<'_>,
) {
    account_ffi_guard("cm_set_reg_id", instance_num, || {
        let s = read_jstring(&mut env, &reg_id);
        get_instance(instance_num).set_reg_id(s);
    })
}

extern "system" fn cm_set_system_lang_code(
    mut env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    lang_code: JString<'_>,
) {
    account_ffi_guard("cm_set_system_lang_code", instance_num, || {
        let s = read_jstring(&mut env, &lang_code);
        get_instance(instance_num).set_system_lang_code(s);
    })
}

extern "system" fn cm_switch_backend(
    _env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    restart: jboolean,
) {
    account_ffi_guard("cm_switch_backend", instance_num, || {
        get_instance(instance_num).switch_backend(restart != 0);
    })
}

extern "system" fn cm_pause_network(_env: JNIEnv<'_>, _c: JClass<'_>, instance_num: jint) {
    account_ffi_guard("cm_pause_network", instance_num, || {
        get_instance(instance_num).pause_network();
    })
}

extern "system" fn cm_resume_network(
    _env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    partial: jboolean,
) {
    account_ffi_guard("cm_resume_network", instance_num, || {
        get_instance(instance_num).resume_network(partial != 0);
    })
}

extern "system" fn cm_update_dc_settings(_env: JNIEnv<'_>, _c: JClass<'_>, instance_num: jint) {
    account_ffi_guard("cm_update_dc_settings", instance_num, || {
        get_instance(instance_num).update_dc_settings(0, false, false);
    })
}

extern "system" fn cm_move_datacenter(
    _env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    datacenter_id: jint,
) {
    account_ffi_guard("cm_move_datacenter", instance_num, || {
        get_instance(instance_num).move_to_datacenter(datacenter_id as u32);
    })
}

extern "system" fn cm_set_ip_strategy(
    _env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    value: jbyte,
) {
    account_ffi_guard("cm_set_ip_strategy", instance_num, || {
        get_instance(instance_num).set_ip_strategy(value as u8);
    })
}

extern "system" fn cm_set_network_available(
    _env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    value: jboolean,
    network_type: jint,
    slow: jboolean,
) {
    account_ffi_guard("cm_set_network_available", instance_num, || {
        let _ = crate::get_mtproto(instance_num).set_network(value != 0, Some(network_type));
        get_instance(instance_num).set_network_available(value != 0, network_type, slow != 0);
    })
}

extern "system" fn cm_set_push_connection_enabled(
    _env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    value: jboolean,
) {
    account_ffi_guard("cm_set_push_connection_enabled", instance_num, || {
        get_instance(instance_num).set_push_connection_enabled(value != 0);
    })
}

extern "system" fn cm_set_java(
    _env: JNIEnv<'_>,
    _c: JClass<'_>,
    _use_java_byte_buffers: jboolean,
) {
    ffi_guard("cm_set_java", (), || {
        let delegate: Arc<dyn ConnectionsManagerDelegate> = Arc::new(AndroidConnectionsManagerDelegate);
        for a in 0..MAX_ACCOUNT_COUNT {
            get_instance(a as i32).set_delegate(Arc::clone(&delegate));
        }
    })
}

extern "system" fn cm_apply_dns_config(
    mut env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    address: jlong,
    phone: JString<'_>,
    date: jint,
) {
    // Java detaches the address before entering JNI, just as for sendRequest.
    ffi_guard("cm_apply_dns_config", (), || {
        let Some(ptr) = NonNull::new(address as usize as *mut NativeByteBuffer) else {
            return;
        };
        let pooled = unsafe { PooledBuffer::from_raw(ptr) };
        if !valid_account(instance_num) {
            return;
        }
        let phone_str = read_jstring(&mut env, &phone);
        let data = pooled.into_bytes();
        get_instance(instance_num).apply_dns_config(data, phone_str, date);
    })
}

extern "system" fn cm_check_proxy(
    mut env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    address: JString<'_>,
    port: jint,
    username: JString<'_>,
    password: JString<'_>,
    secret: JString<'_>,
    request_time_func: JObject<'_>,
) -> jlong {
    let mut cb_id = 0;
    let ping_id = account_ffi_guard("cm_check_proxy", instance_num, || {
        let address = read_jstring(&mut env, &address);
        let username = read_jstring(&mut env, &username);
        let password = read_jstring(&mut env, &password);
        let secret = read_jstring(&mut env, &secret);
        cb_id = if request_time_func.is_null() {
            0
        } else if let Ok(gref) = env.new_global_ref(&request_time_func) {
            let id = NEXT_PROXY_CB_ID.fetch_add(1, Ordering::Relaxed);
            proxy_delegates()
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .insert(id, gref);
            id
        } else {
            0
        };
        if address.is_empty() || !(1..=u16::MAX as i32).contains(&port) {
            return 0;
        }
        get_instance(instance_num).check_proxy(address, port as u16, username, password, secret, cb_id)
    });
    if ping_id == 0 && cb_id != 0 {
        // Enqueue failed (including panic). Take the registered GlobalRef back
        // before invoking Java so a reentrant check cannot deadlock this thread.
        ffi_guard("cm_check_proxy.rejected", (), || {
            AndroidConnectionsManagerDelegate.on_proxy_check_result(cb_id, -1);
        });
    }
    ping_id
}

extern "system" fn cm_on_host_name_resolved(
    mut env: JNIEnv<'_>,
    _c: JClass<'_>,
    host: JString<'_>,
    address: jlong,
    ip: JString<'_>,
) {
    ffi_guard("cm_on_host_name_resolved", (), || {
        let host_str = read_jstring(&mut env, &host);
        let ip_str = read_jstring(&mut env, &ip);
        if let Some((account, token)) = decode_resolve_token(address) {
            get_instance(account).on_host_name_resolved(host_str, token, ip_str);
        }
    })
}

extern "system" fn cm_discard_connection(
    _env: JNIEnv<'_>,
    _c: JClass<'_>,
    instance_num: jint,
    datacenter_id: jint,
    connection_type: jint,
) {
    account_ffi_guard("cm_discard_connection", instance_num, || {
        get_instance(instance_num).discard_connection(datacenter_id as u32, connection_type as u32);
    })
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_tgnet_ConnectionsManager_native_1test_1AuthAuthorization(
    _env: JNIEnv<'_>,
    _clazz: JClass<'_>,
    address: jlong,
) -> jboolean {
    ffi_guard("native_1test_1AuthAuthorization", JNI_FALSE, || {
        let ptr = address as usize as *mut NativeByteBuffer;
        if ptr.is_null() {
            return JNI_FALSE;
        }
        let buf = unsafe { &mut *ptr };
        let Ok(ctor) = buf.read_uint32() else {
            return JNI_FALSE;
        };
        if AuthAuthorization::deserialize(buf, ctor).is_ok() {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_tgnet_ConnectionsManager_nativeTestGenerateClientHello(
    mut env: JNIEnv<'_>,
    _clazz: JClass<'_>,
    domain: JString<'_>,
) -> jbyteArray {
    ffi_guard("nativeTestGenerateClientHello", ptr::null_mut(), || {
        let domain_str = read_jstring(&mut env, &domain);
        let hello = TlsHello::new_default(domain_str);
        let bytes = hello.write_to_vec();
        env.byte_array_from_slice(&bytes)
            .map(|arr| arr.into_raw())
            .unwrap_or(ptr::null_mut())
    })
}

// =========================================================================
// Delegate implementation dispatching callbacks into JVM
// =========================================================================

pub struct AndroidConnectionsManagerDelegate;

impl ConnectionsManagerDelegate for AndroidConnectionsManagerDelegate {
    fn on_update(&self, instance_num: i32) {
        with_jni_env(|env, ids| {
            let cls: &JClass<'_> = ids.class_connections_manager.as_obj().into();
            let _ = unsafe {
                env.call_static_method_unchecked(
                    cls,
                    ids.on_update,
                    ReturnType::Primitive(Primitive::Void),
                    &[JValue::Int(instance_num).as_jni()],
                )
            };
        });
    }

    fn on_session_created(&self, instance_num: i32) {
        with_jni_env(|env, ids| {
            let cls: &JClass<'_> = ids.class_connections_manager.as_obj().into();
            let _ = unsafe {
                env.call_static_method_unchecked(
                    cls,
                    ids.on_session_created,
                    ReturnType::Primitive(Primitive::Void),
                    &[JValue::Int(instance_num).as_jni()],
                )
            };
        });
    }

    fn on_connection_state_changed(&self, state: ConnectionState, instance_num: i32) {
        with_jni_env(|env, ids| {
            let cls: &JClass<'_> = ids.class_connections_manager.as_obj().into();
            let _ = unsafe {
                env.call_static_method_unchecked(
                    cls,
                    ids.on_connection_state_changed,
                    ReturnType::Primitive(Primitive::Void),
                    &[
                        JValue::Int(state as i32).as_jni(),
                        JValue::Int(instance_num).as_jni(),
                    ],
                )
            };
        });
    }

    fn on_unparsed_message_received(
        &self,
        req_message_id: i64,
        mut buffer: PooledBuffer,
        connection_type: u32,
        instance_num: i32,
    ) {
        if connection_type != super::defines::ConnectionType::Generic as u32 {
            return;
        }
        // Java only borrows this buffer for synchronous decoding. Keep the
        // owner alive here, including on callback failure or unwind.
        let addr = (&mut *buffer as *mut NativeByteBuffer) as jlong;
        with_jni_env(|env, ids| {
            let cls: &JClass<'_> = ids.class_connections_manager.as_obj().into();
            let _ = unsafe {
                env.call_static_method_unchecked(
                    cls,
                    ids.on_unparsed_message_received,
                    ReturnType::Primitive(Primitive::Void),
                    &[
                        JValue::Long(addr).as_jni(),
                        JValue::Int(instance_num).as_jni(),
                        JValue::Long(req_message_id).as_jni(),
                    ],
                )
            };
        });
    }

    fn on_logout(&self, instance_num: i32) {
        with_jni_env(|env, ids| {
            let cls: &JClass<'_> = ids.class_connections_manager.as_obj().into();
            let _ = unsafe {
                env.call_static_method_unchecked(
                    cls,
                    ids.on_logout,
                    ReturnType::Primitive(Primitive::Void),
                    &[JValue::Int(instance_num).as_jni()],
                )
            };
        });
    }

    fn on_update_config(&self, config: &TlConfig, instance_num: i32) {
        let Ok(size) = config.get_object_size() else {
            return;
        };
        let mut buf = BuffersStorage::global().get_free_buffer(size);
        if config.serialize_to_stream(&mut buf).is_err() {
            return;
        }
        buf.set_position(0);
        let addr = (&mut *buf as *mut NativeByteBuffer) as jlong;
        with_jni_env(|env, ids| {
            let cls: &JClass<'_> = ids.class_connections_manager.as_obj().into();
            let _ = unsafe {
                env.call_static_method_unchecked(
                    cls,
                    ids.on_update_config,
                    ReturnType::Primitive(Primitive::Void),
                    &[JValue::Long(addr).as_jni(), JValue::Int(instance_num).as_jni()],
                )
            };
        });
    }

    fn on_internal_push_received(&self, instance_num: i32) {
        with_jni_env(|env, ids| {
            let cls: &JClass<'_> = ids.class_connections_manager.as_obj().into();
            let _ = unsafe {
                env.call_static_method_unchecked(
                    cls,
                    ids.on_internal_push_received,
                    ReturnType::Primitive(Primitive::Void),
                    &[JValue::Int(instance_num).as_jni()],
                )
            };
        });
    }

    fn on_bytes_sent(&self, amount: i32, network_type: i32, instance_num: i32) {
        with_jni_env(|env, ids| {
            let cls: &JClass<'_> = ids.class_connections_manager.as_obj().into();
            let _ = unsafe {
                env.call_static_method_unchecked(
                    cls,
                    ids.on_bytes_sent,
                    ReturnType::Primitive(Primitive::Void),
                    &[
                        JValue::Int(amount).as_jni(),
                        JValue::Int(network_type).as_jni(),
                        JValue::Int(instance_num).as_jni(),
                    ],
                )
            };
        });
    }

    fn on_bytes_received(&self, amount: i32, network_type: i32, instance_num: i32) {
        with_jni_env(|env, ids| {
            let cls: &JClass<'_> = ids.class_connections_manager.as_obj().into();
            let _ = unsafe {
                env.call_static_method_unchecked(
                    cls,
                    ids.on_bytes_received,
                    ReturnType::Primitive(Primitive::Void),
                    &[
                        JValue::Int(amount).as_jni(),
                        JValue::Int(network_type).as_jni(),
                        JValue::Int(instance_num).as_jni(),
                    ],
                )
            };
        });
    }

    fn on_request_new_server_ip_and_port(&self, second: i32, instance_num: i32) {
        with_jni_env(|env, ids| {
            let cls: &JClass<'_> = ids.class_connections_manager.as_obj().into();
            let _ = unsafe {
                env.call_static_method_unchecked(
                    cls,
                    ids.on_request_new_server_ip_and_port,
                    ReturnType::Primitive(Primitive::Void),
                    &[JValue::Int(second).as_jni(), JValue::Int(instance_num).as_jni()],
                )
            };
        });
    }

    fn on_proxy_error(&self, _instance_num: i32) {
        with_jni_env(|env, ids| {
            let cls: &JClass<'_> = ids.class_connections_manager.as_obj().into();
            let _ = unsafe {
                env.call_static_method_unchecked(
                    cls,
                    ids.on_proxy_error,
                    ReturnType::Primitive(Primitive::Void),
                    &[],
                )
            };
        });
    }

    fn get_host_by_name(&self, domain: &str, instance_num: i32, address_token: i64) {
        let Some(address_token) = encode_resolve_token(instance_num, address_token) else {
            return;
        };
        with_jni_env(|env, ids| {
            let _ = env.with_local_frame(8, |env| {
                let cls: &JClass<'_> = ids.class_connections_manager.as_obj().into();
                let domain_jstr = env.new_string(domain)?;
                unsafe {
                    env.call_static_method_unchecked(
                        cls,
                        ids.get_host_by_name,
                        ReturnType::Primitive(Primitive::Void),
                        &[
                            JValue::Object(&domain_jstr).as_jni(),
                            JValue::Long(address_token).as_jni(),
                        ],
                    )?;
                }
                Ok::<(), jni::errors::Error>(())
            });
        });
    }

    fn get_init_flags(&self, _instance_num: i32) -> i32 {
        with_jni_env(|env, ids| {
            let cls: &JClass<'_> = ids.class_connections_manager.as_obj().into();
            let res = unsafe {
                env.call_static_method_unchecked(
                    cls,
                    ids.get_init_flags,
                    ReturnType::Primitive(Primitive::Int),
                    &[],
                )
            };
            res.and_then(|v| v.i()).unwrap_or(0)
        })
        .unwrap_or(0)
    }

    fn on_premium_flood_wait(&self, instance_num: i32, request_token: i32, is_upload: bool) {
        with_jni_env(|env, ids| {
            let cls: &JClass<'_> = ids.class_connections_manager.as_obj().into();
            let _ = unsafe {
                env.call_static_method_unchecked(
                    cls,
                    ids.on_premium_flood_wait,
                    ReturnType::Primitive(Primitive::Void),
                    &[
                        JValue::Int(instance_num).as_jni(),
                        JValue::Int(request_token).as_jni(),
                        JValue::Bool(if is_upload { 1 } else { 0 }).as_jni(),
                    ],
                )
            };
        });
    }

    fn on_integrity_check_classic(
        &self,
        instance_num: i32,
        request_token: i32,
        project: &str,
        nonce: &str,
    ) {
        with_jni_env(|env, ids| {
            let _ = env.with_local_frame(8, |env| {
                let cls: &JClass<'_> = ids.class_connections_manager.as_obj().into();
                let proj_jstr = env.new_string(project)?;
                let nonce_jstr = env.new_string(nonce)?;
                unsafe {
                    env.call_static_method_unchecked(
                        cls,
                        ids.on_integrity_check_classic,
                        ReturnType::Primitive(Primitive::Void),
                        &[
                            JValue::Int(instance_num).as_jni(),
                            JValue::Int(request_token).as_jni(),
                            JValue::Object(&proj_jstr).as_jni(),
                            JValue::Object(&nonce_jstr).as_jni(),
                        ],
                    )?;
                }
                Ok::<(), jni::errors::Error>(())
            });
        });
    }

    fn on_captcha_check(
        &self,
        instance_num: i32,
        request_token: i32,
        generation: i32,
        action: &str,
        key_id: &str,
    ) {
        with_jni_env(|env, ids| {
            let _ = env.with_local_frame(8, |env| {
                let cls: &JClass<'_> = ids.class_connections_manager.as_obj().into();
                let action_jstr = env.new_string(action)?;
                let key_jstr = env.new_string(key_id)?;
                unsafe {
                    env.call_static_method_unchecked(
                        cls,
                        ids.on_captcha_check,
                        ReturnType::Primitive(Primitive::Void),
                        &[
                            JValue::Int(instance_num).as_jni(),
                            JValue::Int(request_token).as_jni(),
                            JValue::Int(generation).as_jni(),
                            JValue::Object(&action_jstr).as_jni(),
                            JValue::Object(&key_jstr).as_jni(),
                        ],
                    )?;
                }
                Ok::<(), jni::errors::Error>(())
            });
        });
    }

    fn on_request_complete(
        &self,
        instance_num: i32,
        token: i32,
        mut response: Option<PooledBuffer>,
        error_code: i32,
        error_text: Option<&str>,
        network_type: i32,
        timestamp: i64,
        request_msg_id: i64,
        dc_id: i32,
    ) {
        let resp_addr = response
            .as_deref_mut()
            .map_or(0, |buf| (buf as *mut NativeByteBuffer) as jlong);
        with_jni_env(|env, ids| {
            let _ = env.with_local_frame(8, |env| {
                let cls: &JClass<'_> = ids.class_connections_manager.as_obj().into();
                let err_obj: JObject<'_> = match error_text {
                    Some(t) => env.new_string(t)?.into(),
                    None => JObject::null(),
                };
                unsafe {
                    env.call_static_method_unchecked(
                        cls,
                        ids.on_request_complete,
                        ReturnType::Primitive(Primitive::Void),
                        &[
                            JValue::Int(instance_num).as_jni(),
                            JValue::Int(token).as_jni(),
                            JValue::Long(resp_addr).as_jni(),
                            JValue::Int(error_code).as_jni(),
                            JValue::Object(&err_obj).as_jni(),
                            JValue::Int(network_type).as_jni(),
                            JValue::Long(timestamp).as_jni(),
                            JValue::Long(request_msg_id).as_jni(),
                            JValue::Int(dc_id).as_jni(),
                        ],
                    )?;
                }
                Ok::<(), jni::errors::Error>(())
            });
        });
    }

    fn on_request_quick_ack(&self, instance_num: i32, token: i32) {
        with_jni_env(|env, ids| {
            let cls: &JClass<'_> = ids.class_connections_manager.as_obj().into();
            let _ = unsafe {
                env.call_static_method_unchecked(
                    cls,
                    ids.on_request_quick_ack,
                    ReturnType::Primitive(Primitive::Void),
                    &[JValue::Int(instance_num).as_jni(), JValue::Int(token).as_jni()],
                )
            };
        });
    }

    fn on_request_write_to_socket(&self, instance_num: i32, token: i32) {
        with_jni_env(|env, ids| {
            let cls: &JClass<'_> = ids.class_connections_manager.as_obj().into();
            let _ = unsafe {
                env.call_static_method_unchecked(
                    cls,
                    ids.on_request_write_to_socket,
                    ReturnType::Primitive(Primitive::Void),
                    &[JValue::Int(instance_num).as_jni(), JValue::Int(token).as_jni()],
                )
            };
        });
    }

    fn on_request_clear(&self, instance_num: i32, token: i32, time: bool) {
        with_jni_env(|env, ids| {
            let cls: &JClass<'_> = ids.class_connections_manager.as_obj().into();
            let _ = unsafe {
                env.call_static_method_unchecked(
                    cls,
                    ids.on_request_clear,
                    ReturnType::Primitive(Primitive::Void),
                    &[
                        JValue::Int(instance_num).as_jni(),
                        JValue::Int(token).as_jni(),
                        JValue::Bool(if time { 1 } else { 0 }).as_jni(),
                    ],
                )
            };
        });
    }

    fn on_proxy_check_result(&self, callback_id: u64, request_time: i64) {
        if callback_id == 0 {
            return;
        }
        let Some(gref) = proxy_delegates()
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .remove(&callback_id)
        else {
            return;
        };
        with_jni_env(|env, ids| {
            let _ = unsafe {
                env.call_method_unchecked(
                    gref.as_obj(),
                    ids.method_request_time_delegate_run,
                    ReturnType::Primitive(Primitive::Void),
                    &[JValue::Long(request_time).as_jni()],
                )
            };
        });
    }
}

// =========================================================================
// Registration helper invoked from `JNI_OnLoad`
// =========================================================================

pub fn register_tgnet_natives(vm: &JavaVM, env: &mut JNIEnv<'_>) -> bool {
    if JVM.get().is_none() {
        let vm_clone = match unsafe { JavaVM::from_raw(vm.get_java_vm_pointer()) } {
            Ok(v) => v,
            Err(_) => return false,
        };
        let _ = JVM.set(vm_clone);
    }

    let nb_methods = [
        NativeMethod {
            name: "native_getFreeBuffer".into(),
            sig: "(I)J".into(),
            fn_ptr: nb_get_free_buffer as *mut c_void,
        },
        NativeMethod {
            name: "native_limit".into(),
            sig: "(J)I".into(),
            fn_ptr: nb_limit as *mut c_void,
        },
        NativeMethod {
            name: "native_position".into(),
            sig: "(J)I".into(),
            fn_ptr: nb_position as *mut c_void,
        },
        NativeMethod {
            name: "native_reuse".into(),
            sig: "(J)V".into(),
            fn_ptr: nb_reuse as *mut c_void,
        },
        NativeMethod {
            name: "native_getJavaByteBuffer".into(),
            sig: "(J)Ljava/nio/ByteBuffer;".into(),
            fn_ptr: nb_get_java_byte_buffer as *mut c_void,
        },
    ];
    if env
        .register_native_methods("org/telegram/tgnet/NativeByteBuffer", &nb_methods)
        .is_err()
    {
        return false;
    }

    let cm_methods = [
        NativeMethod {
            name: "native_getCurrentTimeMillis".into(),
            sig: "(I)J".into(),
            fn_ptr: cm_get_current_time_millis as *mut c_void,
        },
        NativeMethod {
            name: "native_getCurrentTime".into(),
            sig: "(I)I".into(),
            fn_ptr: cm_get_current_time as *mut c_void,
        },
        NativeMethod {
            name: "native_getCurrentPingTime".into(),
            sig: "(I)I".into(),
            fn_ptr: cm_get_current_ping_time as *mut c_void,
        },
        NativeMethod {
            name: "native_getCurrentDatacenterId".into(),
            sig: "(I)I".into(),
            fn_ptr: cm_get_current_datacenter_id as *mut c_void,
        },
        NativeMethod {
            name: "native_getCurrentAuthKeyId".into(),
            sig: "(I)J".into(),
            fn_ptr: cm_get_current_auth_key_id as *mut c_void,
        },
        NativeMethod {
            name: "native_isTestBackend".into(),
            sig: "(I)I".into(),
            fn_ptr: cm_is_test_backend as *mut c_void,
        },
        NativeMethod {
            name: "native_getTimeDifference".into(),
            sig: "(I)I".into(),
            fn_ptr: cm_get_time_difference as *mut c_void,
        },
        NativeMethod {
            name: "native_sendRequest".into(),
            sig: "(IJIIIZII)V".into(),
            fn_ptr: cm_send_request as *mut c_void,
        },
        NativeMethod {
            name: "native_cancelRequest".into(),
            sig: "(IIZ)V".into(),
            fn_ptr: cm_cancel_request as *mut c_void,
        },
        NativeMethod {
            name: "native_cleanUp".into(),
            sig: "(IZ)V".into(),
            fn_ptr: cm_clean_up as *mut c_void,
        },
        NativeMethod {
            name: "native_cancelRequestsForGuid".into(),
            sig: "(II)V".into(),
            fn_ptr: cm_cancel_requests_for_guid as *mut c_void,
        },
        NativeMethod {
            name: "native_bindRequestToGuid".into(),
            sig: "(III)V".into(),
            fn_ptr: cm_bind_request_to_guid as *mut c_void,
        },
        NativeMethod {
            name: "native_applyDatacenterAddress".into(),
            sig: "(IILjava/lang/String;I)V".into(),
            fn_ptr: cm_apply_datacenter_address as *mut c_void,
        },
        NativeMethod {
            name: "native_setProxySettings".into(),
            sig: "(ILjava/lang/String;ILjava/lang/String;Ljava/lang/String;Ljava/lang/String;)V"
                .into(),
            fn_ptr: cm_set_proxy_settings as *mut c_void,
        },
        NativeMethod {
            name: "native_getTransportStats".into(),
            sig: "(II)[J".into(),
            fn_ptr: cm_get_transport_stats as *mut c_void,
        },
        NativeMethod {
            name: "native_getConnectionState".into(),
            sig: "(I)I".into(),
            fn_ptr: cm_get_connection_state as *mut c_void,
        },
        NativeMethod {
            name: "native_setUserId".into(),
            sig: "(IJ)V".into(),
            fn_ptr: cm_set_user_id as *mut c_void,
        },
        NativeMethod {
            name: "native_init".into(),
            sig: "(IIIILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;IJZZZII)V".into(),
            fn_ptr: cm_init as *mut c_void,
        },
        NativeMethod {
            name: "native_setLangCode".into(),
            sig: "(ILjava/lang/String;)V".into(),
            fn_ptr: cm_set_lang_code as *mut c_void,
        },
        NativeMethod {
            name: "native_setRegId".into(),
            sig: "(ILjava/lang/String;)V".into(),
            fn_ptr: cm_set_reg_id as *mut c_void,
        },
        NativeMethod {
            name: "native_setSystemLangCode".into(),
            sig: "(ILjava/lang/String;)V".into(),
            fn_ptr: cm_set_system_lang_code as *mut c_void,
        },
        NativeMethod {
            name: "native_switchBackend".into(),
            sig: "(IZ)V".into(),
            fn_ptr: cm_switch_backend as *mut c_void,
        },
        NativeMethod {
            name: "native_pauseNetwork".into(),
            sig: "(I)V".into(),
            fn_ptr: cm_pause_network as *mut c_void,
        },
        NativeMethod {
            name: "native_resumeNetwork".into(),
            sig: "(IZ)V".into(),
            fn_ptr: cm_resume_network as *mut c_void,
        },
        NativeMethod {
            name: "native_updateDcSettings".into(),
            sig: "(I)V".into(),
            fn_ptr: cm_update_dc_settings as *mut c_void,
        },
        NativeMethod {
            name: "native_moveDatacenter".into(),
            sig: "(II)V".into(),
            fn_ptr: cm_move_datacenter as *mut c_void,
        },
        NativeMethod {
            name: "native_setIpStrategy".into(),
            sig: "(IB)V".into(),
            fn_ptr: cm_set_ip_strategy as *mut c_void,
        },
        NativeMethod {
            name: "native_setNetworkAvailable".into(),
            sig: "(IZIZ)V".into(),
            fn_ptr: cm_set_network_available as *mut c_void,
        },
        NativeMethod {
            name: "native_setPushConnectionEnabled".into(),
            sig: "(IZ)V".into(),
            fn_ptr: cm_set_push_connection_enabled as *mut c_void,
        },
        NativeMethod {
            name: "native_setJava".into(),
            sig: "(Z)V".into(),
            fn_ptr: cm_set_java as *mut c_void,
        },
        NativeMethod {
            name: "native_applyDnsConfig".into(),
            sig: "(IJLjava/lang/String;I)V".into(),
            fn_ptr: cm_apply_dns_config as *mut c_void,
        },
        NativeMethod {
            name: "native_checkProxy".into(),
            sig: "(ILjava/lang/String;ILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Lorg/telegram/tgnet/RequestTimeDelegate;)J".into(),
            fn_ptr: cm_check_proxy as *mut c_void,
        },
        NativeMethod {
            name: "native_onHostNameResolved".into(),
            sig: "(Ljava/lang/String;JLjava/lang/String;)V".into(),
            fn_ptr: cm_on_host_name_resolved as *mut c_void,
        },
        NativeMethod {
            name: "native_discardConnection".into(),
            sig: "(III)V".into(),
            fn_ptr: cm_discard_connection as *mut c_void,
        },
        NativeMethod {
            name: "native_failNotRunningRequest".into(),
            sig: "(II)V".into(),
            fn_ptr: cm_fail_not_running_request as *mut c_void,
        },
        NativeMethod {
            name: "native_receivedIntegrityCheckClassic".into(),
            sig: "(IILjava/lang/String;Ljava/lang/String;)V".into(),
            fn_ptr: cm_received_integrity_check_classic as *mut c_void,
        },
        NativeMethod {
            name: "native_receivedCaptchaResult".into(),
            sig: "(IIILjava/lang/String;)V".into(),
            fn_ptr: cm_received_captcha_result as *mut c_void,
        },
        NativeMethod {
            name: "native_isGoodPrime".into(),
            sig: "([BI)Z".into(),
            fn_ptr: cm_is_good_prime as *mut c_void,
        },
    ];
    if env
        .register_native_methods("org/telegram/tgnet/ConnectionsManager", &cm_methods)
        .is_err()
    {
        return false;
    }

    if CACHED_IDS.get().is_none() {
        let Ok(rtd_cls) = env.find_class("org/telegram/tgnet/RequestTimeDelegate") else {
            return false;
        };
        let Ok(rtd_gref) = env.new_global_ref(&rtd_cls) else {
            return false;
        };
        let Ok(rtd_run) = env.get_method_id(&rtd_cls, "run", "(J)V") else {
            return false;
        };

        let Ok(cm_cls) = env.find_class("org/telegram/tgnet/ConnectionsManager") else {
            return false;
        };
        let Ok(cm_gref) = env.new_global_ref(&cm_cls) else {
            return false;
        };

        let Ok(on_request_clear) = env.get_static_method_id(&cm_cls, "onRequestClear", "(IIZ)V")
        else {
            return false;
        };
        let Ok(on_request_complete) = env.get_static_method_id(
            &cm_cls,
            "onRequestComplete",
            "(IIJILjava/lang/String;IJJI)V",
        ) else {
            return false;
        };
        let Ok(on_request_write_to_socket) =
            env.get_static_method_id(&cm_cls, "onRequestWriteToSocket", "(II)V")
        else {
            return false;
        };
        let Ok(on_request_quick_ack) =
            env.get_static_method_id(&cm_cls, "onRequestQuickAck", "(II)V")
        else {
            return false;
        };
        let Ok(on_unparsed_message_received) =
            env.get_static_method_id(&cm_cls, "onUnparsedMessageReceived", "(JIJ)V")
        else {
            return false;
        };
        let Ok(on_update) = env.get_static_method_id(&cm_cls, "onUpdate", "(I)V") else {
            return false;
        };
        let Ok(on_session_created) = env.get_static_method_id(&cm_cls, "onSessionCreated", "(I)V")
        else {
            return false;
        };
        let Ok(on_logout) = env.get_static_method_id(&cm_cls, "onLogout", "(I)V") else {
            return false;
        };
        let Ok(on_connection_state_changed) =
            env.get_static_method_id(&cm_cls, "onConnectionStateChanged", "(II)V")
        else {
            return false;
        };
        let Ok(on_internal_push_received) =
            env.get_static_method_id(&cm_cls, "onInternalPushReceived", "(I)V")
        else {
            return false;
        };
        let Ok(on_update_config) =
            env.get_static_method_id(&cm_cls, "onUpdateConfig", "(JI)V")
        else {
            return false;
        };
        let Ok(on_bytes_sent) = env.get_static_method_id(&cm_cls, "onBytesSent", "(III)V") else {
            return false;
        };
        let Ok(on_bytes_received) =
            env.get_static_method_id(&cm_cls, "onBytesReceived", "(III)V")
        else {
            return false;
        };
        let Ok(on_request_new_server_ip_and_port) =
            env.get_static_method_id(&cm_cls, "onRequestNewServerIpAndPort", "(II)V")
        else {
            return false;
        };
        let Ok(on_proxy_error) = env.get_static_method_id(&cm_cls, "onProxyError", "()V") else {
            return false;
        };
        let Ok(get_host_by_name) =
            env.get_static_method_id(&cm_cls, "getHostByName", "(Ljava/lang/String;J)V")
        else {
            return false;
        };
        let Ok(get_init_flags) = env.get_static_method_id(&cm_cls, "getInitFlags", "()I") else {
            return false;
        };
        let Ok(on_premium_flood_wait) =
            env.get_static_method_id(&cm_cls, "onPremiumFloodWait", "(IIZ)V")
        else {
            return false;
        };
        let Ok(on_integrity_check_classic) = env.get_static_method_id(
            &cm_cls,
            "onIntegrityCheckClassic",
            "(IILjava/lang/String;Ljava/lang/String;)V",
        ) else {
            return false;
        };
        let Ok(on_captcha_check) = env.get_static_method_id(
            &cm_cls,
            "onCaptchaCheck",
            "(IIILjava/lang/String;Ljava/lang/String;)V",
        ) else {
            return false;
        };

        let _ = CACHED_IDS.set(CachedJniIds {
            _class_request_time_delegate: rtd_gref,
            method_request_time_delegate_run: rtd_run,
            class_connections_manager: cm_gref,
            on_request_clear,
            on_request_complete,
            on_request_write_to_socket,
            on_request_quick_ack,
            on_unparsed_message_received,
            on_update,
            on_session_created,
            on_logout,
            on_connection_state_changed,
            on_internal_push_received,
            on_update_config,
            on_bytes_sent,
            on_bytes_received,
            on_request_new_server_ip_and_port,
            on_proxy_error,
            get_host_by_name,
            get_init_flags,
            on_premium_flood_wait,
            on_integrity_check_classic,
            on_captcha_check,
        });
    }

    true
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn host_resolution_round_trips_per_account_counters() {
        for account in 0..MAX_ACCOUNT_COUNT as i32 {
            for token in [1, 2, i32::MAX as i64] {
                let address = encode_resolve_token(account, token).unwrap();
                assert_eq!(decode_resolve_token(address), Some((account, token)));
            }
        }
        assert_eq!(encode_resolve_token(-1, 1), None);
        assert_eq!(encode_resolve_token(MAX_ACCOUNT_COUNT as i32, 1), None);
        assert_eq!(encode_resolve_token(0, 0), None);
        assert_eq!(encode_resolve_token(0, i64::MAX), None);
        assert_eq!(decode_resolve_token(-1), None);
        assert_eq!(decode_resolve_token(MAX_ACCOUNT_COUNT as i64 - 1), None);
    }

    #[test]
    fn jni_never_redirects_invalid_accounts_or_unwinds_into_java() {
        let mut called = false;
        for account in [-1, MAX_ACCOUNT_COUNT as jint] {
            assert_eq!(account_ffi_guard("test", account, || {
                called = true;
                7
            }), 0);
        }
        assert!(!called);
        assert_eq!(account_ffi_guard("test", 0, || 7), 7);
        assert_eq!(account_ffi_guard::<jint>("test", 0, || panic!("callback")), 0);
    }
}
