use crate::pet_engine::{PetPaletteMode, PetWorldState, PlatformBubble};
use dashmap::DashMap;
use jni::objects::{JByteBuffer, JClass};
use jni::sys::{jboolean, jdouble, jfloat, jint, jlong};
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

/// Steps 2D platform physics & writes RLE pixel draw commands directly into caller-owned DirectByteBuffers:
/// - bubbles_buf: floats [left, top, right, bottom] * bubble_count
/// - out_rects_buf: floats [left, top, right, bottom] * MAX_RECTS (448+ recommended)
/// - out_colors_buf: ints [argb] * MAX_RECTS
/// - out_meta_buf: floats [hitLeft, hitTop, hitRight, hitBottom, shadowCx, shadowCy, shadowRx, shadowRy, shadowAlpha, animState]
#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetStep(
    env: JNIEnv,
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

    let Ok(r_ptr) = env.get_direct_buffer_address(&out_rects_buf) else {
        return 0;
    };
    let Ok(r_cap) = env.get_direct_buffer_capacity(&out_rects_buf) else {
        return 0;
    };
    let Ok(c_ptr) = env.get_direct_buffer_address(&out_colors_buf) else {
        return 0;
    };
    let Ok(c_cap) = env.get_direct_buffer_capacity(&out_colors_buf) else {
        return 0;
    };
    let Ok(m_ptr) = env.get_direct_buffer_address(&out_meta_buf) else {
        return 0;
    };
    let Ok(m_cap) = env.get_direct_buffer_capacity(&out_meta_buf) else {
        return 0;
    };

    let r_floats = r_cap / std::mem::size_of::<f32>();
    let c_ints = c_cap / std::mem::size_of::<i32>();
    let m_floats = m_cap / std::mem::size_of::<f32>();
    if r_ptr.is_null()
        || c_ptr.is_null()
        || m_ptr.is_null()
        || r_floats < 4
        || c_ints < 1
        || m_floats < 10
        || (r_ptr as usize) % std::mem::align_of::<f32>() != 0
        || (c_ptr as usize) % std::mem::align_of::<i32>() != 0
        || (m_ptr as usize) % std::mem::align_of::<f32>() != 0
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

    res.rect_count as jint
}
