use crate::pet_engine::{PetPaletteMode, PetWorldState, PlatformBubble};
use crate::jni_buffers::{disjoint_regions, writable_direct_buffer};
use crate::presence_sync;
use crate::profile_presence;
use dashmap::DashMap;
use jni::objects::{JByteArray, JByteBuffer, JClass, JObject, JString};
use jni::sys::{jboolean, jbyteArray, jdouble, jfloat, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Mutex, OnceLock};

static NEXT_PET_ID: AtomicI64 = AtomicI64::new(1);
static PET_WORLDS: OnceLock<DashMap<i64, Mutex<PetWorldState>>> = OnceLock::new();

fn worlds() -> &'static DashMap<i64, Mutex<PetWorldState>> {
    PET_WORLDS.get_or_init(DashMap::new)
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetCreate(
    _env: JNIEnv,
    _class: JClass,
    seed: jint,
) -> jlong {
    let id = NEXT_PET_ID.fetch_add(1, Ordering::Relaxed);
    worlds().insert(id, Mutex::new(PetWorldState::new(seed as u32)));
    id
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetDestroy(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    worlds().remove(&handle);
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetTap(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if let Some(entry) = worlds().get(&handle) {
        if let Ok(mut world) = entry.lock() {
            world.on_tap();
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetReset(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if let Some(entry) = worlds().get(&handle) {
        if let Ok(mut world) = entry.lock() {
            world.reset();
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetDragStart(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    x: jfloat,
    y: jfloat,
) {
    if let Some(entry) = worlds().get(&handle) {
        if let Ok(mut world) = entry.lock() {
            world.on_drag_start(x, y);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetDragStartTarget(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    target_companion: jboolean,
    x: jfloat,
    y: jfloat,
) {
    if let Some(entry) = worlds().get(&handle) {
        if let Ok(mut world) = entry.lock() {
            world.on_drag_start_target(target_companion != 0, x, y);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetDragMove(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    x: jfloat,
    y: jfloat,
) {
    if let Some(entry) = worlds().get(&handle) {
        if let Ok(mut world) = entry.lock() {
            world.on_drag_move(x, y);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetDragEnd(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    vx: jfloat,
    vy: jfloat,
) {
    if let Some(entry) = worlds().get(&handle) {
        if let Ok(mut world) = entry.lock() {
            world.on_drag_end(vx, vy);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetDragMoveTarget(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    target_companion: jboolean,
    x: jfloat,
    y: jfloat,
) {
    if let Some(entry) = worlds().get(&handle) {
        if let Ok(mut world) = entry.lock() {
            world.on_drag_move_target(target_companion != 0, x, y);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetDragEndTarget(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    target_companion: jboolean,
    vx: jfloat,
    vy: jfloat,
) {
    if let Some(entry) = worlds().get(&handle) {
        if let Ok(mut world) = entry.lock() {
            world.on_drag_end_target(target_companion != 0, vx, vy);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetNotifyEvent(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    event_kind: jint,
) {
    if let Some(entry) = worlds().get(&handle) {
        if let Ok(mut world) = entry.lock() {
            world.on_chat_event(event_kind);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetTapCompanion(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if let Some(entry) = worlds().get(&handle) {
        if let Ok(mut world) = entry.lock() {
            world.on_tap_companion();
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetSetTyping(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    typing: jboolean,
) {
    if let Some(entry) = worlds().get(&handle) {
        if let Ok(mut world) = entry.lock() {
            world.set_typing(typing != 0);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetSetCompanion(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    active: jboolean,
    companion_typing: jboolean,
    pair_seed: jlong,
    is_lower_id: jboolean,
    server_time_sec: jdouble,
) {
    if let Some(entry) = worlds().get(&handle) {
        if let Ok(mut world) = entry.lock() {
            world.set_companion_sync(
                active != 0,
                companion_typing != 0,
                pair_seed as u64,
                is_lower_id != 0,
                server_time_sec,
            );
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetSetRenderMask(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    draw_primary: jboolean,
    draw_companion: jboolean,
) {
    if let Some(entry) = worlds().get(&handle) {
        if let Ok(mut world) = entry.lock() {
            world.set_render_mask(draw_primary != 0, draw_companion != 0);
        }
    }
}

/// Steps 2D platform physics & writes RLE pixel draw commands directly into caller-owned DirectByteBuffers:
/// - bubbles_buf: floats [left, top, right, bottom] * bubble_count
/// - out_rects_buf: floats [left, top, right, bottom] * MAX_RECTS (448+ recommended)
/// - out_colors_buf: ints [argb] * MAX_RECTS
/// - out_meta_buf: floats [hitLeft, hitTop, hitRight, hitBottom, shadowCx, shadowCy, shadowRx, shadowRy, shadowAlpha, animState]
#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetStep(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    dt_sec: jfloat,
    scroll_dy: jfloat,
    bubbles_buf: JByteBuffer,
    bubble_ids_buf: JByteBuffer,
    bubble_count: jint,
    viewport_w: jfloat,
    viewport_h: jfloat,
    top_inset: jfloat,
    bottom_inset: jfloat,
    pixel_size: jfloat,
    palette_mode: jint,
    accent_argb: jint,
    out_rects_buf: JByteBuffer,
    out_colors_buf: JByteBuffer,
    out_meta_buf: JByteBuffer,
) -> jint {
    if out_rects_buf.is_null() || out_colors_buf.is_null() || out_meta_buf.is_null() {
        return 0;
    }

    let Some((r_ptr, r_cap)) = writable_direct_buffer(&mut env, &out_rects_buf, std::mem::align_of::<f32>()) else {
        return 0;
    };
    let Some((c_ptr, c_cap)) = writable_direct_buffer(&mut env, &out_colors_buf, std::mem::align_of::<i32>()) else {
        return 0;
    };
    let Some((m_ptr, m_cap)) = writable_direct_buffer(&mut env, &out_meta_buf, std::mem::align_of::<f32>()) else {
        return 0;
    };

    let r_floats = r_cap / std::mem::size_of::<f32>();
    let c_ints = c_cap / std::mem::size_of::<i32>();
    let m_floats = m_cap / std::mem::size_of::<f32>();
    if r_floats < 4
        || c_ints < 1
        || m_floats < 10
        || !disjoint_regions((r_ptr, r_cap), (c_ptr, c_cap))
        || !disjoint_regions((r_ptr, r_cap), (m_ptr, m_cap))
        || !disjoint_regions((c_ptr, c_cap), (m_ptr, m_cap))
    {
        return 0;
    }

    let mut stack_bubbles = [PlatformBubble::default(); 64];
    let mut b_len = 0usize;
    if !bubbles_buf.is_null() && bubble_count > 0 {
        if let (Ok(b_ptr), Ok(b_cap)) = (
            env.get_direct_buffer_address(&bubbles_buf),
            env.get_direct_buffer_capacity(&bubbles_buf),
        ) {
            let b_floats = b_cap / std::mem::size_of::<f32>();
            if !b_ptr.is_null()
                && (b_ptr as usize) % std::mem::align_of::<f32>() == 0
                && b_floats >= 4
            {
                let raw_b = unsafe { std::slice::from_raw_parts(b_ptr.cast::<f32>(), b_floats) };
                let id_slice_opt = if !bubble_ids_buf.is_null() {
                    if let (Ok(id_ptr), Ok(id_cap)) = (
                        env.get_direct_buffer_address(&bubble_ids_buf),
                        env.get_direct_buffer_capacity(&bubble_ids_buf),
                    ) {
                        let id_ints = id_cap / std::mem::size_of::<i32>();
                        if !id_ptr.is_null() && (id_ptr as usize) % std::mem::align_of::<i32>() == 0 {
                            Some(unsafe { std::slice::from_raw_parts(id_ptr.cast::<i32>(), id_ints) })
                        } else {
                            None
                        }
                    } else {
                        None
                    }
                } else {
                    None
                };

                let max_n = (bubble_count as usize).min(b_floats / 4).min(stack_bubbles.len());
                for i in 0..max_n {
                    let base = i * 4;
                    let bid = id_slice_opt.and_then(|s| s.get(i).copied()).unwrap_or(0);
                    stack_bubbles[i] = PlatformBubble {
                        id: bid,
                        left: raw_b[base],
                        top: raw_b[base + 1],
                        right: raw_b[base + 2],
                        bottom: raw_b[base + 3],
                    };
                }
                b_len = max_n;
            }
        }
    }

    // Input values have been copied onto the stack and their shared borrows
    // ended. Output owners are alive, writable, aligned and pairwise disjoint.
    let out_rects = unsafe { std::slice::from_raw_parts_mut(r_ptr.cast::<f32>(), r_floats) };
    let out_colors = unsafe { std::slice::from_raw_parts_mut(c_ptr.cast::<i32>(), c_ints) };
    let out_meta = unsafe { std::slice::from_raw_parts_mut(m_ptr.cast::<f32>(), m_floats) };

    let mode = match palette_mode {
        1 => PetPaletteMode::RustOrange,
        2 => PetPaletteMode::ThemeAccent,
        _ => PetPaletteMode::Classic,
    };

    let Some(entry) = worlds().get(&handle) else {
        return 0;
    };
    let Ok(mut world) = entry.lock() else {
        return 0;
    };

    let res = world.step(
        dt_sec,
        scroll_dy,
        &stack_bubbles[..b_len],
        viewport_w,
        viewport_h,
        top_inset,
        bottom_inset,
        pixel_size,
        out_rects,
        out_colors,
        mode,
        accent_argb as u32,
    );

    out_meta[0] = res.hit_left;
    out_meta[1] = res.hit_top;
    out_meta[2] = res.hit_right;
    out_meta[3] = res.hit_bottom;
    out_meta[4] = res.shadow.cx;
    out_meta[5] = res.shadow.cy;
    out_meta[6] = res.shadow.rx;
    out_meta[7] = res.shadow.ry;
    out_meta[8] = res.shadow.alpha as f32;
    out_meta[9] = res.state as f32;
    if out_meta.len() > 10 {
        out_meta[10] = if res.is_settled { 1.0 } else { 0.0 };
    }
    if out_meta.len() >= 21 {
        out_meta[11] = if res.companion_visible { 1.0 } else { 0.0 };
        out_meta[12] = res.companion_hit_left;
        out_meta[13] = res.companion_hit_top;
        out_meta[14] = res.companion_hit_right;
        out_meta[15] = res.companion_hit_bottom;
        out_meta[16] = res.companion_shadow.cx;
        out_meta[17] = res.companion_shadow.cy;
        out_meta[18] = res.companion_shadow.rx;
        out_meta[19] = res.companion_shadow.ry;
        out_meta[20] = res.companion_shadow.alpha as f32;
    }
    if out_meta.len() >= 24 {
        out_meta[21] = if res.primary_facing_left { 1.0 } else { 0.0 };
        out_meta[22] = if res.companion_facing_left { 1.0 } else { 0.0 };
        out_meta[23] = res.companion_state as f32;
    }
    if out_meta.len() >= 30 {
        out_meta[24] = res.primary_center_x;
        out_meta[25] = res.primary_bottom_y;
        out_meta[26] = res.primary_scale_y;
        out_meta[27] = res.companion_center_x;
        out_meta[28] = res.companion_bottom_y;
        out_meta[29] = res.companion_scale_y;
    }

    res.rect_count as jint
}

fn read_jstring(env: &mut JNIEnv, s: &JString) -> String {
    if s.is_null() {
        return String::new();
    }
    env.get_string(s).map(|js| js.into()).unwrap_or_default()
}

fn new_jstring_or_null(env: &JNIEnv, opt: Option<String>) -> jstring {
    match opt {
        Some(s) => env
            .new_string(s)
            .map(|js| js.into_raw())
            .unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetApplyRemotePacket(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    packet_json: JString,
) {
    let json = read_jstring(&mut env, &packet_json);
    if json.is_empty() {
        return;
    }
    let Some(entry) = worlds().get(&handle) else {
        return;
    };
    let Ok(mut world) = entry.lock() else {
        return;
    };
    let Some(kind) = presence_sync::extract_json_string_field(&json, "type") else {
        return;
    };
    let target = presence_sync::extract_json_string_field(&json, "target").unwrap_or_default();
    // Sender's "self" pet is receiver's companion; sender's "peer" pet is receiver's primary!
    let target_primary = target == "peer";
    match kind.as_str() {
        "grab" => {
            if let (Some(nx), Some(ny)) = (
                presence_sync::extract_json_number_field(&json, "nx"),
                presence_sync::extract_json_number_field(&json, "ny"),
            ) {
                world.apply_remote_grab(target_primary, nx as f32, ny as f32);
            }
        }
        "throw" => {
            if let (Some(nx), Some(ny), Some(nvx), Some(nvy)) = (
                presence_sync::extract_json_number_field(&json, "nx"),
                presence_sync::extract_json_number_field(&json, "ny"),
                presence_sync::extract_json_number_field(&json, "nvx"),
                presence_sync::extract_json_number_field(&json, "nvy"),
            ) {
                world.apply_remote_throw(target_primary, nx as f32, ny as f32, nvx as f32, nvy as f32);
            }
        }
        "tap_peer" => {
            world.apply_remote_tap_peer();
        }
        _ => {}
    }
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetBuildGrabJson(
    env: JNIEnv,
    _class: JClass,
    target_peer: jboolean,
    px: jfloat,
    py: jfloat,
    vw: jfloat,
    top_inset: jfloat,
    floor_y: jfloat,
) -> jstring {
    let packet = presence_sync::try_build_grab_packet(target_peer != 0, px, py, vw, top_inset, floor_y);
    new_jstring_or_null(&env, packet)
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetBuildThrowJson(
    env: JNIEnv,
    _class: JClass,
    target_peer: jboolean,
    px: jfloat,
    py: jfloat,
    vx: jfloat,
    vy: jfloat,
    vw: jfloat,
    top_inset: jfloat,
    floor_y: jfloat,
) -> jstring {
    let packet = presence_sync::build_throw_packet(target_peer != 0, px, py, vx, vy, vw, top_inset, floor_y);
    new_jstring_or_null(&env, Some(packet))
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetApplyRemoteBinary(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    frame_bytes: JByteArray,
) {
    if frame_bytes.is_null() {
        return;
    }
    let Ok(raw) = env.convert_byte_array(&frame_bytes) else {
        return;
    };
    let Some(decoded) = presence_sync::decode_pet_binary_frame(&raw) else {
        return;
    };
    let Some(entry) = worlds().get(&handle) else {
        return;
    };
    let Ok(mut world) = entry.lock() else {
        return;
    };
    match decoded.op {
        presence_sync::PET_OP_GRAB => {
            world.apply_remote_grab(decoded.target_primary, decoded.nx, decoded.ny);
        }
        presence_sync::PET_OP_THROW | presence_sync::PET_OP_RELEASE => {
            world.apply_remote_throw(
                decoded.target_primary,
                decoded.nx,
                decoded.ny,
                decoded.nvx,
                decoded.nvy,
            );
        }
        presence_sync::PET_OP_TAP_PEER => {
            world.apply_remote_tap_peer();
        }
        _ => {}
    }
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetBuildGrabBinary(
    env: JNIEnv,
    _class: JClass,
    target_peer: jboolean,
    px: jfloat,
    py: jfloat,
    vw: jfloat,
    top_inset: jfloat,
    floor_y: jfloat,
) -> jbyteArray {
    let Some(frame) =
        presence_sync::try_build_grab_binary(target_peer != 0, px, py, vw, top_inset, floor_y)
    else {
        return std::ptr::null_mut();
    };
    env.byte_array_from_slice(&frame)
        .map(|a| a.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetBuildThrowBinary(
    env: JNIEnv,
    _class: JClass,
    target_peer: jboolean,
    px: jfloat,
    py: jfloat,
    vx: jfloat,
    vy: jfloat,
    vw: jfloat,
    top_inset: jfloat,
    floor_y: jfloat,
) -> jbyteArray {
    let frame = presence_sync::build_throw_binary(
        target_peer != 0,
        px,
        py,
        vx,
        vy,
        vw,
        top_inset,
        floor_y,
    );
    env.byte_array_from_slice(&frame)
        .map(|a| a.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetBuildTapBinary(
    env: JNIEnv,
    _class: JClass,
) -> jbyteArray {
    let frame = presence_sync::build_tap_peer_binary();
    env.byte_array_from_slice(&frame)
        .map(|a| a.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePresenceBuildWsUrl(
    mut env: JNIEnv,
    _class: JClass,
    base_url: JString,
    uid_a: jlong,
    uid_b: jlong,
    token: JString,
) -> jstring {
    crate::net_core::ffi_guard("nativePresenceBuildWsUrl", std::ptr::null_mut(), || {
        let base = read_jstring(&mut env, &base_url);
        let tok = read_jstring(&mut env, &token);
        let url = presence_sync::build_pet_room_ws_url(&base, uid_a, uid_b, &tok);
        new_jstring_or_null(&env, url)
    })
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePresenceRegisterSession(
    mut env: JNIEnv,
    _class: JClass,
    base_url: JString,
    user_id: jlong,
    cached_token: JString,
) -> jstring {
    crate::net_core::ffi_guard("nativePresenceRegisterSession", std::ptr::null_mut(), || {
        let base = read_jstring(&mut env, &base_url);
        let cached = read_jstring(&mut env, &cached_token);
        let tok = presence_sync::register_session_token(&base, user_id, &cached);
        new_jstring_or_null(&env, tok)
    })
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePresenceHealthCheck(
    mut env: JNIEnv,
    _class: JClass,
    base_url: JString,
) -> jlong {
    crate::net_core::ffi_guard("nativePresenceHealthCheck", -1, || {
        let base = read_jstring(&mut env, &base_url);
        presence_sync::check_worker_health(&base)
    })
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativeBannerSyncIfChanged(
    mut env: JNIEnv,
    _class: JClass,
    base_url: JString,
    user_id: jlong,
    token: JString,
    banner_json: JString,
) -> jboolean {
    crate::net_core::ffi_guard("nativeBannerSyncIfChanged", JNI_FALSE, || {
        let base = read_jstring(&mut env, &base_url);
        let tok = read_jstring(&mut env, &token);
        let json = read_jstring(&mut env, &banner_json);
        if presence_sync::sync_banner_if_changed(&base, user_id, &tok, &json) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativeBannerUploadImage(
    mut env: JNIEnv,
    _class: JClass,
    base_url: JString,
    user_id: jlong,
    token: JString,
    grad1: JString,
    grad2: JString,
    image_bytes: JByteArray,
) -> jstring {
    crate::net_core::ffi_guard("nativeBannerUploadImage", std::ptr::null_mut(), || {
        if image_bytes.is_null() || !env.get_array_length(&image_bytes).is_ok_and(|n| {
            n > 0 && n as usize <= presence_sync::MAX_BANNER_IMAGE_BYTES
        }) {
            return std::ptr::null_mut();
        }
        let base = read_jstring(&mut env, &base_url);
        let tok = read_jstring(&mut env, &token);
        let g1 = read_jstring(&mut env, &grad1);
        let g2 = read_jstring(&mut env, &grad2);
        let Ok(bytes) = env.convert_byte_array(&image_bytes) else {
            return std::ptr::null_mut();
        };
        let ver = presence_sync::upload_banner_image(&base, user_id, &tok, &g1, &g2, &bytes);
        new_jstring_or_null(&env, ver)
    })
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativeBannerFetchImage(
    mut env: JNIEnv,
    _class: JClass,
    base_url: JString,
    user_id: jlong,
    version: JString,
) -> jbyteArray {
    crate::net_core::ffi_guard("nativeBannerFetchImage", std::ptr::null_mut(), || {
        let base = read_jstring(&mut env, &base_url);
        let ver = read_jstring(&mut env, &version);
        let Some(bytes) = presence_sync::download_banner_image(&base, user_id, &ver) else {
            return std::ptr::null_mut();
        };
        env.byte_array_from_slice(&bytes)
            .map(|a| a.into_raw())
            .unwrap_or(std::ptr::null_mut())
    })
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePresenceSyncDedup(
    mut env: JNIEnv,
    _class: JClass,
    base_url: JString,
    user_id: jlong,
    token: JString,
    dedup_key: JString,
    presence_json: JString,
) -> jboolean {
    crate::net_core::ffi_guard("nativePresenceSyncDedup", JNI_FALSE, || {
        let base = read_jstring(&mut env, &base_url);
        let tok = read_jstring(&mut env, &token);
        let dkey = read_jstring(&mut env, &dedup_key);
        let json = read_jstring(&mut env, &presence_json);
        if presence_sync::sync_presence_dedup(&base, user_id, &tok, &dkey, &json) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePresenceInvalidateSession(
    mut env: JNIEnv,
    _class: JClass,
    base_url: JString,
    user_id: jlong,
    stale_token: JString,
) {
    crate::net_core::ffi_guard("nativePresenceInvalidateSession", (), || {
        let base = read_jstring(&mut env, &base_url);
        let token = read_jstring(&mut env, &stale_token);
        presence_sync::invalidate_session_token(&base, user_id, &token);
    })
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativeProfileFetchCached(
    mut env: JNIEnv,
    _class: JClass,
    base_url: JString,
    user_id: jlong,
    force_refresh: jboolean,
) -> jstring {
    crate::net_core::ffi_guard("nativeProfileFetchCached", std::ptr::null_mut(), || {
        let base = read_jstring(&mut env, &base_url);
        let res = presence_sync::fetch_profile_cached(&base, user_id, force_refresh != 0);
        new_jstring_or_null(&env, res)
    })
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePresenceFetchBatch(
    mut env: JNIEnv,
    _class: JClass,
    base_url: JString,
    user_ids_json: JString,
) -> jstring {
    crate::net_core::ffi_guard("nativePresenceFetchBatch", std::ptr::null_mut(), || {
        let base = read_jstring(&mut env, &base_url);
        let ids = read_jstring(&mut env, &user_ids_json);
        new_jstring_or_null(&env, presence_sync::fetch_presence_batch(&base, &ids))
    })
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativeExtractBannerGradient(
    env: JNIEnv,
    _class: JClass,
    bitmap: JObject,
) -> jstring {
    #[cfg(target_os = "android")]
    {
        use crate::jni_image::{LockedBitmap, ANDROID_BITMAP_FORMAT_RGBA_8888};
        let mut grad = ("#2C6FB8".to_string(), "#163B66".to_string());
        if !bitmap.is_null() {
            if let Some(info) = unsafe { LockedBitmap::get_info(&env, &bitmap) } {
                if info.format == ANDROID_BITMAP_FORMAT_RGBA_8888 {
                    if let Some(locked) = unsafe { LockedBitmap::lock(&env, &bitmap, info) } {
                        if let Some(slice) = unsafe { locked.as_slice() } {
                            grad = profile_presence::extract_banner_gradient_from_rgba(slice, info.width, info.height);
                        }
                    }
                }
            }
        }
        return new_jstring_or_null(&env, Some(format!("{}|{}", grad.0, grad.1)));
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = (bitmap, profile_presence::compute_banner_fit_dimensions(1280, 540));
        new_jstring_or_null(&env, Some("#2C6FB8|#163B66".to_string()))
    }
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativeResizeBannerRgba(
    env: JNIEnv,
    _class: JClass,
    src_bitmap: JObject,
    dst_bitmap: JObject,
) -> jboolean {
    #[cfg(target_os = "android")]
    {
        use crate::jni_image::{LockedBitmap, ANDROID_BITMAP_FORMAT_RGBA_8888};
        if src_bitmap.is_null() || dst_bitmap.is_null() {
            return JNI_FALSE;
        }
        let Some(src_info) = (unsafe { LockedBitmap::get_info(&env, &src_bitmap) }) else {
            return JNI_FALSE;
        };
        let Some(dst_info) = (unsafe { LockedBitmap::get_info(&env, &dst_bitmap) }) else {
            return JNI_FALSE;
        };
        if src_info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
            || dst_info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
        {
            return JNI_FALSE;
        }
        let Some(src_locked) = (unsafe { LockedBitmap::lock(&env, &src_bitmap, src_info) }) else {
            return JNI_FALSE;
        };
        let Some(mut dst_locked) = (unsafe { LockedBitmap::lock(&env, &dst_bitmap, dst_info) }) else {
            return JNI_FALSE;
        };
        let Some(src_slice) = (unsafe { src_locked.as_slice() }) else {
            return JNI_FALSE;
        };
        let Some(dst_slice) = (unsafe { dst_locked.as_slice_mut() }) else {
            return JNI_FALSE;
        };
        let (dst_w, dst_h, resized) =
            profile_presence::resize_banner_rgba(src_slice, src_info.width, src_info.height);
        let expected_len = (dst_w as usize).saturating_mul(dst_h as usize).saturating_mul(4);
        if dst_info.width != dst_w || dst_info.height != dst_h || resized.len() < expected_len || dst_slice.len() < expected_len {
            return JNI_FALSE;
        }
        dst_slice[..expected_len].copy_from_slice(&resized[..expected_len]);
        return JNI_TRUE;
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = (env, src_bitmap, dst_bitmap);
        JNI_FALSE
    }
}
