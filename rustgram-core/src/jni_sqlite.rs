//! Pure Rust JNI replacement for `TMessagesProj/jni/SqliteWrapper.cpp`.
//!
//! Uses `rusqlite::ffi` (bundled SQLite) and shares `tgnet::buffers::BuffersStorage`
//! so `SQLiteCursor.columnByteBufferValue` allocates pooled `NativeByteBuffer`s directly
//! without extra JNI copies or dual `libsqlite` static archives.
//!
//! Handles are implementation pointers, not independently validated capabilities.
//! Java wrappers guard their lifetimes and serialize database/statement/cursor use
//! on the storage queue; raw callers must uphold the same contract, including close.
//!
//! Text bindings retain GetStringUTFChars modified UTF-8, as the C++ writer did.
//! Reads accept both that legacy encoding (including isolated UTF-16 surrogates)
//! and standard SQLite UTF-8, also within a single value. The extra modified UTF-8
//! encodings (C0 80 and three-byte surrogates) cannot denote valid standard UTF-8,
//! so no encoding guess or database rewrite is needed. SQLite byte lengths preserve
//! literal NUL. Other malformed bytes each decode to U+FFFD, without passing invalid
//! modified UTF-8 to the JVM. SQL NULL remains distinct from an empty string.

#![allow(non_snake_case)]

use std::ffi::{CStr, CString};
use std::os::raw::{c_char, c_void};
use std::ptr;
use std::sync::Mutex;

use jni::objects::{JByteBuffer, JObject, JString, JThrowable, JValue};
use jni::sys::{jboolean, jbyteArray, jdouble, jint, jlong, jstring};
use jni::JNIEnv;
use rusqlite::ffi;

use crate::tgnet::buffers::BuffersStorage;

static TEMP_DIR_CACHE: Mutex<String> = Mutex::new(String::new());

fn sqlite3_error_message(handle: *mut ffi::sqlite3) -> String {
    if handle.is_null() {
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
    }
}

fn throw_sqlite3_exception(env: &mut JNIEnv<'_>, handle: *mut ffi::sqlite3) {
    let _ = env.throw_new("org/telegram/SQLite/SQLiteException", sqlite3_error_message(handle));
}

fn throw_transaction_exception(env: &mut JNIEnv<'_>, handle: *mut ffi::sqlite3, code: jint) {
    // Transaction callers need the actual result (e.g. BUSY for an explicit
    // commit retry), not only a message or the String constructor's default 0.
    let message = sqlite3_error_message(handle);
    let _ = (|| {
        let text = env.new_string(message)?;
        let error = env.new_object(
            "org/telegram/SQLite/SQLiteException",
            "(ILjava/lang/String;)V",
            &[JValue::Int(code), JValue::Object(text.as_ref())],
        )?;
        env.throw(JThrowable::from(error))
    })();
}

fn execute_transaction(env: &mut JNIEnv<'_>, sqlite_handle: jlong, sql: &[u8]) {
    let handle = sqlite_handle as usize as *mut ffi::sqlite3;
    if handle.is_null() {
        throw_transaction_exception(env, handle, ffi::SQLITE_MISUSE);
        return;
    }
    // All callers provide a static NUL-terminated transaction command.
    let code = unsafe {
        ffi::sqlite3_exec(
            handle,
            sql.as_ptr() as *const c_char,
            None,
            ptr::null_mut(),
            ptr::null_mut(),
        )
    };
    if code != ffi::SQLITE_OK {
        throw_transaction_exception(env, handle, code);
    }
}

fn jstring_to_cstring(env: &mut JNIEnv<'_>, s: &JString<'_>) -> Option<CString> {
    if s.is_null() {
        return None;
    }
    let jstr = env.get_string(s).ok()?;
    let bytes = jstr.to_bytes();
    CString::new(bytes).ok()
}

fn sqlite_text_utf16(bytes: &[u8]) -> Vec<u16> {
    let mut units = Vec::with_capacity(bytes.len());
    let mut offset = 0;
    while offset < bytes.len() {
        let first = bytes[offset];
        if first < 0x80 {
            units.push(u16::from(first));
            offset += 1;
            continue;
        }
        if first == 0xc0 && bytes.get(offset + 1) == Some(&0x80) {
            units.push(0);
            offset += 2;
            continue;
        }
        let (width, minimum, mut scalar) = match first {
            0xc2..=0xdf => (2, 0x80, u32::from(first & 0x1f)),
            0xe0..=0xef => (3, 0x800, u32::from(first & 0x0f)),
            0xf0..=0xf4 => (4, 0x10000, u32::from(first & 0x07)),
            _ => (1, 0, 0),
        };
        let Some(sequence) = bytes.get(offset..offset + width) else {
            units.push(0xfffd);
            offset += 1;
            continue;
        };
        if width == 1 || !sequence[1..].iter().all(|b| b & 0xc0 == 0x80) {
            units.push(0xfffd);
            offset += 1;
            continue;
        }
        for byte in &sequence[1..] {
            scalar = (scalar << 6) | u32::from(byte & 0x3f);
        }
        if scalar < minimum || scalar > 0x10ffff {
            units.push(0xfffd);
            offset += 1;
            continue;
        }
        if scalar <= 0xffff {
            // Deliberately retain surrogate code units from JNI's CESU-8 encoding.
            units.push(scalar as u16);
        } else {
            let supplementary = scalar - 0x10000;
            units.push(0xd800 | (supplementary >> 10) as u16);
            units.push(0xdc00 | (supplementary & 0x3ff) as u16);
        }
        offset += width;
    }
    units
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
    if handle.is_null() {
        throw_sqlite3_exception(&mut env, ptr::null_mut());
        return 0;
    }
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
        return 0;
    }
    if stmt_handle.is_null() {
        let _ = env.throw_new(
            "org/telegram/SQLite/SQLiteException",
            "SQL contains no statement",
        );
        return 0;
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
    let errcode = if value.is_null() {
        unsafe { ffi::sqlite3_bind_null(handle, index) }
    } else {
        let Ok(java_value) = env.get_string(&value) else {
            return;
        };
        // Preserve the existing modified UTF-8 representation. SQLite copies
        // the bytes before the Java string guard releases them.
        let bytes = java_value.to_bytes();
        let Ok(length) = i32::try_from(bytes.len()) else {
            let _ = env.throw_new(
                "org/telegram/SQLite/SQLiteException",
                "Text length exceeds SQLite bind limit",
            );
            return;
        };
        unsafe {
            ffi::sqlite3_bind_text(
                handle,
                index,
                bytes.as_ptr().cast(),
                length,
                ffi::SQLITE_TRANSIENT(),
            )
        }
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
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    sqlite_handle: jlong,
) {
    execute_transaction(&mut env, sqlite_handle, b"BEGIN\0");
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLiteDatabase_commitTransaction(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    sqlite_handle: jlong,
) {
    execute_transaction(&mut env, sqlite_handle, b"COMMIT\0");
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLiteDatabase_rollbackTransaction(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    sqlite_handle: jlong,
) {
    execute_transaction(&mut env, sqlite_handle, b"ROLLBACK\0");
}

#[no_mangle]
pub extern "system" fn Java_org_telegram_SQLite_SQLiteDatabase_isTransactionActive(
    mut env: JNIEnv<'_>,
    _object: JObject<'_>,
    sqlite_handle: jlong,
) -> jboolean {
    let handle = sqlite_handle as usize as *mut ffi::sqlite3;
    if handle.is_null() {
        throw_transaction_exception(&mut env, handle, ffi::SQLITE_MISUSE);
        return 0;
    }
    (unsafe { ffi::sqlite3_get_autocommit(handle) } == 0) as jboolean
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
    mut env: JNIEnv<'_>,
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
    // Call column_text before column_bytes: the pointer then names exactly this
    // UTF-8 representation until another conversion/reset/step on the statement.
    let length = unsafe { ffi::sqlite3_column_bytes(handle, column_index) };
    let bytes = unsafe { std::slice::from_raw_parts(text_ptr, length as usize) };
    if let Ok(text) = std::str::from_utf8(bytes) {
        return env
            .new_string(text)
            .map(|js| js.into_raw())
            .unwrap_or(ptr::null_mut());
    }
    let units = sqlite_text_utf16(bytes);
    // A safe JNI String(char[]) call preserves unpaired UTF-16 surrogates too;
    // converting through a Rust String or unchecked NewStringUTF would lose them.
    // units.len() <= SQLite's nonnegative jint byte length.
    let result = (|| {
        let chars = env.new_char_array(units.len() as jint)?;
        env.set_char_array_region(&chars, 0, &units)?;
        env.new_object("java/lang/String", "([C)V", &[JValue::Object(chars.as_ref())])
            .map(|object| JString::from(object).into_raw())
    })();
    result.unwrap_or(ptr::null_mut())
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
