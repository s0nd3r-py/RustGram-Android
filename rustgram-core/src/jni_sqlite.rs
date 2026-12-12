//! Pure Rust JNI replacement for `TMessagesProj/jni/SqliteWrapper.cpp`.
//!
//! Uses `rusqlite::ffi` (bundled SQLite) and shares `tgnet::buffers::BuffersStorage`
//! so `SQLiteCursor.columnByteBufferValue` allocates pooled `NativeByteBuffer`s directly
//! without extra JNI copies or dual `libsqlite` static archives.

#![allow(non_snake_case)]

use std::ffi::{CStr, CString};
use std::os::raw::{c_char, c_void};
use std::ptr;
use std::sync::Mutex;

use jni::objects::{JByteBuffer, JObject, JString};
use jni::sys::{jbyteArray, jdouble, jint, jlong, jstring};
use jni::JNIEnv;
use rusqlite::ffi;

use crate::tgnet::buffers::BuffersStorage;

static TEMP_DIR_CACHE: Mutex<String> = Mutex::new(String::new());

fn throw_sqlite3_exception(env: &mut JNIEnv<'_>, handle: *mut ffi::sqlite3) {
    let msg = if handle.is_null() {
        "SQLite error".to_string()
    } else {
        unsafe {
            let err_ptr = ffi::sqlite3_errmsg(handle);
            if err_ptr.is_null() {
                "SQLite error".to_string()
            } else {
                CStr::from_ptr(err_ptr).to_string_lossy().into_owned()
            }
        }
    };
    let _ = env.throw_new("org/telegram/SQLite/SQLiteException", msg);
}

fn jstring_to_cstring(env: &mut JNIEnv<'_>, s: &JString<'_>) -> Option<CString> {
    if s.is_null() {
        return None;
    }
    let jstr = env.get_string(s).ok()?;
    let bytes = jstr.to_bytes();
    CString::new(bytes).ok()
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLitePreparedStatement_step(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    statement_handle: jlong,
) -> jint {
    let handle = statement_handle as usize as *mut ffi::sqlite3_stmt;
    if handle.is_null() {
        throw_sqlite3_exception(&mut env, ptr::null_mut());
        return 0;
    }
    let errcode = unsafe { ffi::sqlite3_step(handle) };
    if errcode == ffi::SQLITE_ROW {
        0
    } else if errcode == ffi::SQLITE_DONE {
        1
    } else if errcode == ffi::SQLITE_BUSY {
        -1
    } else {
        let db = unsafe { ffi::sqlite3_db_handle(handle) };
        throw_sqlite3_exception(&mut env, db);
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLitePreparedStatement_prepare(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    sqlite_handle: jlong,
    sql: JString<'_>,
) -> jlong {
    let handle = sqlite_handle as usize as *mut ffi::sqlite3;
    let Some(sql_cstr) = jstring_to_cstring(&mut env, &sql) else {
        throw_sqlite3_exception(&mut env, handle);
        return 0;
    };
    let mut stmt_handle: *mut ffi::sqlite3_stmt = ptr::null_mut();
    let errcode = unsafe {
        ffi::sqlite3_prepare_v2(
            handle,
            sql_cstr.as_ptr(),
            -1,
            &mut stmt_handle,
            ptr::null_mut(),
        )
    };
    if errcode != ffi::SQLITE_OK {
        throw_sqlite3_exception(&mut env, handle);
    }
    stmt_handle as usize as jlong
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLitePreparedStatement_reset(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    statement_handle: jlong,
) {
    let handle = statement_handle as usize as *mut ffi::sqlite3_stmt;
    if handle.is_null() {
        return;
    }
    let errcode = unsafe { ffi::sqlite3_reset(handle) };
    if errcode != ffi::SQLITE_OK {
        let db = unsafe { ffi::sqlite3_db_handle(handle) };
        throw_sqlite3_exception(&mut env, db);
    }
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLitePreparedStatement_finalize(
    _env: JNIEnv<'_>,
    _object: JObject<'_>,
    statement_handle: jlong,
) {
    let handle = statement_handle as usize as *mut ffi::sqlite3_stmt;
    if !handle.is_null() {
        unsafe {
            ffi::sqlite3_finalize(handle);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLitePreparedStatement_bindByteBuffer(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    statement_handle: jlong,
    index: jint,
    value: JObject<'_>,
    length: jint,
) {
    let handle = statement_handle as usize as *mut ffi::sqlite3_stmt;
    if handle.is_null() {
        throw_sqlite3_exception(&mut env, ptr::null_mut());
        return;
    }
    let jbb = JByteBuffer::from(value);
    if length < 0 {
        let _ = env.throw_new("org/telegram/SQLite/SQLiteException", "Negative blob length");
        return;
    }
    let capacity = match env.get_direct_buffer_capacity(&jbb) {
        Ok(capacity) => capacity,
        Err(_) => {
            let db = unsafe { ffi::sqlite3_db_handle(handle) };
            throw_sqlite3_exception(&mut env, db);
            return;
        }
    };
    // JNI exposes the buffer's base and capacity, independently of position/limit.
    // Validate before SQLITE_TRANSIENT copies length bytes from that base.
    if length as usize > capacity {
        let _ = env.throw_new(
            "org/telegram/SQLite/SQLiteException",
            "Blob length exceeds direct buffer capacity",
        );
        return;
    }
    let buf_ptr = match env.get_direct_buffer_address(&jbb) {
        Ok(p) => p,
        Err(_) => {
            let db = unsafe { ffi::sqlite3_db_handle(handle) };
            throw_sqlite3_exception(&mut env, db);
            return;
        }
    };
    let errcode = unsafe {
        ffi::sqlite3_bind_blob(
            handle,
            index,
            buf_ptr as *const c_void,
            length,
            ffi::SQLITE_TRANSIENT(),
        )
    };
    if errcode != ffi::SQLITE_OK {
        let db = unsafe { ffi::sqlite3_db_handle(handle) };
        throw_sqlite3_exception(&mut env, db);
    }
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLitePreparedStatement_bindString(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    statement_handle: jlong,
    index: jint,
    value: JString<'_>,
) {
    let handle = statement_handle as usize as *mut ffi::sqlite3_stmt;
    if handle.is_null() {
        throw_sqlite3_exception(&mut env, ptr::null_mut());
        return;
    }
    let errcode = if let Some(cstr) = jstring_to_cstring(&mut env, &value) {
        unsafe {
            ffi::sqlite3_bind_text(
                handle,
                index,
                cstr.as_ptr(),
                -1,
                ffi::SQLITE_TRANSIENT(),
            )
        }
    } else {
        unsafe { ffi::sqlite3_bind_null(handle, index) }
    };
    if errcode != ffi::SQLITE_OK {
        let db = unsafe { ffi::sqlite3_db_handle(handle) };
        throw_sqlite3_exception(&mut env, db);
    }
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLitePreparedStatement_bindInt(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    statement_handle: jlong,
    index: jint,
    value: jint,
) {
    let handle = statement_handle as usize as *mut ffi::sqlite3_stmt;
    if handle.is_null() {
        return;
    }
    let errcode = unsafe { ffi::sqlite3_bind_int(handle, index, value) };
    if errcode != ffi::SQLITE_OK {
        let db = unsafe { ffi::sqlite3_db_handle(handle) };
        throw_sqlite3_exception(&mut env, db);
    }
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLitePreparedStatement_bindLong(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    statement_handle: jlong,
    index: jint,
    value: jlong,
) {
    let handle = statement_handle as usize as *mut ffi::sqlite3_stmt;
    if handle.is_null() {
        return;
    }
    let errcode = unsafe { ffi::sqlite3_bind_int64(handle, index, value) };
    if errcode != ffi::SQLITE_OK {
        let db = unsafe { ffi::sqlite3_db_handle(handle) };
        throw_sqlite3_exception(&mut env, db);
    }
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLitePreparedStatement_bindDouble(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    statement_handle: jlong,
    index: jint,
    value: jdouble,
) {
    let handle = statement_handle as usize as *mut ffi::sqlite3_stmt;
    if handle.is_null() {
        return;
    }
    let errcode = unsafe { ffi::sqlite3_bind_double(handle, index, value) };
    if errcode != ffi::SQLITE_OK {
        let db = unsafe { ffi::sqlite3_db_handle(handle) };
        throw_sqlite3_exception(&mut env, db);
    }
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLitePreparedStatement_bindNull(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    statement_handle: jlong,
    index: jint,
) {
    let handle = statement_handle as usize as *mut ffi::sqlite3_stmt;
    if handle.is_null() {
        return;
    }
    let errcode = unsafe { ffi::sqlite3_bind_null(handle, index) };
    if errcode != ffi::SQLITE_OK {
        let db = unsafe { ffi::sqlite3_db_handle(handle) };
        throw_sqlite3_exception(&mut env, db);
    }
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLiteDatabase_closedb(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    sqlite_handle: jlong,
) {
    let handle = sqlite_handle as usize as *mut ffi::sqlite3;
    if handle.is_null() {
        return;
    }
    let err = unsafe { ffi::sqlite3_close(handle) };
    if err != ffi::SQLITE_OK {
        throw_sqlite3_exception(&mut env, handle);
    }
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLiteDatabase_beginTransaction(
    _env: JNIEnv<'_>,
    _object: JObject<'_>,
    sqlite_handle: jlong,
) {
    let handle = sqlite_handle as usize as *mut ffi::sqlite3;
    if handle.is_null() {
        return;
    }
    unsafe {
        ffi::sqlite3_exec(
            handle,
            b"BEGIN\0".as_ptr() as *const c_char,
            None,
            ptr::null_mut(),
            ptr::null_mut(),
        );
    }
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLiteDatabase_commitTransaction(
    _env: JNIEnv<'_>,
    _object: JObject<'_>,
    sqlite_handle: jlong,
) {
    let handle = sqlite_handle as usize as *mut ffi::sqlite3;
    if handle.is_null() {
        return;
    }
    unsafe {
        ffi::sqlite3_exec(
            handle,
            b"COMMIT\0".as_ptr() as *const c_char,
            None,
            ptr::null_mut(),
            ptr::null_mut(),
        );
    }
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLiteDatabase_opendb(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    file_name: JString<'_>,
    temp_dir: JString<'_>,
) -> jlong {
    let Some(file_cstr) = jstring_to_cstring(&mut env, &file_name) else {
        throw_sqlite3_exception(&mut env, ptr::null_mut());
        return 0;
    };
    if let Some(td) = jstring_to_cstring(&mut env, &temp_dir) {
        let mut cache = TEMP_DIR_CACHE.lock().unwrap_or_else(|e| e.into_inner());
        let td_str = td.to_string_lossy();
        if *cache != td_str {
            *cache = td_str.into_owned();
            // `rusqlite` bundled SQLite compiles with SQLITE_TEMP_STORE/Android temp handling;
            // keep `SQLITE_TMPDIR` env aligned for spill files cleanly without touching global raw pointers.
            unsafe { std::env::set_var("SQLITE_TMPDIR", &*cache) };
        }
    }

    let mut handle: *mut ffi::sqlite3 = ptr::null_mut();
    let err = unsafe { ffi::sqlite3_open(file_cstr.as_ptr(), &mut handle) };
    if err != ffi::SQLITE_OK {
        throw_sqlite3_exception(&mut env, handle);
    }
    handle as usize as jlong
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLiteCursor_columnCount(
    _env: JNIEnv<'_>,
    _object: JObject<'_>,
    statement_handle: jlong,
) -> jint {
    let handle = statement_handle as usize as *mut ffi::sqlite3_stmt;
    if handle.is_null() {
        return 0;
    }
    unsafe { ffi::sqlite3_column_count(handle) }
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLiteCursor_columnType(
    _env: JNIEnv<'_>,
    _object: JObject<'_>,
    statement_handle: jlong,
    column_index: jint,
) -> jint {
    let handle = statement_handle as usize as *mut ffi::sqlite3_stmt;
    if handle.is_null() {
        return ffi::SQLITE_NULL;
    }
    unsafe { ffi::sqlite3_column_type(handle, column_index) }
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLiteCursor_columnIsNull(
    _env: JNIEnv<'_>,
    _object: JObject<'_>,
    statement_handle: jlong,
    column_index: jint,
) -> jint {
    let handle = statement_handle as usize as *mut ffi::sqlite3_stmt;
    if handle.is_null() {
        return 1;
    }
    let val_type = unsafe { ffi::sqlite3_column_type(handle, column_index) };
    if val_type == ffi::SQLITE_NULL {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLiteCursor_columnIntValue(
    _env: JNIEnv<'_>,
    _object: JObject<'_>,
    statement_handle: jlong,
    column_index: jint,
) -> jint {
    let handle = statement_handle as usize as *mut ffi::sqlite3_stmt;
    if handle.is_null() {
        return 0;
    }
    unsafe {
        if ffi::sqlite3_column_type(handle, column_index) == ffi::SQLITE_NULL {
            0
        } else {
            ffi::sqlite3_column_int(handle, column_index)
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLiteCursor_columnLongValue(
    _env: JNIEnv<'_>,
    _object: JObject<'_>,
    statement_handle: jlong,
    column_index: jint,
) -> jlong {
    let handle = statement_handle as usize as *mut ffi::sqlite3_stmt;
    if handle.is_null() {
        return 0;
    }
    unsafe {
        if ffi::sqlite3_column_type(handle, column_index) == ffi::SQLITE_NULL {
            0
        } else {
            ffi::sqlite3_column_int64(handle, column_index)
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLiteCursor_columnDoubleValue(
    _env: JNIEnv<'_>,
    _object: JObject<'_>,
    statement_handle: jlong,
    column_index: jint,
) -> jdouble {
    let handle = statement_handle as usize as *mut ffi::sqlite3_stmt;
    if handle.is_null() {
        return 0.0;
    }
    unsafe {
        if ffi::sqlite3_column_type(handle, column_index) == ffi::SQLITE_NULL {
            0.0
        } else {
            ffi::sqlite3_column_double(handle, column_index)
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLiteCursor_columnStringValue(
    env: JNIEnv<'_>,
    _object: JObject<'_>,
    statement_handle: jlong,
    column_index: jint,
) -> jstring {
    let handle = statement_handle as usize as *mut ffi::sqlite3_stmt;
    if handle.is_null() {
        return ptr::null_mut();
    }
    let text_ptr = unsafe { ffi::sqlite3_column_text(handle, column_index) };
    if text_ptr.is_null() {
        return ptr::null_mut();
    }
    let s = unsafe { CStr::from_ptr(text_ptr as *const c_char) }.to_string_lossy();
    env.new_string(s.as_ref())
        .map(|js| js.into_raw())
        .unwrap_or(ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLiteCursor_columnByteArrayValue(
    env: JNIEnv<'_>,
    _object: JObject<'_>,
    statement_handle: jlong,
    column_index: jint,
) -> jbyteArray {
    let handle = statement_handle as usize as *mut ffi::sqlite3_stmt;
    if handle.is_null() {
        return ptr::null_mut();
    }
    let blob_ptr = unsafe { ffi::sqlite3_column_blob(handle, column_index) } as *const u8;
    let length = unsafe { ffi::sqlite3_column_bytes(handle, column_index) };
    if blob_ptr.is_null() || length <= 0 {
        return ptr::null_mut();
    }
    let slice = unsafe { std::slice::from_raw_parts(blob_ptr, length as usize) };
    env.byte_array_from_slice(slice)
        .map(|arr| arr.into_raw())
        .unwrap_or(ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLiteCursor_columnByteBufferValue(
    _env: JNIEnv<'_>,
    _object: JObject<'_>,
    statement_handle: jlong,
    column_index: jint,
) -> jlong {
    let handle = statement_handle as usize as *mut ffi::sqlite3_stmt;
    if handle.is_null() {
        return 0;
    }
    let length = unsafe { ffi::sqlite3_column_bytes(handle, column_index) };
    if length <= 0 {
        return 0;
    }
    let blob_ptr = unsafe { ffi::sqlite3_column_blob(handle, column_index) } as *const u8;
    if blob_ptr.is_null() {
        return 0;
    }
    let len = length as usize;
    let mut pooled = BuffersStorage::global().get_free_buffer(len);
    let src = unsafe { std::slice::from_raw_parts(blob_ptr, len) };
    pooled.as_bytes_mut()[..len].copy_from_slice(src);
    pooled.set_position(0);
    pooled.set_limit(len);
    pooled.into_raw() as usize as jlong
}
