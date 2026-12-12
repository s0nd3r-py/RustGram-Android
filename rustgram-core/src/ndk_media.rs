use crate::dsp::{encode_telegram_waveform, mix_and_enhance_stereo_pcm16_into};
use crate::image_fx::{average_color_rgba_strided, stack_blur_rgba_strided_in_place};
use crate::jni_buffers::{disjoint_regions, writable_direct_buffer};
use crate::mtproto::MtprotoCrypto;
use crate::ui_math::{solve_bubble_metrics, step_spoiler_particles, SPOILER_BUCKETS};
use jni::objects::{JByteArray, JByteBuffer, JClass, JFloatArray, JIntArray, JObject};
use jni::sys::{jboolean, jfloat, jint, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

#[cfg(target_os = "android")]
#[repr(C)]
struct AndroidBitmapInfo {
    width: u32,
    height: u32,
    stride: u32,
    format: i32,
    flags: u32,
}

#[cfg(target_os = "android")]
const ANDROID_BITMAP_FORMAT_RGBA_8888: i32 = 1;

#[cfg(target_os = "android")]
extern "C" {
    fn AndroidBitmap_getInfo(
        env: *mut jni::sys::JNIEnv,
        jbitmap: jni::sys::jobject,
        info: *mut AndroidBitmapInfo,
    ) -> i32;
    fn AndroidBitmap_lockPixels(
        env: *mut jni::sys::JNIEnv,
        jbitmap: jni::sys::jobject,
        addr_ptr: *mut *mut std::ffi::c_void,
    ) -> i32;
    fn AndroidBitmap_unlockPixels(
        env: *mut jni::sys::JNIEnv,
        jbitmap: jni::sys::jobject,
    ) -> i32;
}

#[cfg(target_os = "android")]
fn with_locked_bitmap<F>(env: &mut JNIEnv, bitmap: &JObject, op: F) -> bool
where
    F: FnOnce(&mut [u8], u32, u32, usize) -> bool,
{
    if bitmap.is_null() {
        return false;
    }
    let mut info = AndroidBitmapInfo {
        width: 0,
        height: 0,
        stride: 0,
        format: 0,
        flags: 0,
    };
    let raw_env = env.get_raw();
    let raw_bmp = bitmap.as_raw();
    let rc_info = unsafe { AndroidBitmap_getInfo(raw_env, raw_bmp, &mut info) };
    if rc_info != 0 || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || info.width == 0 || info.height == 0 {
        return false;
    }
    let mut ptr: *mut std::ffi::c_void = std::ptr::null_mut();
    let rc_lock = unsafe { AndroidBitmap_lockPixels(raw_env, raw_bmp, &mut ptr) };
    if rc_lock != 0 || ptr.is_null() {
        return false;
    }
    let stride = info.stride as usize;
    let total_bytes = stride.saturating_mul(info.height as usize);
    let ok = if total_bytes >= (info.width as usize).saturating_mul(4) {
        let pixels = unsafe { std::slice::from_raw_parts_mut(ptr.cast::<u8>(), total_bytes) };
        op(pixels, info.width, info.height, stride)
    } else {
        false
    };
    let _ = unsafe { AndroidBitmap_unlockPixels(raw_env, raw_bmp) };
    ok
}

#[cfg(not(target_os = "android"))]
fn with_locked_bitmap<F>(_env: &mut JNIEnv, _bitmap: &JObject, _op: F) -> bool
where
    F: FnOnce(&mut [u8], u32, u32, usize) -> bool,
{
    false
}

fn read_byte_array(env: &JNIEnv, arr: &JByteArray, expected_len: usize) -> Option<Vec<u8>> {
    if arr.is_null() {
        return None;
    }
    let bytes = env.convert_byte_array(arr).ok()?;
    if bytes.len() != expected_len {
        return None;
    }
    Some(bytes)
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativeStackBlurBitmap(
    mut env: JNIEnv,
    _class: JClass,
    bitmap: JObject,
    radius: jint,
) -> jboolean {
    let ok = with_locked_bitmap(&mut env, &bitmap, |pixels, w, h, stride| {
        stack_blur_rgba_strided_in_place(pixels, w, h, stride, radius.max(1) as u32).is_ok()
    });
    if ok { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativeAverageBitmapColor(
    mut env: JNIEnv,
    _class: JClass,
    bitmap: JObject,
    left: jint,
    top: jint,
    right: jint,
    bottom: jint,
) -> jint {
    let mut color: u32 = 0xFF00_0000;
    let _ = with_locked_bitmap(&mut env, &bitmap, |pixels, w, h, stride| {
        color = average_color_rgba_strided(pixels, w, h, stride, left, top, right, bottom);
        true
    });
    color as jint
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativeAesIgeDirect(
    env: JNIEnv,
    _class: JClass,
    buffer: JByteBuffer,
    key: JByteArray,
    iv: JByteArray,
    encrypt: jboolean,
    change_iv: jboolean,
    offset: jint,
    length: jint,
) -> jboolean {
    if buffer.is_null() || offset < 0 || length < 0 || (length % 16) != 0 {
        return JNI_FALSE;
    }
    let Some(key_bytes) = read_byte_array(&env, &key, 32) else {
        return JNI_FALSE;
    };
    let Some(iv_bytes) = read_byte_array(&env, &iv, 32) else {
        return JNI_FALSE;
    };
    let Ok(ptr) = env.get_direct_buffer_address(&buffer) else {
        return JNI_FALSE;
    };
    let Ok(cap) = env.get_direct_buffer_capacity(&buffer) else {
        return JNI_FALSE;
    };
    let off = offset as usize;
    let len = length as usize;
    if ptr.is_null() || off.saturating_add(len) > cap {
        return JNI_FALSE;
    }
    let slice = unsafe { std::slice::from_raw_parts_mut(ptr.add(off), len) };
    let res = if encrypt != 0 {
        MtprotoCrypto::aes_ige_encrypt(slice, &key_bytes, &iv_bytes)
    } else {
        MtprotoCrypto::aes_ige_decrypt(slice, &key_bytes, &iv_bytes)
    };
    let Ok(processed) = res else {
        return JNI_FALSE;
    };
    if processed.len() != len {
        return JNI_FALSE;
    }
    slice.copy_from_slice(&processed);
    if change_iv != 0 && len >= 16 {
        let mut next_iv = [0u8; 32];
        next_iv[0..16].copy_from_slice(&slice[len - 16..len]);
        next_iv[16..32].copy_from_slice(&iv_bytes[16..32]);
        let signed: Vec<i8> = next_iv.iter().map(|&b| b as i8).collect();
        let _ = env.set_byte_array_region(&iv, 0, &signed);
    }
    JNI_TRUE
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativeAesCbcDirect(
    env: JNIEnv,
    _class: JClass,
    buffer: JByteBuffer,
    key: JByteArray,
    iv: JByteArray,
    offset: jint,
    length: jint,
    encrypt: jboolean,
) -> jboolean {
    if buffer.is_null() || offset < 0 || length < 0 || (length % 16) != 0 {
        return JNI_FALSE;
    }
    let Some(key_bytes) = read_byte_array(&env, &key, 32) else {
        return JNI_FALSE;
    };
    let Some(iv_bytes) = read_byte_array(&env, &iv, 16) else {
        return JNI_FALSE;
    };
    let Ok(ptr) = env.get_direct_buffer_address(&buffer) else {
        return JNI_FALSE;
    };
    let Ok(cap) = env.get_direct_buffer_capacity(&buffer) else {
        return JNI_FALSE;
    };
    let off = offset as usize;
    let len = length as usize;
    if ptr.is_null() || off.saturating_add(len) > cap {
        return JNI_FALSE;
    }
    let slice = unsafe { std::slice::from_raw_parts_mut(ptr.add(off), len) };
    let Ok((processed, next_iv)) = MtprotoCrypto::aes_cbc_crypt(slice, &key_bytes, &iv_bytes, encrypt != 0) else {
        return JNI_FALSE;
    };
    if processed.len() != len {
        return JNI_FALSE;
    }
    slice.copy_from_slice(&processed);
    let signed: Vec<i8> = next_iv.iter().map(|&b| b as i8).collect();
    let _ = env.set_byte_array_region(&iv, 0, &signed);
    JNI_TRUE
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativeAesCtrDirect(
    env: JNIEnv,
    _class: JClass,
    buffer: JByteBuffer,
    key: JByteArray,
    iv: JByteArray,
    offset: jint,
    length: jint,
) -> jboolean {
    if buffer.is_null() || offset < 0 || length < 0 {
        return JNI_FALSE;
    }
    let Some(key_bytes) = read_byte_array(&env, &key, 32) else {
        return JNI_FALSE;
    };
    let Some(iv_bytes) = read_byte_array(&env, &iv, 16) else {
        return JNI_FALSE;
    };
    let Ok(ptr) = env.get_direct_buffer_address(&buffer) else {
        return JNI_FALSE;
    };
    let Ok(cap) = env.get_direct_buffer_capacity(&buffer) else {
        return JNI_FALSE;
    };
    let off = offset as usize;
    let len = length as usize;
    if ptr.is_null() || off.saturating_add(len) > cap {
        return JNI_FALSE;
    }
    let slice = unsafe { std::slice::from_raw_parts_mut(ptr.add(off), len) };
    let Ok((processed, _next_iv)) = MtprotoCrypto::aes_ctr_crypt(slice, &key_bytes, &iv_bytes) else {
        return JNI_FALSE;
    };
    if processed.len() != len {
        return JNI_FALSE;
    }
    slice.copy_from_slice(&processed);
    JNI_TRUE
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativeSha256Direct<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    prefix: JByteArray<'local>,
    prefix_offset: jint,
    prefix_len: jint,
    buffer: JByteBuffer<'local>,
    buf_offset: jint,
    buf_limit: jint,
) -> JByteArray<'local> {
    if prefix_offset < 0 || prefix_len < 0 || buf_offset < 0 || buf_limit < buf_offset {
        return JByteArray::default();
    }
    use sha2::{Digest, Sha256};
    let mut hasher = Sha256::new();
    if !prefix.is_null() && prefix_len > 0 {
        let Ok(bytes) = env.convert_byte_array(&prefix) else {
            return JByteArray::default();
        };
        let off = prefix_offset as usize;
        let len = prefix_len as usize;
        if off.saturating_add(len) > bytes.len() {
            return JByteArray::default();
        }
        hasher.update(&bytes[off..off + len]);
    }
    if !buffer.is_null() && buf_limit > buf_offset {
        let Ok(ptr) = env.get_direct_buffer_address(&buffer) else {
            return JByteArray::default();
        };
        let Ok(cap) = env.get_direct_buffer_capacity(&buffer) else {
            return JByteArray::default();
        };
        let off = buf_offset as usize;
        let end = buf_limit as usize;
        if ptr.is_null() || end > cap {
            return JByteArray::default();
        }
        let slice = unsafe { std::slice::from_raw_parts(ptr.add(off), end - off) };
        hasher.update(slice);
    }
    let digest = hasher.finalize();
    env.byte_array_from_slice(&digest).unwrap_or_default()
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativeEncodeWaveform<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    pcm: JByteArray<'local>,
) -> JByteArray<'local> {
    if pcm.is_null() {
        return JByteArray::default();
    }
    let Ok(raw) = env.convert_byte_array(&pcm) else {
        return JByteArray::default();
    };
    let wf = encode_telegram_waveform(&raw);
    env.byte_array_from_slice(&wf).unwrap_or_default()
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativeMixStereoPcm16Direct(
    mut env: JNIEnv,
    _class: JClass,
    input: JByteBuffer,
    output: JByteBuffer,
    frames: jint,
    sample_rate: jfloat,
    profile: jint,
    state_array: JFloatArray,
) -> jint {
    if input.is_null() || output.is_null() || state_array.is_null()
        || frames <= 0 || frames > jint::MAX / 2 || !(0..=255).contains(&profile)
    {
        return -1;
    }
    let Some(input_len) = (frames as usize).checked_mul(4) else { return -1; };
    let Some(output_len) = (frames as usize).checked_mul(2) else { return -1; };
    // Reject read-only views and insufficient state before any output mutation.
    if env.get_array_length(&state_array).map_or(true, |n| n < 4)
        || env.call_method(&output, "isReadOnly", "()Z", &[])
            .and_then(|v| v.z()).unwrap_or(true)
    {
        return -1;
    }
    let mut state = [0f32; 4];
    if env.get_float_array_region(&state_array, 0, &mut state).is_err() {
        return -1;
    }
    let Ok(input_ptr) = env.get_direct_buffer_address(&input) else { return -1; };
    let Ok(output_ptr) = env.get_direct_buffer_address(&output) else { return -1; };
    let Ok(input_cap) = env.get_direct_buffer_capacity(&input) else { return -1; };
    let Ok(output_cap) = env.get_direct_buffer_capacity(&output) else { return -1; };
    if input_ptr.is_null() || output_ptr.is_null() || input_len > input_cap || output_len > output_cap {
        return -1;
    }
    let input_start = input_ptr as usize;
    let output_start = output_ptr as usize;
    let Some(input_end) = input_start.checked_add(input_len) else { return -1; };
    let Some(output_end) = output_start.checked_add(output_len) else { return -1; };
    if input_start < output_end && output_start < input_end {
        return -1;
    }
    // Disjoint regions were checked above; PCM is decoded bytewise so sliced
    // direct buffers do not require alignment to i16.
    let stereo_pcm = unsafe { std::slice::from_raw_parts(input_ptr, input_len) };
    let mono_pcm = unsafe { std::slice::from_raw_parts_mut(output_ptr, output_len) };
    let Some(written) = mix_and_enhance_stereo_pcm16_into(
        stereo_pcm, mono_pcm, sample_rate, profile as u8, &mut state,
    ) else { return -1; };
    if env.set_float_array_region(&state_array, 0, &state).is_err() {
        return -1;
    }
    written as jint
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativeStepSpoilerParticles(
    mut env: JNIEnv,
    _class: JClass,
    particles_buf: JByteBuffer,
    state_arr: JIntArray,
    max_particles: jint,
    dt_ms: jfloat,
    rect_params: JFloatArray,
    bitmap_size: jfloat,
    half_strokes: JFloatArray,
    out_points_buf: JByteBuffer,
    out_counts: JIntArray,
    bucket_cap_floats: jint,
) -> jboolean {
    if particles_buf.is_null()
        || state_arr.is_null()
        || rect_params.is_null()
        || half_strokes.is_null()
        || out_points_buf.is_null()
        || out_counts.is_null()
        || max_particles <= 0
        || bucket_cap_floats < 2
        || env.get_array_length(&state_arr).map_or(true, |n| n < 2)
        || env.get_array_length(&out_counts).map_or(true, |n| n < SPOILER_BUCKETS as jint)
        || env.get_array_length(&rect_params).map_or(true, |n| n < 12)
        || env.get_array_length(&half_strokes).map_or(true, |n| n < SPOILER_BUCKETS as jint)
        || env.is_same_object(&state_arr, &out_counts).unwrap_or(true)
    {
        return JNI_FALSE;
    }

    let mut state = [0i32; 2];
    if env.get_int_array_region(&state_arr, 0, &mut state).is_err() {
        return JNI_FALSE;
    }
    let mut rects = [0f32; 12];
    if env.get_float_array_region(&rect_params, 0, &mut rects).is_err() {
        return JNI_FALSE;
    }
    let mut strokes = [0f32; SPOILER_BUCKETS];
    if env.get_float_array_region(&half_strokes, 0, &mut strokes).is_err() {
        return JNI_FALSE;
    }

    let Some((p_ptr, p_cap)) = writable_direct_buffer(&mut env, &particles_buf, std::mem::align_of::<f32>()) else {
        return JNI_FALSE;
    };
    let Some((o_ptr, o_cap)) = writable_direct_buffer(&mut env, &out_points_buf, std::mem::align_of::<f32>()) else {
        return JNI_FALSE;
    };

    let p_floats = p_cap / std::mem::size_of::<f32>();
    let o_floats = o_cap / std::mem::size_of::<f32>();
    let Some(output_needed) = (bucket_cap_floats as usize).checked_mul(SPOILER_BUCKETS) else {
        return JNI_FALSE;
    };
    if p_floats < crate::ui_math::PARTICLE_STRIDE
        || o_floats < output_needed
        || !disjoint_regions((p_ptr, p_cap), (o_ptr, o_cap))
    {
        return JNI_FALSE;
    }

    // Java owners remain alive during the call; both writable, aligned regions
    // are bounded by capacity and do not overlap, including sliced views.
    let particles = unsafe { std::slice::from_raw_parts_mut(p_ptr.cast::<f32>(), p_floats) };
    let out_points = unsafe { std::slice::from_raw_parts_mut(o_ptr.cast::<f32>(), o_floats) };
    let mut active = state[0].max(0) as usize;
    let mut rng = if state[1] == 0 { 0x6D2B_79F5 } else { state[1] as u32 };
    let mut counts = [0i32; SPOILER_BUCKETS];

    let next_active = step_spoiler_particles(
        particles,
        &mut active,
        max_particles as usize,
        &mut rng,
        dt_ms,
        [rects[0], rects[1], rects[2], rects[3]],
        [rects[4], rects[5], rects[6], rects[7]],
        [rects[8], rects[9], rects[10], rects[11]],
        bitmap_size,
        &strokes,
        out_points,
        &mut counts,
        bucket_cap_floats as usize,
    );

    state[0] = next_active as i32;
    state[1] = rng as i32;
    if env.set_int_array_region(&state_arr, 0, &state).is_err() {
        return JNI_FALSE;
    }
    if env.set_int_array_region(&out_counts, 0, &counts).is_err() {
        return JNI_FALSE;
    }
    JNI_TRUE
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativeSolveBubbleMetrics(
    env: JNIEnv,
    _class: JClass,
    max_bubble_width: jint,
    content_width: jint,
    last_line_width: jint,
    time_width: jint,
    min_width: jint,
    h_pad: jint,
    single_line_allowed: jboolean,
    extra_line_height: jint,
    out_metrics: JIntArray,
) -> jboolean {
    if out_metrics.is_null() {
        return JNI_FALSE;
    }
    let res = solve_bubble_metrics(
        max_bubble_width,
        content_width,
        last_line_width,
        time_width,
        min_width,
        h_pad,
        single_line_allowed != 0,
        extra_line_height,
    );
    if env.set_int_array_region(&out_metrics, 0, &res).is_err() {
        return JNI_FALSE;
    }
    JNI_TRUE
}
