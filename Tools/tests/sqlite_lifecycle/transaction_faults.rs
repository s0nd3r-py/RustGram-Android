//! Host-fixture-only faults and independent SQLite state observations.
//! This module is included by sqlite_lifecycle.py, never by the Android library.

use std::ffi::CStr;
use std::os::raw::{c_char, c_int, c_void};
use std::ptr;
use std::sync::atomic::{AtomicI32, Ordering};

use jni::{
    objects::JClass,
    sys::{jboolean, jint, jlong},
    JNIEnv,
};
use rusqlite::ffi;

static DENIED_TRANSACTIONS: AtomicI32 = AtomicI32::new(0);

unsafe extern "C" fn authorize(
    _context: *mut c_void,
    action: c_int,
    operation: *const c_char,
    _second: *const c_char,
    _database: *const c_char,
    _trigger: *const c_char,
) -> c_int {
    if action != ffi::SQLITE_TRANSACTION || operation.is_null() {
        return ffi::SQLITE_OK;
    }
    let flag = match unsafe { CStr::from_ptr(operation) }.to_bytes() {
        b"BEGIN" => 1,
        b"COMMIT" => 2,
        b"ROLLBACK" => 4,
        _ => 0,
    };
    if DENIED_TRANSACTIONS.load(Ordering::SeqCst) & flag != 0 {
        ffi::SQLITE_DENY
    } else {
        ffi::SQLITE_OK
    }
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLiteLifecycleTest_setTransactionFaults(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    denied: jint,
) {
    let db = handle as usize as *mut ffi::sqlite3;
    if db.is_null() {
        let _ = env.throw_new("java/lang/AssertionError", "fault fixture requires a live database");
        return;
    }
    DENIED_TRANSACTIONS.store(denied, Ordering::SeqCst);
    let callback: Option<
        unsafe extern "C" fn(
            *mut c_void,
            c_int,
            *const c_char,
            *const c_char,
            *const c_char,
            *const c_char,
        ) -> c_int,
    > = if denied == 0 { None } else { Some(authorize) };
    let code = unsafe { ffi::sqlite3_set_authorizer(db, callback, ptr::null_mut()) };
    if code != ffi::SQLITE_OK {
        let _ = env.throw_new("java/lang/AssertionError", "could not install transaction authorizer");
    }
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLiteLifecycleTest_sqliteAutocommit(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) -> jboolean {
    let db = handle as usize as *mut ffi::sqlite3;
    if db.is_null() {
        let _ = env.throw_new("java/lang/AssertionError", "state fixture requires a live database");
        return 0;
    }
    (unsafe { ffi::sqlite3_get_autocommit(db) } != 0) as jboolean
}
