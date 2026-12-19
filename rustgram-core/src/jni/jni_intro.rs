//! Pure-Rust + OpenGL ES 2.0 replacement for `TMessagesProj/jni/intro/IntroRenderer.c`
//! and `IntroRenderer.h` (~2,962 lines).
//!
//! Eliminates all 70+ unsafe mutable C globals and raw `malloc` leaks in favor of a
//! synchronized `IntroEngine` state container, stack/vec RAII geometry buffers,
//! lock-free PRNG, and direct `GLESv2` FFI calls.

#![allow(non_snake_case)]
#![cfg_attr(not(target_os = "android"), allow(dead_code, unused_unsafe))]

use std::f32::consts::PI;
#[cfg(target_os = "android")]
use std::sync::{Mutex, OnceLock};

#[cfg(target_os = "android")]
use jni::objects::JClass;
#[cfg(target_os = "android")]
use jni::sys::{jfloat, jint};
#[cfg(target_os = "android")]
use jni::JNIEnv;

#[cfg(target_os = "android")]
use std::ffi::{c_char, c_void};

#[cfg(target_os = "android")]
const GL_DEPTH_BUFFER_BIT: u32 = 0x0000_0100;
#[cfg(target_os = "android")]
const GL_COLOR_BUFFER_BIT: u32 = 0x0000_4000;
#[cfg(target_os = "android")]
const GL_FALSE: u8 = 0;
const GL_TRIANGLE_STRIP: u32 = 0x0005;
const GL_TRIANGLE_FAN: u32 = 0x0006;
#[cfg(target_os = "android")]
const GL_ONE: u32 = 1;
#[cfg(target_os = "android")]
const GL_SRC_ALPHA: u32 = 0x0302;
#[cfg(target_os = "android")]
const GL_ONE_MINUS_SRC_ALPHA: u32 = 0x0303;
#[cfg(target_os = "android")]
const GL_ARRAY_BUFFER: u32 = 0x8892;
const GL_STATIC_DRAW: u32 = 0x88E4;
const GL_DYNAMIC_DRAW: u32 = 0x88E8;
#[cfg(target_os = "android")]
const GL_TEXTURE_2D: u32 = 0x0DE1;
#[cfg(target_os = "android")]
const GL_BLEND: u32 = 0x0BE2;
#[cfg(target_os = "android")]
const GL_DEPTH_TEST: u32 = 0x0B71;
#[cfg(target_os = "android")]
const GL_FLOAT: u32 = 0x1406;
#[cfg(target_os = "android")]
const GL_FRAGMENT_SHADER: u32 = 0x8B30;
#[cfg(target_os = "android")]
const GL_VERTEX_SHADER: u32 = 0x8B31;
#[cfg(target_os = "android")]
const GL_LINK_STATUS: u32 = 0x8B82;
#[cfg(target_os = "android")]
const GL_LESS: u32 = 0x0201;
#[cfg(target_os = "android")]
const GL_GREATER: u32 = 0x0204;
#[cfg(target_os = "android")]
const GL_TEXTURE0: u32 = 0x84C0;
#[cfg(target_os = "android")]
const GL_COMPILE_STATUS: u32 = 0x8B81;

#[cfg(target_os = "android")]
extern "C" {
    fn glCreateShader(shader_type: u32) -> u32;
    fn glShaderSource(shader: u32, count: i32, string: *const *const c_char, length: *const i32);
    fn glCompileShader(shader: u32);
    fn glGetShaderiv(shader: u32, pname: u32, params: *mut i32);
    fn glCreateProgram() -> u32;
    fn glAttachShader(program: u32, shader: u32);
    fn glLinkProgram(program: u32);
    fn glGetProgramiv(program: u32, pname: u32, params: *mut i32);
    fn glGenBuffers(n: i32, buffers: *mut u32);
    fn glDeleteBuffers(n: i32, buffers: *const u32);
    fn glBindBuffer(target: u32, buffer: u32);
    fn glBufferData(target: u32, size: isize, data: *const c_void, usage: u32);
    fn glBufferSubData(target: u32, offset: isize, size: isize, data: *const c_void);
    fn glGetAttribLocation(program: u32, name: *const c_char) -> i32;
    fn glGetUniformLocation(program: u32, name: *const c_char) -> i32;
    fn glUseProgram(program: u32);
    fn glUniformMatrix4fv(location: i32, count: i32, transpose: u8, value: *const f32);
    fn glUniform4fv(location: i32, count: i32, value: *const f32);
    fn glUniform1f(location: i32, v0: f32);
    fn glUniform1i(location: i32, v0: i32);
    fn glVertexAttribPointer(
        index: u32,
        size: i32,
        kind: u32,
        normalized: u8,
        stride: i32,
        pointer: *const c_void,
    );
    fn glEnableVertexAttribArray(index: u32);
    fn glDrawArrays(mode: u32, first: i32, count: i32);
    fn glActiveTexture(texture: u32);
    fn glBindTexture(target: u32, texture: u32);
    fn glDisable(cap: u32);
    fn glEnable(cap: u32);
    fn glBlendFunc(sfactor: u32, dfactor: u32);
    fn glColorMask(r: u8, g: u8, b: u8, a: u8);
    fn glDepthMask(flag: u8);
    fn glDepthFunc(func: u32);
    fn glClearDepthf(d: f32);
    fn glClear(mask: u32);
    fn glClearColor(red: f32, green: f32, blue: f32, alpha: f32);
    fn glViewport(x: i32, y: i32, width: i32, height: i32);
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum TimingType {
    Default = 0,
    EaseIn = 1,
    EaseOut = 2,
    EaseInEaseOut = 3,
    Linear = 4,
    Sin = 5,
    EaseOutBounce = 6,
}

const TIMING_NUM: usize = 7;

#[derive(Clone, Copy, PartialEq, Eq)]
enum TextureProgramType {
    Normal,
    NormalOne,
    Red,
    Blue,
    LightRed,
    LightBlue,
}

type Mat4x4 = [[f32; 4]; 4];

#[repr(C)]
#[derive(Clone, Copy, Default)]
pub(crate) struct CPoint {
    x: f32,
    y: f32,
}

#[derive(Clone, Copy, Default)]
struct CSize {
    width: f32,
    height: f32,
}

#[derive(Clone, Copy, Default)]
struct Xyz {
    x: f32,
    y: f32,
    z: f32,
}

#[derive(Clone, Copy, Default)]
struct TextureProgram {
    program: u32,
    a_position_location: u32,
    a_texture_coordinates_location: u32,
    u_mvp_matrix_location: i32,
    u_texture_unit_location: i32,
    u_alpha_location: i32,
}

#[derive(Clone, Copy, Default)]
struct ColorProgram {
    program: u32,
    a_position_location: u32,
    u_mvp_matrix_location: i32,
    u_color_location: i32,
    u_alpha_location: i32,
}

#[derive(Clone, Copy, Default)]
struct VarParams {
    side_length: f32,
    start_angle: f32,
    end_angle: f32,
    angle: f32,
    size: CSize,
    radius: f32,
    width: f32,
}

#[derive(Clone, Copy, Default)]
struct ConstParams {
    datasize: usize,
    round_count: i32,
    triangle_mode: u32,
    is_star: i32,
}

#[derive(Clone, Copy)]
struct LayerParams {
    anchor: Xyz,
    position: Xyz,
    rotation: f32,
    scale: Xyz,
}

impl Default for LayerParams {
    fn default() -> Self {
        Self {
            anchor: Xyz::default(),
            position: Xyz::default(),
            rotation: 0.0,
            scale: Xyz {
                x: 1.0,
                y: 1.0,
                z: 1.0,
            },
        }
    }
}

#[derive(Clone, Copy)]
struct Params {
    anchor: Xyz,
    position: Xyz,
    rotation: f32,
    scale: Xyz,
    alpha: f32,
    var_params: VarParams,
    const_params: ConstParams,
    layer_params: LayerParams,
}

impl Default for Params {
    fn default() -> Self {
        Self {
            anchor: Xyz::default(),
            position: Xyz::default(),
            rotation: 0.0,
            scale: Xyz {
                x: 1.0,
                y: 1.0,
                z: 1.0,
            },
            alpha: 1.0,
            var_params: VarParams::default(),
            const_params: ConstParams::default(),
            layer_params: LayerParams::default(),
        }
    }
}

#[derive(Default)]
struct Shape {
    color: [f32; 4],
    data: Vec<CPoint>,
    buffer: u32,
    num_points: i32,
    params: Params,
}

#[derive(Default)]
struct TexturedShape {
    texture: u32,
    data: Vec<CPoint>,
    buffer: u32,
    num_points: i32,
    params: Params,
}

const STARS_COUNT: usize = 80;

pub(crate) struct IntroEngine {
    rng_state: u32,
    coeff_initialized: bool,
    coefficients_x: [[f32; 4]; TIMING_NUM],
    coefficients_y: [[f32; 4]; TIMING_NUM],

    scale_factor: f32,
    width: i32,
    height: i32,
    y_offset_absolute: i32,
    y_offset: f32,
    offset_y: f32,

    texture_program: TextureProgram,
    texture_program_one: TextureProgram,
    texture_program_red: TextureProgram,
    texture_program_blue: TextureProgram,
    texture_program_light_red: TextureProgram,
    texture_program_light_blue: TextureProgram,
    color_program: ColorProgram,

    ribbon_layer: LayerParams,
    private_layer: LayerParams,

    spiral: TexturedShape,
    mask1: Shape,
    cloud_extra_mask1: Shape,
    cloud_extra_mask2: Shape,
    cloud_extra_mask3: Shape,
    cloud_extra_mask4: Shape,
    surface_created: bool,

    cloud_cover: Shape,
    free_bg: Shape,
    fast_body: TexturedShape,
    fast_arrow_shadow: TexturedShape,
    fast_arrow: TexturedShape,
    free_knot1: TexturedShape,
    free_knot2: TexturedShape,
    free_knot3: TexturedShape,
    free_knot4: TexturedShape,

    powerful_bg: Shape,
    powerful_mask: TexturedShape,
    powerful_infinity: TexturedShape,
    powerful_infinity_white: TexturedShape,
    private_bg: Shape,
    telegram_sphere: TexturedShape,
    telegram_plane: TexturedShape,
    telegram_mask: TexturedShape,
    cloud_bg: Shape,

    star: TexturedShape,
    stars: [Params; STARS_COUNT],

    ribbon1: Shape,
    ribbon2: Shape,
    ribbon3: Shape,
    ribbon4: Shape,
    stars_matrix: Mat4x4,
    main_matrix: Mat4x4,
    ribbons_layer: Mat4x4,

    ic_bubble_dot: TexturedShape,
    ic_bubble: TexturedShape,
    ic_cam_lens: TexturedShape,
    ic_cam: TexturedShape,
    ic_pencil: TexturedShape,
    ic_pin: TexturedShape,
    ic_smile_eye: TexturedShape,
    ic_smile: TexturedShape,
    ic_videocam: TexturedShape,

    ic_bubble_dot_texture: u32,
    ic_bubble_texture: u32,
    ic_cam_lens_texture: u32,
    ic_cam_texture: u32,
    ic_pencil_texture: u32,
    ic_pin_texture: u32,
    ic_smile_eye_texture: u32,
    ic_smile_texture: u32,
    ic_videocam_texture: u32,

    telegram_sphere_texture: u32,
    telegram_plane_texture: u32,
    telegram_mask_texture: u32,
    fast_spiral_texture: u32,
    fast_body_texture: u32,
    fast_arrow_texture: u32,
    fast_arrow_shadow_texture: u32,
    free_knot_up_texture: u32,
    free_knot_down_texture: u32,
    powerful_mask_texture: u32,
    powerful_star_texture: u32,
    powerful_infinity_texture: u32,
    powerful_infinity_white_texture: u32,
    private_door_texture: u32,
    private_screw_texture: u32,
    private_keyhole_body_texture: u32,

    infinity: Shape,
    private_door: TexturedShape,
    private_screw: TexturedShape,
    private_keyhole_body: TexturedShape,
    private_stroke: Shape,
    start_button: Shape,

    r1: f32,
    r2: f32,
    ms0: f64,
    date: f32,
    date0: f32,
    duration_const: f32,
    direct: i32,
    current_page: i32,
    prev_page: i32,
    time: f32,
    ic_matrix: Mat4x4,
    ic_pin_layer: LayerParams,
    ic_cam_layer: LayerParams,
    ic_videocam_layer: LayerParams,
    ic_smile_layer: LayerParams,
    ic_bubble_layer: LayerParams,
    ic_pencil_layer: LayerParams,
    time_local: f32,

    knot_delays: [f32; 4],
    ribbon_length: f32,
    stars_far: i32,
    scroll_offset: f32,
    calculated_speedometer_sin: f32,
    ms0_anim: f32,
    fps_anim: i32,
    last_stars_update_fps: i32,
    count_anim_fps: i32,
    speedometer_scroll_offset: f32,
    free_scroll_offset: f32,
    private_scroll_offset: f32,

    anim_pencil_start_time: f32,
    anim_pencil_start_all_time: f32,
    anim_pencil_start_all_end_time: f32,
    anim_pencil_stage: i32,
    anim_bubble_dots_stage: i32,
    anim_bubble_dots_end_period: i32,
    anim_videocam_start_time: f32,
    anim_videocam_next_time: f32,
    anim_videocam_duration: f32,
    anim_videocam_angle: f32,
    anim_videocam_old_angle: f32,
    anim_cam_start_time: f32,
    anim_cam_next_time: f32,
    anim_cam_duration: f32,
    anim_cam_angle: f32,
    anim_cam_old_angle: f32,
    anim_cam_position: CPoint,
    anim_cam_old_position: CPoint,
    q_shot: i32,
    anim_camshot_start_time: f32,
    anim_camshot_duration: f32,
    anim_smile_start_time1: f32,
    anim_smile_start_time2: f32,
    anim_smile_blink_start_time: f32,
    anim_smile_blink_one: i32,
    anim_smile_stage: i32,
    scale: f32,
    anim_pin_start_time: f32,
    anim_pin_duration: f32,
    anim_pencil_period: i32,
    private_matrix: Mat4x4,
    cloud_scroll_offset: f32,
    background_color: [f32; 4],
}

impl Default for IntroEngine {
    fn default() -> Self {
        Self {
            rng_state: 0x1234_5679,
            coeff_initialized: false,
            coefficients_x: [[0.0; 4]; TIMING_NUM],
            coefficients_y: [[0.0; 4]; TIMING_NUM],
            scale_factor: 0.0,
            width: 0,
            height: 0,
            y_offset_absolute: 0,
            y_offset: 0.0,
            offset_y: 0.0,
            texture_program: TextureProgram::default(),
            texture_program_one: TextureProgram::default(),
            texture_program_red: TextureProgram::default(),
            texture_program_blue: TextureProgram::default(),
            texture_program_light_red: TextureProgram::default(),
            texture_program_light_blue: TextureProgram::default(),
            color_program: ColorProgram::default(),
            ribbon_layer: LayerParams::default(),
            private_layer: LayerParams::default(),
            spiral: TexturedShape::default(),
            mask1: Shape::default(),
            cloud_extra_mask1: Shape::default(),
            cloud_extra_mask2: Shape::default(),
            cloud_extra_mask3: Shape::default(),
            cloud_extra_mask4: Shape::default(),
            surface_created: false,
            cloud_cover: Shape::default(),
            free_bg: Shape::default(),
            fast_body: TexturedShape::default(),
            fast_arrow_shadow: TexturedShape::default(),
            fast_arrow: TexturedShape::default(),
            free_knot1: TexturedShape::default(),
            free_knot2: TexturedShape::default(),
            free_knot3: TexturedShape::default(),
            free_knot4: TexturedShape::default(),
            powerful_bg: Shape::default(),
            powerful_mask: TexturedShape::default(),
            powerful_infinity: TexturedShape::default(),
            powerful_infinity_white: TexturedShape::default(),
            private_bg: Shape::default(),
            telegram_sphere: TexturedShape::default(),
            telegram_plane: TexturedShape::default(),
            telegram_mask: TexturedShape::default(),
            cloud_bg: Shape::default(),
            star: TexturedShape::default(),
            stars: [Params::default(); STARS_COUNT],
            ribbon1: Shape::default(),
            ribbon2: Shape::default(),
            ribbon3: Shape::default(),
            ribbon4: Shape::default(),
            stars_matrix: [[0.0; 4]; 4],
            main_matrix: [[0.0; 4]; 4],
            ribbons_layer: [[0.0; 4]; 4],
            ic_bubble_dot: TexturedShape::default(),
            ic_bubble: TexturedShape::default(),
            ic_cam_lens: TexturedShape::default(),
            ic_cam: TexturedShape::default(),
            ic_pencil: TexturedShape::default(),
            ic_pin: TexturedShape::default(),
            ic_smile_eye: TexturedShape::default(),
            ic_smile: TexturedShape::default(),
            ic_videocam: TexturedShape::default(),
            ic_bubble_dot_texture: 0,
            ic_bubble_texture: 0,
            ic_cam_lens_texture: 0,
            ic_cam_texture: 0,
            ic_pencil_texture: 0,
            ic_pin_texture: 0,
            ic_smile_eye_texture: 0,
            ic_smile_texture: 0,
            ic_videocam_texture: 0,
            telegram_sphere_texture: 0,
            telegram_plane_texture: 0,
            telegram_mask_texture: 0,
            fast_spiral_texture: 0,
            fast_body_texture: 0,
            fast_arrow_texture: 0,
            fast_arrow_shadow_texture: 0,
            free_knot_up_texture: 0,
            free_knot_down_texture: 0,
            powerful_mask_texture: 0,
            powerful_star_texture: 0,
            powerful_infinity_texture: 0,
            powerful_infinity_white_texture: 0,
            private_door_texture: 0,
            private_screw_texture: 0,
            private_keyhole_body_texture: 0,
            infinity: Shape::default(),
            private_door: TexturedShape::default(),
            private_screw: TexturedShape::default(),
            private_keyhole_body: TexturedShape::default(),
            private_stroke: Shape::default(),
            start_button: Shape::default(),
            r1: 58.5,
            r2: 70.0,
            ms0: 0.0,
            date: 0.0,
            date0: 0.0,
            duration_const: 0.3,
            direct: 0,
            current_page: 0,
            prev_page: 0,
            time: 0.0,
            ic_matrix: [[0.0; 4]; 4],
            ic_pin_layer: LayerParams::default(),
            ic_cam_layer: LayerParams::default(),
            ic_videocam_layer: LayerParams::default(),
            ic_smile_layer: LayerParams::default(),
            ic_bubble_layer: LayerParams::default(),
            ic_pencil_layer: LayerParams::default(),
            time_local: 0.0,
            knot_delays: [0.0; 4],
            ribbon_length: 86.5,
            stars_far: 500,
            scroll_offset: 0.0,
            calculated_speedometer_sin: 0.0,
            ms0_anim: 0.0,
            fps_anim: 0,
            last_stars_update_fps: 0,
            count_anim_fps: 0,
            speedometer_scroll_offset: 0.0,
            free_scroll_offset: 0.0,
            private_scroll_offset: 0.0,
            anim_pencil_start_time: 0.0,
            anim_pencil_start_all_time: 0.0,
            anim_pencil_start_all_end_time: 0.0,
            anim_pencil_stage: 0,
            anim_bubble_dots_stage: 0,
            anim_bubble_dots_end_period: 0,
            anim_videocam_start_time: 0.0,
            anim_videocam_next_time: 0.0,
            anim_videocam_duration: 0.0,
            anim_videocam_angle: 0.0,
            anim_videocam_old_angle: 0.0,
            anim_cam_start_time: 0.0,
            anim_cam_next_time: 0.0,
            anim_cam_duration: 0.0,
            anim_cam_angle: 0.0,
            anim_cam_old_angle: 0.0,
            anim_cam_position: CPoint::default(),
            anim_cam_old_position: CPoint::default(),
            q_shot: 0,
            anim_camshot_start_time: 0.0,
            anim_camshot_duration: 0.0,
            anim_smile_start_time1: 0.0,
            anim_smile_start_time2: 0.0,
            anim_smile_blink_start_time: 0.0,
            anim_smile_blink_one: 0,
            anim_smile_stage: 0,
            scale: 0.0,
            anim_pin_start_time: 0.0,
            anim_pin_duration: 0.0,
            anim_pencil_period: 0,
            private_matrix: [[0.0; 4]; 4],
            cloud_scroll_offset: 0.0,
            background_color: [1.0, 1.0, 1.0, 1.0],
        }
    }
}

#[cfg(target_os = "android")]
fn engine_lock() -> &'static Mutex<IntroEngine> {
    static ENGINE: OnceLock<Mutex<IntroEngine>> = OnceLock::new();
    ENGINE.get_or_init(|| Mutex::new(IntroEngine::default()))
}

#[inline(always)]
fn cpoint(x: f32, y: f32) -> CPoint {
    CPoint { x, y }
}

#[inline(always)]
fn csize(width: f32, height: f32) -> CSize {
    CSize { width, height }
}

#[inline(always)]
fn xyz(x: f32, y: f32, z: f32) -> Xyz {
    Xyz { x, y, z }
}

#[inline(always)]
fn d2r(deg: f32) -> f32 {
    deg * PI / 180.0
}

#[inline(always)]
fn r2d(rad: f32) -> f32 {
    rad * 180.0 / PI
}

#[inline(always)]
fn vec2_norm(v: [f32; 2]) -> [f32; 2] {
    let len = (v[0] * v[0] + v[1] * v[1]).sqrt();
    if len == 0.0 {
        [0.0, 0.0]
    } else {
        [v[0] / len, v[1] / len]
    }
}

#[inline(always)]
fn mat4x4_identity() -> Mat4x4 {
    [
        [1.0, 0.0, 0.0, 0.0],
        [0.0, 1.0, 0.0, 0.0],
        [0.0, 0.0, 1.0, 0.0],
        [0.0, 0.0, 0.0, 1.0],
    ]
}

#[inline(always)]
fn mat4x4_scale_aniso(a: &Mat4x4, x: f32, y: f32, z: f32) -> Mat4x4 {
    let mut m = *a;
    for i in 0..4 {
        m[0][i] *= x;
        m[1][i] *= y;
        m[2][i] *= z;
    }
    m
}

#[inline(always)]
fn mat4x4_mul(a: &Mat4x4, b: &Mat4x4) -> Mat4x4 {
    let mut m = [[0.0f32; 4]; 4];
    for c in 0..4 {
        for r in 0..4 {
            let mut sum = 0.0;
            for k in 0..4 {
                sum += a[k][r] * b[c][k];
            }
            m[c][r] = sum;
        }
    }
    m
}

#[inline(always)]
fn mat4x4_mul_vec4(m: &Mat4x4, v: [f32; 4]) -> [f32; 4] {
    let mut r = [0.0f32; 4];
    for j in 0..4 {
        r[j] = m[0][j] * v[0] + m[1][j] * v[1] + m[2][j] * v[2] + m[3][j] * v[3];
    }
    r
}

#[inline(always)]
fn mat4x4_translate(x: f32, y: f32, z: f32) -> Mat4x4 {
    let mut t = mat4x4_identity();
    t[3][0] = x;
    t[3][1] = y;
    t[3][2] = z;
    t
}

#[inline(always)]
fn mat4x4_rotate_z2(m: &Mat4x4, angle: f32) -> Mat4x4 {
    let (s, c) = angle.sin_cos();
    let r = [
        [c, s, 0.0, 0.0],
        [-s, c, 0.0, 0.0],
        [0.0, 0.0, 1.0, 0.0],
        [0.0, 0.0, 0.0, 1.0],
    ];
    mat4x4_mul(m, &r)
}

#[inline(always)]
fn mat4x4_rotate_z(m: &mut Mat4x4, angle: f32) {
    *m = mat4x4_rotate_z2(m, angle);
}

#[inline(always)]
fn mat4x4_translate_in_place(m: &mut Mat4x4, x: f32, y: f32, z: f32) {
    for i in 0..4 {
        m[3][i] += m[0][i] * x + m[1][i] * y + m[2][i] * z;
    }
}

#[inline(always)]
fn mat4x4_translate_independed(m: &mut Mat4x4, x: f32, y: f32, z: f32) {
    let mut tr = mat4x4_identity();
    mat4x4_translate_in_place(&mut tr, x, y, z);
    *m = mat4x4_mul(&tr, m);
}

fn mat4x4_plain(width: i32, height: i32) -> Mat4x4 {
    let mut m = [[0.0f32; 4]; 4];
    m[0][0] = 1.0;
    m[1][1] = if height != 0 {
        width as f32 / height as f32
    } else {
        1.0
    };
    m[2][2] = 1.0;
    m[3][3] = width as f32 / 2.0;
    m
}

fn mat4x4_stars(width: i32, height: i32, y_offset_absolute: i32, scale_factor: f32) -> Mat4x4 {
    let mut m = [[0.0f32; 4]; 4];
    if height >= width {
        let k = width as f32 / height.max(1) as f32;
        let q = 1.4f32;
        m[0][0] = 1.0 / q;
        m[1][1] = k / q;
        m[2][2] = 1.0;
        m[2][3] = -1.25;
        m[3][3] = width as f32 * k;
    } else {
        let k = height as f32 / width.max(1) as f32;
        let q = 2.0f32;
        m[0][0] = 1.0 / q;
        m[1][1] = if k != 0.0 { (1.0 / k) / q } else { 1.0 };
        m[2][2] = 1.0;
        m[2][3] = -1.25;
        m[3][3] = height as f32 * k;
    }
    let h = height.max(1) as f32;
    mat4x4_translate_independed(
        &mut m,
        0.0,
        -2.0 * y_offset_absolute as f32 / h + 4.0 * scale_factor / h,
        0.0,
    );
    m
}

fn gen_rounded_rectangle(out: &mut [CPoint], size: CSize, radius: f32, round_count: i32) {
    let mut offset = 0usize;
    out[offset] = cpoint(0.0, 0.0);
    offset += 1;
    let k = (PI / 2.0) / (round_count + 1) as f32;
    let mut n = 0;

    for i in (round_count + 2) * n..=round_count + 1 + (round_count + 1) * n {
        let a = i as f32 * k;
        out[offset] = cpoint(
            size.width / 2.0 - radius + a.cos() * radius,
            size.height / 2.0 - radius + a.sin() * radius,
        );
        offset += 1;
    }
    n += 1;
    for i in (round_count + 1) * n..=round_count + 1 + (round_count + 1) * n {
        let a = i as f32 * k;
        out[offset] = cpoint(
            -size.width / 2.0 + radius + a.cos() * radius,
            size.height / 2.0 - radius + a.sin() * radius,
        );
        offset += 1;
    }
    n += 1;
    for i in (round_count + 1) * n..=round_count + 1 + (round_count + 1) * n {
        let a = i as f32 * k;
        out[offset] = cpoint(
            -size.width / 2.0 + radius + a.cos() * radius,
            -size.height / 2.0 + radius + a.sin() * radius,
        );
        offset += 1;
    }
    n += 1;
    for i in (round_count + 1) * n..=round_count + 1 + (round_count + 1) * n {
        let a = i as f32 * k;
        out[offset] = cpoint(
            size.width / 2.0 - radius + a.cos() * radius,
            -size.height / 2.0 + radius + a.sin() * radius,
        );
        offset += 1;
    }
    out[offset] = cpoint(size.width / 2.0, size.height / 2.0 - radius);
}

#[inline(always)]
fn square_point(angle: f32, radius: f32) -> CPoint {
    if angle <= PI / 2.0 * 0.5 || angle > PI / 2.0 * 3.5 {
        cpoint(radius, radius * angle.sin() / angle.cos())
    } else if angle <= PI / 2.0 * 1.5 {
        cpoint(radius * angle.cos() / angle.sin(), radius)
    } else if angle <= PI / 2.0 * 2.5 {
        cpoint(-radius, -radius * angle.sin() / angle.cos())
    } else {
        cpoint(-radius * angle.cos() / angle.sin(), -radius)
    }
}

#[inline(always)]
fn square_texture_point(p: CPoint, side_length: f32) -> CPoint {
    cpoint(
        -p.x / side_length * 0.5 + 0.5,
        -p.y / side_length * 0.5 + 0.5,
    )
}

fn gen_segmented_square(out: &mut [CPoint], side_length: f32, start_angle: f32, end_angle: f32) {
    let radius = side_length;
    let mut offset = 0usize;
    let da = d2r(-2.6 * 2.0);
    let p0 = cpoint(
        (start_angle + end_angle).sin() * 6.0,
        -(start_angle + end_angle).cos() * 6.0,
    );
    out[offset] = p0;
    offset += 1;
    out[offset] = square_texture_point(p0, side_length);
    offset += 1;

    let p1 = square_point(start_angle + da, radius);
    out[offset] = p1;
    offset += 1;
    out[offset] = square_texture_point(p1, side_length);
    offset += 1;

    let mut q = 0i32;
    let end_deg = r2d(start_angle + end_angle + da).floor() as i32;
    for i in (start_angle as i32)..end_deg {
        if (i + 45).rem_euclid(90) == 0 {
            let p = square_point(d2r(i as f32), radius);
            if offset + 1 < out.len() {
                out[offset] = p;
                offset += 1;
                out[offset] = square_texture_point(p, side_length);
                offset += 1;
            }
            q += 1;
        }
    }

    let p_last = square_point(start_angle + end_angle + da, radius);
    if offset + 1 < out.len() {
        out[offset] = p_last;
        offset += 1;
        out[offset] = square_texture_point(p_last, side_length);
        offset += 1;
    }
    for _ in 0..(4 - q).max(0) {
        if offset + 1 < out.len() {
            out[offset] = p_last;
            offset += 1;
            out[offset] = square_texture_point(p_last, side_length);
            offset += 1;
        }
    }
}

fn gen_rectangle(out: &mut [CPoint], size: CSize) {
    out[0] = cpoint(-size.width / 2.0, -size.height / 2.0);
    out[1] = cpoint(size.width / 2.0, -size.height / 2.0);
    out[2] = cpoint(-size.width / 2.0, size.height / 2.0);
    out[3] = cpoint(size.width / 2.0, size.height / 2.0);
}

#[inline(always)]
fn rectangle_texture_point(p: CPoint, size: CSize) -> CPoint {
    cpoint(
        1.0 - (-p.x / size.width + 0.5),
        p.y / size.height + 0.5,
    )
}

fn gen_textured_rectangle(out: &mut [CPoint], size: CSize) {
    let corners = [
        cpoint(-size.width / 2.0, -size.height / 2.0),
        cpoint(size.width / 2.0, -size.height / 2.0),
        cpoint(-size.width / 2.0, size.height / 2.0),
        cpoint(size.width / 2.0, size.height / 2.0),
    ];
    for (idx, p) in corners.into_iter().enumerate() {
        out[idx * 2] = p;
        out[idx * 2 + 1] = rectangle_texture_point(p, size);
    }
}

fn gen_ribbon(out: &mut [CPoint], length: f32) {
    out[0] = cpoint(-(length - 5.5).max(0.0), -5.5);
    out[1] = cpoint(0.0, -5.5);
    out[2] = cpoint(-length.max(0.0), 5.5);
    out[3] = cpoint(0.0, 5.5);
}

fn gen_circle(out: &mut [CPoint], radius: f32, vertex_count: i32) {
    out[0] = cpoint(0.0, 0.0);
    for i in 0..=vertex_count {
        let a = 2.0 * PI * (i as f32 / vertex_count as f32);
        out[i as usize + 1] = cpoint(radius * a.cos(), radius * a.sin());
    }
}

fn gen_infinity(out: &mut [CPoint], width: f32, angle: f32, segment_count: i32) {
    let path = [
        cpoint(53.0, 23.0),
        cpoint(49.0, 31.0),
        cpoint(39.0, 47.0),
        cpoint(22.0, 47.0),
        cpoint(6.0, 47.0),
        cpoint(0.0, 31.0),
        cpoint(0.0, 23.0),
        cpoint(0.0, 16.0),
        cpoint(5.0, 0.0),
        cpoint(23.0, 0.0),
        cpoint(39.0, 0.0),
        cpoint(48.0, 15.0),
        cpoint(52.0, 21.0),
    ];
    let mut offset = 0usize;
    let q = 4.0f32;
    let tstep = 1.0 / q;
    for seg in 0..=segment_count {
        let tt = (seg as f32 / segment_count as f32) * angle;
        let n = ((tt / tstep).floor() as usize).min(3);
        let a = path[3 * n];
        let p1 = path[1 + 3 * n];
        let p2 = path[2 + 3 * n];
        let b = path[3 + 3 * n];
        let t = (tt - tstep * n as f32) * q;
        let nt = 1.0 - t;

        let px = a.x * nt * nt * nt
            + 3.0 * p1.x * nt * nt * t
            + 3.0 * p2.x * nt * t * t
            + b.x * t * t * t;
        let py = a.y * nt * nt * nt
            + 3.0 * p1.y * nt * nt * t
            + 3.0 * p2.y * nt * t * t
            + b.y * t * t * t;

        let tx = -3.0 * a.x * nt * nt
            + 3.0 * p1.x * (1.0 - 4.0 * t + 3.0 * t * t)
            + 3.0 * p2.x * (2.0 * t - 3.0 * t * t)
            + 3.0 * b.x * t * t;
        let ty = -3.0 * a.y * nt * nt
            + 3.0 * p1.y * (1.0 - 4.0 * t + 3.0 * t * t)
            + 3.0 * p2.y * (2.0 * t - 3.0 * t * t)
            + 3.0 * b.y * t * t;

        let norm = vec2_norm([-ty, tx]);
        out[offset] = cpoint(px + norm[0] * (width / 2.0), py + norm[1] * (width / 2.0));
        offset += 1;
        out[offset] = cpoint(px - norm[0] * (width / 2.0), py - norm[1] * (width / 2.0));
        offset += 1;
    }
}

fn gen_rounded_rectangle_stroked(
    out: &mut [CPoint],
    size: CSize,
    radius: f32,
    stroke_width: f32,
    round_count: i32,
) {
    let mut offset = 0usize;
    let k = (PI / 2.0) / (round_count + 1) as f32;
    let inner_radius = radius - stroke_width;
    let mut n = 0;

    for i in (round_count + 2) * n..=round_count + 1 + (round_count + 1) * n {
        let a = i as f32 * k;
        out[offset] = cpoint(
            size.width / 2.0 - radius + a.cos() * radius,
            size.height / 2.0 - radius + a.sin() * radius,
        );
        offset += 1;
        out[offset] = cpoint(
            size.width / 2.0 - radius + a.cos() * inner_radius,
            size.height / 2.0 - radius + a.sin() * inner_radius,
        );
        offset += 1;
    }
    n += 1;
    for i in (round_count + 1) * n..=round_count + 1 + (round_count + 1) * n {
        let a = i as f32 * k;
        out[offset] = cpoint(
            -size.width / 2.0 + radius + a.cos() * radius,
            size.height / 2.0 - radius + a.sin() * radius,
        );
        offset += 1;
        out[offset] = cpoint(
            -size.width / 2.0 + radius + a.cos() * inner_radius,
            size.height / 2.0 - radius + a.sin() * inner_radius,
        );
        offset += 1;
    }
    n += 1;
    for i in (round_count + 1) * n..=round_count + 1 + (round_count + 1) * n {
        let a = i as f32 * k;
        out[offset] = cpoint(
            -size.width / 2.0 + radius + a.cos() * radius,
            -size.height / 2.0 + radius + a.sin() * radius,
        );
        offset += 1;
        out[offset] = cpoint(
            -size.width / 2.0 + radius + a.cos() * inner_radius,
            -size.height / 2.0 + radius + a.sin() * inner_radius,
        );
        offset += 1;
    }
    n += 1;
    for i in (round_count + 1) * n..=round_count + 1 + (round_count + 1) * n {
        let a = i as f32 * k;
        out[offset] = cpoint(
            size.width / 2.0 - radius + a.cos() * radius,
            -size.height / 2.0 + radius + a.sin() * radius,
        );
        offset += 1;
        out[offset] = cpoint(
            size.width / 2.0 - radius + a.cos() * inner_radius,
            -size.height / 2.0 + radius + a.sin() * inner_radius,
        );
        offset += 1;
    }
    out[offset] = cpoint(size.width / 2.0, size.height / 2.0 - radius);
    offset += 1;
    out[offset] = cpoint(
        size.width / 2.0 - radius + inner_radius,
        size.height / 2.0 - radius,
    );
}

#[inline(always)]
fn eval_cubic(t: f32, c: &[f32; 4]) -> f32 {
    c[0] + t * c[1] + t * t * c[2] + t * t * t * c[3]
}

#[inline(always)]
fn eval_cubic_deriv(t: f32, c: &[f32; 4]) -> f32 {
    c[1] + 2.0 * t * c[2] + 3.0 * t * t * c[3]
}

#[cfg(target_os = "android")]
unsafe fn compile_shader(shader_type: u32, source: &str) -> u32 {
    let shader = glCreateShader(shader_type);
    let ptr = source.as_ptr() as *const c_char;
    let len = source.len() as i32;
    let mut compile_status = 0i32;
    glShaderSource(shader, 1, &ptr, &len);
    glCompileShader(shader);
    glGetShaderiv(shader, GL_COMPILE_STATUS, &mut compile_status);
    shader
}

#[cfg(target_os = "android")]
unsafe fn build_program(vshader: &str, fshader: &str) -> u32 {
    let vs = compile_shader(GL_VERTEX_SHADER, vshader);
    let fs = compile_shader(GL_FRAGMENT_SHADER, fshader);
    let prog = glCreateProgram();
    let mut status = 0i32;
    glAttachShader(prog, vs);
    glAttachShader(prog, fs);
    glLinkProgram(prog);
    glGetProgramiv(prog, GL_LINK_STATUS, &mut status);
    prog
}

#[cfg(target_os = "android")]
unsafe fn get_texture_program(program: u32) -> TextureProgram {
    TextureProgram {
        program,
        a_position_location: glGetAttribLocation(program, c"a_Position".as_ptr()) as u32,
        a_texture_coordinates_location: glGetAttribLocation(
            program,
            c"a_TextureCoordinates".as_ptr(),
        ) as u32,
        u_mvp_matrix_location: glGetUniformLocation(program, c"u_MvpMatrix".as_ptr()),
        u_texture_unit_location: glGetUniformLocation(program, c"u_TextureUnit".as_ptr()),
        u_alpha_location: glGetUniformLocation(program, c"u_Alpha".as_ptr()),
    }
}

#[cfg(target_os = "android")]
unsafe fn get_color_program(program: u32) -> ColorProgram {
    ColorProgram {
        program,
        a_position_location: glGetAttribLocation(program, c"a_Position".as_ptr()) as u32,
        u_mvp_matrix_location: glGetUniformLocation(program, c"u_MvpMatrix".as_ptr()),
        u_color_location: glGetUniformLocation(program, c"u_Color".as_ptr()),
        u_alpha_location: glGetUniformLocation(program, c"u_Alpha".as_ptr()),
    }
}

#[cfg(target_os = "android")]
unsafe fn create_vbo(data: &[CPoint], datasize: usize, usage: u32) -> u32 {
    let mut vbo = 0u32;
    glGenBuffers(1, &mut vbo);
    glBindBuffer(GL_ARRAY_BUFFER, vbo);
    glBufferData(
        GL_ARRAY_BUFFER,
        datasize as isize,
        data.as_ptr() as *const c_void,
        usage,
    );
    glBindBuffer(GL_ARRAY_BUFFER, 0);
    vbo
}

#[cfg(target_os = "android")]
unsafe fn delete_vbo(vbo: u32) {
    if vbo != 0 {
        glDeleteBuffers(1, &vbo);
    }
}

#[cfg(not(target_os = "android"))]
fn create_vbo(_data: &[CPoint], _datasize: usize, _usage: u32) -> u32 {
    0
}

#[cfg(not(target_os = "android"))]
fn delete_vbo(_vbo: u32) {}

impl IntroEngine {
    fn next_rand_unit(&mut self) -> f64 {
        self.rng_state ^= self.rng_state << 13;
        self.rng_state ^= self.rng_state >> 17;
        self.rng_state ^= self.rng_state << 5;
        (self.rng_state as f64) / (u32::MAX as f64)
    }

    fn frand(&mut self, from: f32, to: f32) -> f32 {
        (self.next_rand_unit() * (to - from) as f64 + from as f64) as f32
    }

    fn irand(&mut self, from: i32, to: i32) -> i32 {
        (self.next_rand_unit() * (to - from + 1) as f64 + from as f64) as i32
    }

    fn signrand(&mut self) -> i32 {
        self.irand(0, 1) * 2 - 1
    }

    fn timing(&mut self, x: f32, kind: TimingType) -> f32 {
        if !self.coeff_initialized {
            self.coeff_initialized = true;
            let mut c = [[0.0f32; 4]; TIMING_NUM];
            c[TimingType::Default as usize] = [0.25, 0.1, 0.25, 1.0];
            c[TimingType::EaseInEaseOut as usize] = [0.42, 0.0, 0.58, 1.0];
            c[TimingType::EaseIn as usize] = [0.42, 0.0, 1.0, 1.0];
            c[TimingType::EaseOut as usize] = [0.0, 0.0, 0.58, 1.0];
            c[TimingType::EaseOutBounce as usize] = [0.0, 0.0, 0.0, 1.25];
            c[TimingType::Linear as usize] = [0.0, 0.0, 1.0, 1.0];

            for i in 0..TIMING_NUM {
                let c1x = c[i][0];
                let c1y = c[i][1];
                let c2x = c[i][2];
                let c2y = c[i][3];
                self.coefficients_x[i][0] = 0.0;
                self.coefficients_x[i][1] = 3.0 * c1x;
                self.coefficients_x[i][2] = -6.0 * c1x + 3.0 * c2x;
                self.coefficients_x[i][3] = 3.0 * c1x - 3.0 * c2x + 1.0;
                self.coefficients_y[i][0] = 0.0;
                self.coefficients_y[i][1] = 3.0 * c1y;
                self.coefficients_y[i][2] = -6.0 * c1y + 3.0 * c2y;
                self.coefficients_y[i][3] = 3.0 * c1y - 3.0 * c2y + 1.0;
            }
        }
        if x == 0.0 || x == 1.0 {
            return x;
        }
        let cx = &self.coefficients_x[kind as usize];
        let mut t = x;
        for _ in 0..10 {
            let err = eval_cubic(t, cx) - x;
            let d = eval_cubic_deriv(t, cx);
            if d.abs() > 1e-7 {
                t -= err / d;
            }
        }
        eval_cubic(t, &self.coefficients_y[kind as usize])
    }

    fn t(&mut self, start_val: f32, end_val: f32, start_t: f32, dur: f32, kind: TimingType) -> f32 {
        if self.time > start_t + dur {
            return end_val;
        }
        let norm = (dur + start_t).min((self.time - start_t).max(0.0)) / dur;
        if kind == TimingType::Linear {
            start_val + (end_val - start_val) * norm
        } else {
            let factor = self.timing(norm, kind);
            start_val + (end_val - start_val) * factor
        }
    }

    fn t_reversed(
        &mut self,
        end_val: f32,
        start_val: f32,
        start_t: f32,
        dur: f32,
        kind: TimingType,
    ) -> f32 {
        self.t(start_val, end_val, start_t, dur, kind)
    }

    fn t_local(
        &mut self,
        start_val: f32,
        end_val: f32,
        start_t: f32,
        dur: f32,
        kind: TimingType,
    ) -> f32 {
        if kind == TimingType::Sin {
            let a = (((self.time_local - start_t) / dur * PI).max(0.0)).min(PI);
            return start_val + (end_val - start_val) * a.sin();
        }
        if self.time_local > start_t + dur {
            return end_val;
        }
        let norm = (dur + start_t).min((self.time_local - start_t).max(0.0)) / dur;
        if kind == TimingType::Linear {
            start_val + (end_val - start_val) * norm
        } else {
            let factor = self.timing(norm, kind);
            start_val + (end_val - start_val) * factor
        }
    }

    fn mvp_matrix(&self, params: &Params, vp: &Mat4x4) -> Mat4x4 {
        let mut model = mat4x4_translate(-params.anchor.x, -params.anchor.y, params.anchor.z);
        let scaled = mat4x4_scale_aniso(&mat4x4_identity(), params.scale.x, -params.scale.y, params.scale.z);
        model = mat4x4_mul(&scaled, &model);
        let rotate = mat4x4_rotate_z2(&mat4x4_identity(), d2r(-params.rotation));
        model = mat4x4_mul(&rotate, &model);
        mat4x4_translate_independed(&mut model, params.position.x, -params.position.y, params.position.z);
        let mut out = mat4x4_mul(vp, &model);
        if vp[3][3] != 0.0 {
            mat4x4_translate_independed(&mut out, 0.0, -self.y_offset / vp[3][3], 0.0);
        }
        out
    }

    fn mat4x4_layer(&self, params: &LayerParams, s: f32, r: f32) -> Mat4x4 {
        let a = self.main_matrix[1][1];
        let sc = self.main_matrix[3][3];
        let mut model = mat4x4_translate(
            -params.anchor.x / sc,
            params.anchor.y / sc * a,
            params.anchor.z / sc,
        );
        let scaled = mat4x4_scale_aniso(&mat4x4_identity(), params.scale.x, params.scale.y, params.scale.z);
        model = mat4x4_mul(&scaled, &model);
        let rotate = mat4x4_rotate_z2(&mat4x4_identity(), -d2r(params.rotation));
        model = mat4x4_mul(&rotate, &model);
        mat4x4_translate_independed(
            &mut model,
            params.position.x / sc,
            -params.position.y / sc * a,
            params.position.z / sc,
        );
        let mut m = mat4x4_mul(&model, &self.main_matrix);
        if a != 0.0 {
            m[1][0] /= a;
        }
        m[0][1] *= a;

        let mut scale_m = mat4x4_scale_aniso(&mat4x4_identity(), s, s, s);
        mat4x4_rotate_z(&mut scale_m, r);
        if a != 0.0 {
            scale_m[1][0] /= a;
        }
        scale_m[0][1] *= a;
        mat4x4_mul(&scale_m, &m)
    }

    fn create_rounded_rectangle(
        size: CSize,
        radius: f32,
        round_count: i32,
        color: [f32; 4],
    ) -> Shape {
        let real_vertex_count = 4 * (2 + round_count) + 2;
        let mut params = Params::default();
        params.const_params.datasize = std::mem::size_of::<CPoint>() * (real_vertex_count as usize) * 2;
        params.const_params.round_count = round_count;
        params.const_params.triangle_mode = GL_TRIANGLE_FAN;
        params.var_params.size = size;
        params.var_params.radius = radius;
        let mut data = vec![CPoint::default(); (real_vertex_count as usize) * 2];
        gen_rounded_rectangle(&mut data, size, radius, round_count);
        let buffer = unsafe { create_vbo(&data, params.const_params.datasize, GL_DYNAMIC_DRAW) };
        Shape {
            color,
            data,
            buffer,
            num_points: real_vertex_count,
            params,
        }
    }

    fn create_segmented_square(
        side_length: f32,
        start_angle: f32,
        end_angle: f32,
        texture: u32,
    ) -> TexturedShape {
        let real_vertex_count = 7;
        let mut params = Params::default();
        params.const_params.datasize = std::mem::size_of::<CPoint>() * (real_vertex_count as usize) * 4;
        params.const_params.triangle_mode = GL_TRIANGLE_FAN;
        let mut data = vec![CPoint::default(); (real_vertex_count as usize) * 4];
        gen_segmented_square(&mut data, side_length, start_angle, end_angle);
        let buffer = unsafe { create_vbo(&data, params.const_params.datasize, GL_DYNAMIC_DRAW) };
        TexturedShape {
            texture,
            data,
            buffer,
            num_points: real_vertex_count,
            params,
        }
    }

    fn create_rectangle(size: CSize, color: [f32; 4]) -> Shape {
        let real_vertex_count = 4;
        let mut params = Params::default();
        params.const_params.datasize = std::mem::size_of::<CPoint>() * real_vertex_count as usize;
        params.const_params.triangle_mode = GL_TRIANGLE_STRIP;
        let mut data = vec![CPoint::default(); real_vertex_count as usize];
        gen_rectangle(&mut data, size);
        let buffer = unsafe { create_vbo(&data, params.const_params.datasize, GL_DYNAMIC_DRAW) };
        Shape {
            color,
            data,
            buffer,
            num_points: real_vertex_count,
            params,
        }
    }

    fn create_textured_rectangle(size: CSize, texture: u32) -> TexturedShape {
        let real_vertex_count = 4;
        let mut params = Params::default();
        params.const_params.datasize = std::mem::size_of::<CPoint>() * (real_vertex_count as usize) * 2;
        params.const_params.triangle_mode = GL_TRIANGLE_STRIP;
        let mut data = vec![CPoint::default(); (real_vertex_count as usize) * 2];
        gen_textured_rectangle(&mut data, size);
        let buffer = unsafe { create_vbo(&data, params.const_params.datasize, GL_STATIC_DRAW) };
        TexturedShape {
            texture,
            data,
            buffer,
            num_points: real_vertex_count,
            params,
        }
    }

    fn create_ribbon(length: f32, color: [f32; 4]) -> Shape {
        let real_vertex_count = 4;
        let mut params = Params::default();
        params.const_params.datasize = std::mem::size_of::<CPoint>() * real_vertex_count as usize;
        params.const_params.triangle_mode = GL_TRIANGLE_STRIP;
        params.var_params.side_length = length;
        let mut data = vec![CPoint::default(); real_vertex_count as usize];
        gen_ribbon(&mut data, length);
        let buffer = unsafe { create_vbo(&data, params.const_params.datasize, GL_DYNAMIC_DRAW) };
        Shape {
            color,
            data,
            buffer,
            num_points: real_vertex_count,
            params,
        }
    }

    fn create_circle(radius: f32, vertex_count: i32, color: [f32; 4]) -> Shape {
        let real_vertex_count = vertex_count + 2;
        let mut params = Params::default();
        params.const_params.datasize = std::mem::size_of::<CPoint>() * real_vertex_count as usize;
        params.const_params.triangle_mode = GL_TRIANGLE_FAN;
        params.const_params.round_count = vertex_count;
        let mut data = vec![CPoint::default(); real_vertex_count as usize];
        gen_circle(&mut data, radius, vertex_count);
        let buffer = unsafe { create_vbo(&data, params.const_params.datasize, GL_STATIC_DRAW) };
        Shape {
            color,
            data,
            buffer,
            num_points: real_vertex_count,
            params,
        }
    }

    fn create_infinity(width: f32, angle: f32, segment_count: i32, color: [f32; 4]) -> Shape {
        let real_vertex_count = (segment_count + 1) * 2;
        let mut params = Params::default();
        params.const_params.datasize = std::mem::size_of::<CPoint>() * real_vertex_count as usize;
        params.const_params.triangle_mode = GL_TRIANGLE_STRIP;
        params.const_params.round_count = segment_count;
        params.var_params.width = width;
        params.var_params.angle = angle;
        let mut data = vec![CPoint::default(); real_vertex_count as usize];
        gen_infinity(&mut data, width, angle, segment_count);
        let buffer = unsafe { create_vbo(&data, params.const_params.datasize, GL_DYNAMIC_DRAW) };
        Shape {
            color,
            data,
            buffer,
            num_points: real_vertex_count,
            params,
        }
    }

    fn create_rounded_rectangle_stroked(
        size: CSize,
        radius: f32,
        stroke_width: f32,
        round_count: i32,
        color: [f32; 4],
    ) -> Shape {
        let real_vertex_count = 4 * (2 + round_count) * 2 + 2;
        let mut params = Params::default();
        params.const_params.round_count = round_count;
        params.const_params.datasize = std::mem::size_of::<CPoint>() * (real_vertex_count as usize) * 2;
        params.var_params.size = size;
        params.var_params.radius = radius;
        params.var_params.width = stroke_width;
        params.const_params.triangle_mode = GL_TRIANGLE_STRIP;
        let mut data = vec![CPoint::default(); (real_vertex_count as usize) * 2];
        gen_rounded_rectangle_stroked(&mut data, size, radius, stroke_width, round_count);
        let buffer = unsafe { create_vbo(&data, params.const_params.datasize, GL_DYNAMIC_DRAW) };
        Shape {
            color,
            data,
            buffer,
            num_points: real_vertex_count,
            params,
        }
    }

    fn replace_shape(slot: &mut Shape, next: Shape) {
        let old_buf = slot.buffer;
        *slot = next;
        unsafe { delete_vbo(old_buf) };
    }

    fn replace_textured_shape(slot: &mut TexturedShape, next: TexturedShape) {
        let old_buf = slot.buffer;
        *slot = next;
        unsafe { delete_vbo(old_buf) };
    }

    #[cfg(target_os = "android")]
    unsafe fn draw_shape(&self, shape: &Shape, vp: &Mat4x4) {
        if shape.params.alpha > 0.0
            && shape.params.scale.x.abs() > 0.0
            && shape.params.scale.y.abs() > 0.0
            && shape.params.scale.z.abs() > 0.0
        {
            let mvp = self.mvp_matrix(&shape.params, vp);
            glUseProgram(self.color_program.program);
            glUniformMatrix4fv(
                self.color_program.u_mvp_matrix_location,
                1,
                GL_FALSE,
                mvp.as_ptr() as *const f32,
            );
            if shape.params.rotation == 10.0 {
                let col = [0.0f32, 1.0, 0.0, 1.0];
                glUniform4fv(self.color_program.u_color_location, 1, col.as_ptr());
            } else {
                glUniform4fv(self.color_program.u_color_location, 1, shape.color.as_ptr());
            }
            glUniform1f(self.color_program.u_alpha_location, shape.params.alpha);
            glVertexAttribPointer(
                self.color_program.a_position_location,
                2,
                GL_FLOAT,
                GL_FALSE,
                std::mem::size_of::<CPoint>() as i32,
                shape.data.as_ptr() as *const c_void,
            );
            glEnableVertexAttribArray(self.color_program.a_position_location);
            glDrawArrays(shape.params.const_params.triangle_mode, 0, shape.num_points);
        }
    }

    #[cfg(target_os = "android")]
    unsafe fn draw_textured_shape(
        &self,
        shape: &TexturedShape,
        vp: &Mat4x4,
        prog_type: TextureProgramType,
    ) {
        if shape.params.alpha > 0.0
            && shape.params.scale.x.abs() > 0.0
            && shape.params.scale.y.abs() > 0.0
            && shape.params.scale.z.abs() > 0.0
        {
            let mvp = self.mvp_matrix(&shape.params, vp);
            if shape.params.const_params.is_star == 1 {
                let pos = mat4x4_mul_vec4(&mvp, [0.0, 0.0, 0.0, 1.0]);
                if pos[3] != 0.0 {
                    let p_window_x = (pos[0] / pos[3]) * self.width as f32;
                    let p_window_y = -(pos[1] / pos[3]) * self.height as f32;
                    let d = 160.0f32;
                    let y2 = self.y_offset_absolute as f32 * 2.0;
                    if p_window_x.abs() > d || p_window_y > y2 + d || p_window_y < y2 - d {
                        return;
                    }
                }
            }

            let prog = match prog_type {
                TextureProgramType::Red => &self.texture_program_red,
                TextureProgramType::Blue => &self.texture_program_blue,
                TextureProgramType::LightRed => &self.texture_program_light_red,
                TextureProgramType::LightBlue => &self.texture_program_light_blue,
                TextureProgramType::NormalOne => &self.texture_program_one,
                TextureProgramType::Normal => &self.texture_program,
            };

            glUseProgram(prog.program);
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, shape.texture);
            glUniformMatrix4fv(
                prog.u_mvp_matrix_location,
                1,
                GL_FALSE,
                mvp.as_ptr() as *const f32,
            );
            glUniform1i(prog.u_texture_unit_location, 0);
            glUniform1f(prog.u_alpha_location, shape.params.alpha);

            glBindBuffer(GL_ARRAY_BUFFER, shape.buffer);
            glVertexAttribPointer(
                prog.a_position_location,
                2,
                GL_FLOAT,
                GL_FALSE,
                4 * std::mem::size_of::<f32>() as i32,
                std::ptr::null(),
            );
            glVertexAttribPointer(
                prog.a_texture_coordinates_location,
                2,
                GL_FLOAT,
                GL_FALSE,
                4 * std::mem::size_of::<f32>() as i32,
                (2 * std::mem::size_of::<f32>()) as *const c_void,
            );
            glEnableVertexAttribArray(prog.a_position_location);
            glEnableVertexAttribArray(prog.a_texture_coordinates_location);
            glDrawArrays(shape.params.const_params.triangle_mode, 0, shape.num_points);
            glBindBuffer(GL_ARRAY_BUFFER, 0);
        }
    }

    #[cfg(target_os = "android")]
    unsafe fn change_rounded_rectangle(shape: &mut Shape, size: CSize, radius: f32) {
        if shape.params.var_params.size.width != size.width
            || shape.params.var_params.size.height != size.height
            || shape.params.var_params.radius != radius
        {
            shape.params.var_params.size = size;
            shape.params.var_params.radius = radius;
            gen_rounded_rectangle(&mut shape.data, size, radius, shape.params.const_params.round_count);
            glBindBuffer(GL_ARRAY_BUFFER, shape.buffer);
            glBufferSubData(
                GL_ARRAY_BUFFER,
                0,
                shape.params.const_params.datasize as isize,
                shape.data.as_ptr() as *const c_void,
            );
            glBindBuffer(GL_ARRAY_BUFFER, 0);
        }
    }

    #[cfg(target_os = "android")]
    unsafe fn change_segmented_square(
        shape: &mut TexturedShape,
        side_length: f32,
        start_angle: f32,
        end_angle: f32,
    ) {
        if shape.params.var_params.side_length != side_length
            || shape.params.var_params.start_angle != start_angle
            || shape.params.var_params.end_angle != end_angle
        {
            shape.params.var_params.side_length = side_length;
            shape.params.var_params.start_angle = start_angle;
            shape.params.var_params.end_angle = end_angle;
            gen_segmented_square(&mut shape.data, side_length, start_angle, end_angle);
            glBindBuffer(GL_ARRAY_BUFFER, shape.buffer);
            glBufferSubData(
                GL_ARRAY_BUFFER,
                0,
                shape.params.const_params.datasize as isize,
                shape.data.as_ptr() as *const c_void,
            );
            glBindBuffer(GL_ARRAY_BUFFER, 0);
        }
    }

    #[cfg(target_os = "android")]
    unsafe fn change_ribbon(shape: &mut Shape, length: f32) {
        if shape.params.var_params.side_length != length {
            shape.params.var_params.side_length = length;
            gen_ribbon(&mut shape.data, length);
            glBindBuffer(GL_ARRAY_BUFFER, shape.buffer);
            glBufferSubData(
                GL_ARRAY_BUFFER,
                0,
                shape.params.const_params.datasize as isize,
                shape.data.as_ptr() as *const c_void,
            );
            glBindBuffer(GL_ARRAY_BUFFER, 0);
        }
    }

    #[cfg(target_os = "android")]
    unsafe fn change_infinity(shape: &mut Shape, angle: f32) {
        if shape.params.var_params.angle != angle {
            shape.params.var_params.angle = angle;
            gen_infinity(
                &mut shape.data,
                shape.params.var_params.width,
                angle,
                shape.params.const_params.round_count,
            );
            glBindBuffer(GL_ARRAY_BUFFER, shape.buffer);
            glBufferData(
                GL_ARRAY_BUFFER,
                shape.params.const_params.datasize as isize,
                shape.data.as_ptr() as *const c_void,
                GL_DYNAMIC_DRAW,
            );
            glBindBuffer(GL_ARRAY_BUFFER, 0);
        }
    }

    #[cfg(target_os = "android")]
    unsafe fn change_rounded_rectangle_stroked(shape: &mut Shape, size: CSize, radius: f32) {
        if shape.params.var_params.size.width != size.width
            || shape.params.var_params.size.height != size.height
            || shape.params.var_params.radius != radius
        {
            shape.params.var_params.size = size;
            shape.params.var_params.radius = radius;
            gen_rounded_rectangle_stroked(
                &mut shape.data,
                size,
                radius,
                shape.params.var_params.width,
                shape.params.const_params.round_count,
            );
            glBindBuffer(GL_ARRAY_BUFFER, shape.buffer);
            glBufferSubData(
                GL_ARRAY_BUFFER,
                0,
                shape.params.const_params.datasize as isize,
                shape.data.as_ptr() as *const c_void,
            );
            glBindBuffer(GL_ARRAY_BUFFER, 0);
        }
    }

    fn star_create_position(&mut self, far: f32) -> Xyz {
        self.stars_far = 1500;
        let x = self.signrand() as f32 * self.frand(100.0, 1000.0);
        let y = self.signrand() as f32 * self.frand(100.0, 1000.0);
        xyz(x, y, far)
    }

    fn star_initial_position(&mut self, rand_z: i32, forward: i32) -> Xyz {
        self.stars_far = 1500;
        let z = if forward == 1 {
            if rand_z == 0 {
                -(self.stars_far as f32)
            } else {
                self.frand(0.0, -(self.stars_far as f32))
            }
        } else {
            0.0
        };
        let x = self.signrand() as f32 * self.frand(100.0, 1000.0);
        let y = self.signrand() as f32 * self.frand(100.0, 1000.0);
        xyz(x, y, z)
    }

    #[cfg(target_os = "android")]
    unsafe fn draw_stars(&mut self) {
        let update = self.last_stars_update_fps != self.fps_anim;
        self.last_stars_update_fps = self.fps_anim;
        self.y_offset = 0.0;

        for idx in 0..STARS_COUNT {
            let stars_scroll_offset = self.scroll_offset.max(0.0) * 2.0;
            let transition_speed = if self.direct == 1 {
                let s = 5.0;
                s - self.t(0.0, s, 0.0, self.duration_const + 1.8, TimingType::Linear)
            } else {
                self.t(-4.0, 0.0, 0.0, self.duration_const + 1.0, TimingType::EaseOut)
            };
            let speed = stars_scroll_offset + transition_speed;
            if update {
                self.stars[idx].position.z += speed;
            }
            if self.stars[idx].position.z > 0.0 && speed > 0.0 {
                self.stars[idx].position = self.star_initial_position(0, 1);
            }
            if self.stars[idx].position.z < -1500.0 && speed < 0.0 {
                self.stars[idx].position = self.star_initial_position(0, 0);
            }

            let inc = self.scroll_offset * 100.0;
            self.stars[idx].position.z += inc;
            self.star.params.position = self.stars[idx].position;
            let s = 1.0 + (-self.stars[idx].position.z) / self.stars_far as f32 * 5.0;
            self.star.params.scale = xyz(s, s, 1.0);
            let mut alpha = (1.0 - (-self.stars[idx].position.z) / self.stars_far as f32) * 10.0;
            alpha = (alpha * alpha) / 10.0;
            self.star.params.alpha = alpha;

            self.draw_textured_shape(&self.star, &self.stars_matrix, TextureProgramType::Normal);
            self.stars[idx].position.z -= inc;
        }
        self.y_offset = self.offset_y;
    }

    fn bubble_dots_sinf(&self, a: f32) -> f32 {
        if a < PI * 2.0 * self.anim_bubble_dots_end_period as f32 {
            a.sin()
        } else {
            0.0
        }
    }

    fn reset_ic(&mut self) {
        self.anim_smile_start_time1 = self.time_local;
        self.anim_pencil_start_time = 0.0;
        self.anim_pencil_start_all_end_time = 0.0;
        self.anim_cam_next_time = self.time_local;
        self.anim_smile_stage = 0;
        self.anim_smile_blink_one = 0;
        self.anim_pencil_stage = 0;
        self.anim_bubble_dots_end_period = 4;
        self.anim_pencil_period = 1;
    }

    #[cfg(target_os = "android")]
    unsafe fn draw_ic(&mut self, kind: i32) {
        let (begin_time_k, common_delay, bounce, rotation, color_prog, light_color_prog) =
            if kind == 0 {
                self.cloud_scroll_offset = 0.0;
                (
                    2.0f32,
                    self.duration_const * 0.5,
                    1.0f32,
                    -d2r(self.free_scroll_offset),
                    TextureProgramType::Red,
                    TextureProgramType::LightRed,
                )
            } else {
                (
                    2.5f32,
                    0.0f32,
                    1.0f32,
                    0.0f32,
                    TextureProgramType::Blue,
                    TextureProgramType::LightBlue,
                )
            };
        let begin_y = 250.0f32;
        let ic_layer_alpha = if self.current_page == 1 && self.direct == 0 {
            self.t(1.0, 0.0, 0.0, self.duration_const * 0.25, TimingType::EaseOut)
        } else {
            1.0
        };

        self.ic_pin.params.alpha = ic_layer_alpha;
        self.ic_cam.params.alpha = ic_layer_alpha;
        self.ic_cam_lens.params.alpha = ic_layer_alpha;
        self.ic_smile.params.alpha = ic_layer_alpha;
        self.ic_smile_eye.params.alpha = ic_layer_alpha;
        self.ic_videocam.params.alpha = ic_layer_alpha;
        self.ic_bubble.params.alpha = ic_layer_alpha;
        self.ic_bubble_dot.params.alpha = ic_layer_alpha;
        self.ic_pencil.params.alpha = ic_layer_alpha;

        let (ic_pos, mut t_y) = if kind == 0 {
            let pos = cpoint(-106.0 / 2.0, 61.0 / 2.0);
            let ty = if self.current_page == 1 && self.direct == 0 {
                0.0
            } else {
                let base = self.t(
                    begin_y,
                    0.0,
                    common_delay + self.duration_const * 0.2 * begin_time_k,
                    self.duration_const,
                    TimingType::EaseOut,
                );
                let arg = (self.time - (common_delay + self.duration_const * 0.2 * begin_time_k)).max(0.0) * 50.0;
                let value = begin_y * 2.71f32.powf(-0.055 * arg * 2.0) * (0.08 * arg).cos() * 0.4;
                base - value * bounce
            };
            (pos, ty)
        } else {
            let pos = cpoint(-162.0 / 2.0 + 4.0, 26.0 / 2.0 + 20.0);
            let base = self.t(
                begin_y,
                0.0,
                common_delay + self.duration_const * 0.2 * begin_time_k,
                self.duration_const,
                TimingType::EaseOut,
            );
            let arg = (self.time - (common_delay + self.duration_const * 0.2 * begin_time_k)).max(0.0) * 50.0;
            let value = begin_y * 2.71f32.powf(-0.055 * arg * 2.0) * (0.08 * arg - PI / 8.0).cos() * 0.4;
            (pos, base - value * bounce)
        };

        if self.time_local > self.anim_pin_start_time
            && self.time_local > self.anim_pin_start_time + self.anim_pin_duration
        {
            let r1 = self.frand(10.0, 20.0);
            let r2 = self.frand(10.0, 20.0);
            self.anim_pin_start_time = self.time_local + self.duration_const * r1 * 2.0;
            self.anim_pin_duration = self.duration_const * r2 * 2.0;
        }
        self.ic_pin_layer.position = xyz(
            ic_pos.x + self.cloud_scroll_offset,
            ic_pos.y + t_y,
            0.0,
        );
        self.ic_matrix = self.mat4x4_layer(&self.ic_pin_layer, 1.0, rotation);
        self.draw_textured_shape(&self.ic_pin, &self.ic_matrix, color_prog);

        if kind == 1 {
            self.ic_videocam_layer.rotation = -30.0
                + self.t_local(
                    self.anim_videocam_old_angle,
                    self.anim_videocam_angle,
                    self.anim_videocam_start_time,
                    self.anim_videocam_duration,
                    TimingType::EaseOut,
                );
            t_y = self.t(
                begin_y,
                0.0,
                common_delay + self.duration_const * 0.45 * begin_time_k,
                self.duration_const,
                TimingType::EaseOut,
            );
            let arg = (self.time - (common_delay + self.duration_const * 0.45 * begin_time_k)).max(0.0) * 50.0;
            let value = begin_y * 2.71f32.powf(-0.055 * arg * 2.0) * (0.08 * arg).cos() * 0.4;
            t_y -= value * bounce;
            if t_y <= 1.0 && self.time_local > self.anim_videocam_next_time {
                let d1 = self.frand(1.0, 1.5);
                let r_dir = self.irand(-1, 1);
                let d2 = self.frand(5.0, 8.0);
                self.anim_videocam_duration = self.duration_const * d1 * 1.5;
                self.anim_videocam_old_angle = self.anim_videocam_angle;
                self.anim_videocam_angle = 15.0 * r_dir as f32;
                self.anim_videocam_start_time = self.time_local;
                self.anim_videocam_next_time = self.time_local + 1_000_000.0 + self.duration_const * d2;
            }
            self.ic_videocam_layer.position = xyz(-68.0 / 2.0 + self.cloud_scroll_offset, 80.0 / 2.0 + t_y, 0.0);
            self.ic_matrix = self.mat4x4_layer(&self.ic_videocam_layer, 1.0, rotation);
            self.draw_textured_shape(&self.ic_videocam, &self.ic_matrix, color_prog);
        }

        let (cam_pos, cam_ty) = if kind == 0 {
            let pos = cpoint(107.0 / 2.0, 78.0 / 2.0);
            let ty = if self.current_page == 1 && self.direct == 0 {
                0.0
            } else {
                let base = self.t(
                    begin_y,
                    0.0,
                    common_delay + self.duration_const * 0.3 * begin_time_k,
                    self.duration_const,
                    TimingType::EaseOut,
                );
                let arg = (self.time - (common_delay + self.duration_const * 0.3 * begin_time_k)).max(0.0) * 50.0;
                let value = begin_y * 2.71f32.powf(-0.055 * arg * 2.0) * (0.08 * arg).cos() * 0.4;
                base - value * bounce
            };
            (pos, ty)
        } else {
            let pos = cpoint(-28.0 / 2.0, -20.0 / 2.0 + 2.0);
            let base = self.t(
                begin_y,
                0.0,
                common_delay + self.duration_const * 0.15 * begin_time_k,
                self.duration_const,
                TimingType::EaseOut,
            );
            let arg = (self.time - (common_delay + self.duration_const * 0.15 * begin_time_k)).max(0.0) * 50.0;
            let value = begin_y * 2.71f32.powf(-0.055 * arg * 2.0) * (0.08 * arg).cos() * 0.4;
            (pos, base - value * bounce)
        };

        if cam_ty <= 1.0 && self.time_local > self.anim_cam_next_time {
            let dur_f = self.frand(1.0, 1.5);
            self.anim_cam_duration = self.duration_const * dur_f;
            self.anim_cam_old_angle = self.anim_cam_angle;
            self.anim_cam_old_position = self.anim_cam_position;
            self.anim_cam_start_time = self.time_local;
            self.anim_cam_next_time = self.time_local + 10_000_000.0;
            let r = self.irand(0, 1);
            if r == 0 {
                self.anim_cam_position = cpoint(-4.0, 0.0);
                self.anim_cam_angle = self.signrand() as f32 * 10.0;
            } else {
                self.anim_cam_position = cpoint(4.0, -5.0);
                self.anim_cam_angle = self.signrand() as f32 * 10.0;
            }
            self.q_shot = self.irand(1, 2);
            self.anim_camshot_start_time = self.time_local + self.duration_const * 0.5;
            self.anim_camshot_duration = self.duration_const * 0.4;
        }

        self.ic_cam_layer.rotation = 15.0
            + self.t_local(
                self.anim_cam_old_angle,
                self.anim_cam_angle,
                self.anim_cam_start_time,
                self.anim_cam_duration,
                TimingType::EaseOut,
            );
        self.ic_cam_layer.position = xyz(cam_pos.x + self.cloud_scroll_offset, cam_pos.y + cam_ty, 0.0);
        self.ic_matrix = self.mat4x4_layer(&self.ic_cam_layer, 1.0, rotation);
        self.draw_textured_shape(&self.ic_cam, &self.ic_matrix, color_prog);

        let mut lens_scale = 1.0f32;
        if self.q_shot >= 0 && self.time_local > self.anim_camshot_start_time {
            lens_scale = self.t_local(
                1.0,
                0.0,
                self.anim_camshot_start_time,
                self.anim_camshot_duration,
                TimingType::Sin,
            );
            if self.time_local > self.anim_camshot_start_time + self.anim_camshot_duration {
                self.q_shot -= 1;
                self.anim_camshot_start_time = self.time_local + self.anim_camshot_duration;
            }
        }
        self.ic_cam_lens.params.scale = xyz(lens_scale, lens_scale, 1.0);
        self.ic_cam_lens.params.position = xyz(0.0, 1.7, 0.0);
        self.draw_textured_shape(&self.ic_cam_lens, &self.ic_matrix, color_prog);

        let (smile_pos, smile_ty) = if kind == 0 {
            let pos = cpoint(70.0 / 2.0, -116.0 / 2.0);
            let ty = if self.current_page == 1 && self.direct == 0 {
                0.0
            } else {
                let base = self.t(begin_y, 0.0, common_delay, self.duration_const, TimingType::EaseOut);
                let arg = (self.time - common_delay).max(0.0) * 50.0;
                let value = begin_y * 2.71f32.powf(-0.055 * arg * 2.0) * (0.08 * arg).cos() * 0.4;
                base - value * bounce
            };
            (pos, ty)
        } else {
            let pos = cpoint(60.0 / 2.0, 50.0 / 2.0);
            let base = self.t(
                begin_y,
                0.0,
                common_delay + self.duration_const * 0.25 * begin_time_k,
                self.duration_const,
                TimingType::EaseOut,
            );
            let arg = (self.time - (common_delay + self.duration_const * 0.25 * begin_time_k)).max(0.0) * 50.0;
            let value = begin_y * 2.71f32.powf(-0.055 * arg * 2.0) * (0.08 * arg - PI / 8.0).cos() * 0.4;
            (pos, base - value * bounce)
        };

        let mut smile_laught = 0.0f32;
        let anim_smile_dur = self.duration_const * 2.0;
        if self.anim_smile_stage == 0 {
            smile_laught = self.t_local(0.0, 1.0, self.anim_smile_start_time1, anim_smile_dur, TimingType::Linear);
            if self.time_local > anim_smile_dur * 3.0 + self.anim_smile_start_time1 {
                self.anim_smile_stage = 1;
                self.anim_smile_start_time2 = self.time_local;
            }
        }
        if self.anim_smile_stage == 1 {
            smile_laught = self.t_local(1.0, 0.0, self.anim_smile_start_time2, anim_smile_dur, TimingType::Linear);
            if self.time_local > anim_smile_dur + self.anim_smile_start_time2 {
                smile_laught = 0.0;
                self.anim_smile_stage = 2;
                self.anim_smile_blink_one = 1;
                self.anim_smile_blink_start_time = self.time_local + self.duration_const;
            }
        }
        let smile_bob = if self.anim_smile_stage < 2 {
            (self.time_local * PI * 10.0).sin() * 1.5 * smile_laught
        } else {
            0.0
        };
        self.ic_smile_layer.position = xyz(
            smile_pos.x + self.cloud_scroll_offset,
            smile_bob + smile_pos.y + smile_ty,
            0.0,
        );
        self.ic_matrix = self.mat4x4_layer(&self.ic_smile_layer, 1.0, rotation);
        self.draw_textured_shape(&self.ic_smile, &self.ic_matrix, color_prog);

        if self.time_local > self.anim_smile_blink_start_time + 0.1 {
            let mut blink_pause = self.frand(3.0, 6.0);
            if self.irand(0, 3) == 0 && self.anim_smile_blink_one != 1 {
                blink_pause = 0.3;
            }
            self.anim_smile_blink_start_time = self.time_local + blink_pause;
            self.anim_smile_blink_one = 0;
        }

        let stop_time = 5.0f32;
        let eye_scale = self.t_local(1.0, 0.0, self.anim_smile_blink_start_time, 0.1, TimingType::Sin);
        self.ic_smile_eye.params.scale = if self.time > stop_time {
            xyz(1.0, 1.0, 1.0)
        } else {
            xyz(1.0, eye_scale, 1.0)
        };
        self.ic_smile_eye.params.position = xyz(-7.0, -4.5, 0.0);
        self.draw_textured_shape(&self.ic_smile_eye, &self.ic_matrix, color_prog);

        if self.anim_smile_blink_one == 1 || self.time > stop_time {
            self.ic_smile_eye.params.scale = xyz(1.0, 1.0, 1.0);
        }
        self.ic_smile_eye.params.position = xyz(7.0, -4.5, 0.0);
        self.draw_textured_shape(&self.ic_smile_eye, &self.ic_matrix, color_prog);

        let (bubble_pos, bubble_ty) = if kind == 0 {
            let pos = cpoint(-60.0 / 2.0, 110.0 / 2.0);
            let ty = if self.current_page == 1 && self.direct == 0 {
                0.0
            } else {
                let base = self.t(
                    begin_y,
                    0.0,
                    common_delay + self.duration_const * 0.45 * begin_time_k,
                    self.duration_const,
                    TimingType::EaseOut,
                );
                let arg = (self.time - (common_delay + self.duration_const * 0.45 * begin_time_k)).max(0.0) * 50.0;
                let value = begin_y * 2.71f32.powf(-0.055 * arg * 2.0) * (0.08 * arg).cos() * 0.4;
                base - value * bounce
            };
            (pos, ty)
        } else {
            let pos = cpoint(72.0 / 2.0, -74.0 / 2.0);
            let base = self.t(begin_y, 0.0, common_delay, self.duration_const, TimingType::EaseOut);
            let arg = (self.time - common_delay).max(0.0) * 50.0;
            let value = begin_y * 2.71f32.powf(-0.055 * arg * 2.0) * (0.08 * arg).cos() * 0.4;
            (pos, base - value * bounce)
        };
        self.ic_bubble_layer.position = xyz(bubble_pos.x + self.cloud_scroll_offset, bubble_pos.y + bubble_ty, 0.0);
        self.ic_matrix = self.mat4x4_layer(&self.ic_bubble_layer, 1.0, rotation);
        self.draw_textured_shape(&self.ic_bubble, &self.ic_matrix, color_prog);

        let s1 = 0.7 + 0.2 * self.bubble_dots_sinf(self.time * 10.0);
        self.ic_bubble_dot.params.scale = xyz(s1, s1, s1);
        self.ic_bubble_dot.params.position = xyz(-80.5, -9.0 / 2.0, 0.0);
        self.draw_textured_shape(&self.ic_bubble_dot, &self.ic_matrix, light_color_prog);

        let mut s2 = 0.7 + 0.2 * self.bubble_dots_sinf(-PI * 2.0 / 3.0 + self.time * 10.0);
        if self.anim_bubble_dots_stage == 0 {
            s2 = s2.max(0.7);
        }
        self.ic_bubble_dot.params.scale = xyz(s2, s2, s2);
        self.ic_bubble_dot.params.position = xyz(0.0, -9.0 / 2.0, 0.0);
        self.draw_textured_shape(&self.ic_bubble_dot, &self.ic_matrix, light_color_prog);

        let mut s3 = 0.7 + 0.2 * self.bubble_dots_sinf(-PI * 2.0 / 3.0 * 2.0 + self.time * 10.0);
        if self.anim_bubble_dots_stage == 0 {
            s3 = s3.max(0.7);
        }
        self.ic_bubble_dot.params.scale = xyz(s3, s3, s3);
        self.ic_bubble_dot.params.position = xyz(80.5, -9.0 / 2.0, 0.0);
        self.draw_textured_shape(&self.ic_bubble_dot, &self.ic_matrix, light_color_prog);

        let (pencil_pos, pencil_ty) = if kind == 0 {
            let pos = cpoint(-88.0 / 2.0 - 15.0, -100.0 / 2.0 + 13.0);
            let ty = if self.current_page == 1 && self.direct == 0 {
                0.0
            } else {
                let base = self.t(
                    begin_y,
                    0.0,
                    common_delay + self.duration_const * 0.1 * begin_time_k,
                    self.duration_const,
                    TimingType::EaseOut,
                );
                let arg = (self.time - (common_delay + self.duration_const * 0.1 * begin_time_k)).max(0.0) * 50.0;
                let value = begin_y * 2.71f32.powf(-0.055 * arg * 2.0) * (0.08 * arg).cos() * 0.4;
                base - value * bounce
            };
            (pos, ty)
        } else {
            let pos = cpoint(152.0 / 2.0 - 17.0, 66.0 / 2.0 + 14.0);
            let base = self.t(
                begin_y,
                0.0,
                common_delay + self.duration_const * 0.35 * begin_time_k,
                self.duration_const,
                TimingType::EaseOut,
            );
            let arg = (self.time - (common_delay + self.duration_const * 0.35 * begin_time_k)).max(0.0) * 50.0;
            let value = begin_y * 2.71f32.powf(-0.055 * arg * 2.0) * (0.08 * arg).cos() * 0.4;
            (pos, base - value * bounce)
        };

        let mut pencil_x = 0.0f32;
        if self.anim_pencil_stage == 0 {
            self.ic_pencil_layer.rotation = self.t_local(
                0.0,
                -5.0,
                self.anim_pencil_start_all_time,
                self.duration_const * 0.5,
                TimingType::EaseOut,
            );
            pencil_x = self.t_local(0.0, 14.0, self.anim_pencil_start_time, 1.5 * 0.85, TimingType::Linear);
            if self.time_local > self.anim_pencil_start_time + 1.5 * 0.85 {
                self.anim_pencil_start_time = self.time_local;
                self.anim_pencil_stage = 1;
            }
        } else if self.anim_pencil_stage == 1 {
            pencil_x = self.t_local(14.0, 0.0, self.anim_pencil_start_time, 1.5 * 0.15, TimingType::Linear);
            if self.time_local > self.anim_pencil_start_time + 1.5 * 0.15 {
                if self.anim_pencil_period == 0 {
                    self.anim_pencil_start_all_end_time = self.time_local;
                    self.anim_pencil_start_time = self.time_local + self.duration_const;
                    self.anim_pencil_stage = 2;
                } else {
                    self.anim_pencil_period -= 1;
                    self.anim_pencil_start_time = self.time_local;
                    self.anim_pencil_stage = 0;
                }
            }
        } else if self.anim_pencil_stage == 2 {
            self.ic_pencil_layer.rotation = self.t_local(
                -5.0,
                0.0,
                self.anim_pencil_start_all_end_time,
                self.duration_const * 0.5,
                TimingType::EaseOut,
            );
            if self.time_local > self.anim_pencil_start_time {
                self.anim_pencil_start_all_time = self.time_local;
                self.anim_pencil_start_time = self.time_local;
                self.anim_pencil_stage = 3;
            }
        }

        let pencil_v = if self.anim_pencil_stage < 2 {
            (self.time_local * 2.0 * PI * 4.0).sin() * 0.8
        } else {
            0.0
        };
        self.ic_pencil_layer.position = xyz(
            pencil_x + pencil_pos.x + self.cloud_scroll_offset,
            pencil_v + pencil_pos.y + pencil_ty,
            0.0,
        );
        self.ic_matrix = self.mat4x4_layer(&self.ic_pencil_layer, 1.0, rotation);
        self.draw_textured_shape(&self.ic_pencil, &self.ic_matrix, color_prog);
    }

    #[cfg(target_os = "android")]
    unsafe fn draw_safe(&mut self, _kind: i32, alpha: f32, screw_alpha: f32) {
        let screw_distance = 53.0f32;
        self.private_screw.params.alpha = alpha * screw_alpha;
        self.scale = 1.0;
        self.private_screw.params.scale = xyz(1.0, 1.0, 1.0);
        for (sx, sy) in [
            (-screw_distance, -screw_distance),
            (screw_distance, -screw_distance),
            (-screw_distance, screw_distance),
            (screw_distance, screw_distance),
        ] {
            self.private_screw.params.position = xyz(sx, sy, 0.0);
            self.draw_textured_shape(
                &self.private_screw,
                &self.private_matrix,
                TextureProgramType::NormalOne,
            );
        }
    }

    #[cfg(target_os = "android")]
    unsafe fn setup_shaders(&mut self) {
        let vshader_color = "uniform mat4 u_MvpMatrix;\
            attribute vec4 a_Position;\
            void main(){\
               gl_Position = u_MvpMatrix * a_Position;\
            }";
        let fshader_color = "precision lowp float;\
            uniform vec4 u_Color;\
            uniform float u_Alpha;\
            void main() {\
               gl_FragColor = u_Color;\
               gl_FragColor.w*=u_Alpha;\
            }";
        self.color_program = get_color_program(build_program(vshader_color, fshader_color));

        let vshader_tex = "uniform mat4 u_MvpMatrix;\
            attribute vec4 a_Position;\
            attribute vec2 a_TextureCoordinates;\
            varying vec2 v_TextureCoordinates;\
            void main(){\
                v_TextureCoordinates = a_TextureCoordinates;\
                gl_Position = u_MvpMatrix * a_Position;\
            }";

        self.texture_program = get_texture_program(build_program(
            vshader_tex,
            "precision lowp float;\
            uniform sampler2D u_TextureUnit;\
            varying vec2 v_TextureCoordinates;\
            uniform float u_Alpha;\
            void main(){\
                gl_FragColor = texture2D(u_TextureUnit, v_TextureCoordinates);\
                gl_FragColor.w *= u_Alpha;\
            }",
        ));
        self.texture_program_blue = get_texture_program(build_program(
            vshader_tex,
            "precision lowp float;\
            uniform sampler2D u_TextureUnit;\
            varying vec2 v_TextureCoordinates;\
            uniform float u_Alpha;\
            void main(){\
                gl_FragColor = texture2D(u_TextureUnit, v_TextureCoordinates);\
                float p = u_Alpha*gl_FragColor.w;\
                gl_FragColor = vec4(0,0.6,0.898,p);\
            }",
        ));
        self.texture_program_red = get_texture_program(build_program(
            vshader_tex,
            "precision lowp float;\
            uniform sampler2D u_TextureUnit;\
            varying vec2 v_TextureCoordinates;\
            uniform float u_Alpha;\
            void main(){\
                gl_FragColor = texture2D(u_TextureUnit, v_TextureCoordinates);\
                float p = gl_FragColor.w*u_Alpha;\
                gl_FragColor = vec4(210./255.,57./255.,41./255.,p);\
            }",
        ));
        self.texture_program_light_red = get_texture_program(build_program(
            vshader_tex,
            "precision lowp float;\
            uniform sampler2D u_TextureUnit;\
            varying vec2 v_TextureCoordinates;\
            uniform float u_Alpha;\
            void main(){\
                gl_FragColor = texture2D(u_TextureUnit, v_TextureCoordinates);\
                float p = u_Alpha*gl_FragColor.w;\
                gl_FragColor = vec4(246./255., 73./255., 55./255., p);\
            }",
        ));
        self.texture_program_light_blue = get_texture_program(build_program(
            vshader_tex,
            "precision lowp float;\
            uniform sampler2D u_TextureUnit;\
            varying vec2 v_TextureCoordinates;\
            uniform float u_Alpha;\
            void main(){\
                gl_FragColor = texture2D(u_TextureUnit, v_TextureCoordinates);\
                float p = u_Alpha*gl_FragColor.w;\
                gl_FragColor = vec4(42./255.,180./255.,247./255.,p);\
            }",
        ));
        self.texture_program_one = get_texture_program(build_program(
            vshader_tex,
            "precision lowp float;\
            uniform sampler2D u_TextureUnit;\
            varying vec2 v_TextureCoordinates;\
            uniform float u_Alpha;\
            void main(){\
                gl_FragColor = texture2D(u_TextureUnit, v_TextureCoordinates);\
                gl_FragColor *= u_Alpha;\
            }",
        ));
    }

    #[cfg(target_os = "android")]
    unsafe fn on_surface_created(&mut self) {
        self.ms0 = 0.0;
        self.date = 1.0;
        self.date0 = 0.0;
        self.direct = 0;
        self.current_page = 0;
        self.prev_page = 0;
        self.time = 0.0;
        self.time_local = 0.0;
        self.offset_y = 0.0;
        self.ribbon_length = 86.5;
        self.stars_far = 500;
        self.scroll_offset = 0.0;
        self.calculated_speedometer_sin = 0.0;
        self.ms0_anim = 0.0;
        self.fps_anim = 0;
        self.count_anim_fps = 0;
        self.speedometer_scroll_offset = 0.0;
        self.free_scroll_offset = 0.0;
        self.private_scroll_offset = 0.0;
        self.anim_pencil_start_time = 0.0;
        self.anim_pencil_start_all_time = 0.0;
        self.anim_pencil_start_all_end_time = 0.0;
        self.anim_pencil_stage = 0;
        self.anim_bubble_dots_stage = 0;
        self.anim_bubble_dots_end_period = 0;
        self.anim_videocam_start_time = 0.0;
        self.anim_videocam_next_time = 0.0;
        self.anim_videocam_duration = 0.0;
        self.anim_videocam_angle = 0.0;
        self.anim_videocam_old_angle = 0.0;
        self.anim_cam_start_time = 0.0;
        self.anim_cam_next_time = 0.0;
        self.anim_cam_duration = 0.0;
        self.anim_cam_angle = 0.0;
        self.anim_cam_old_angle = 0.0;
        self.q_shot = 0;
        self.anim_camshot_start_time = 0.0;
        self.anim_camshot_duration = 0.0;
        self.anim_smile_start_time1 = 0.0;
        self.anim_smile_start_time2 = 0.0;
        self.anim_smile_blink_start_time = 0.0;
        self.anim_smile_blink_one = 0;
        self.anim_smile_stage = 0;
        self.scale = 0.0;
        self.anim_pin_start_time = 0.0;
        self.anim_pin_duration = 0.0;
        self.anim_pencil_period = 0;
        self.cloud_scroll_offset = 0.0;

        self.setup_shaders();

        let black = [0.0f32, 0.0, 0.0, 1.0];
        let white = [1.0f32, 1.0, 1.0, 1.0];

        Self::replace_shape(
            &mut self.start_button,
            Self::create_rounded_rectangle(csize(172.0, 44.0), 2.0, 3, [44.0 / 255.0, 165.0 / 255.0, 224.0 / 255.0, 1.0]),
        );
        self.start_button.params.anchor.y = -22.0;

        Self::replace_shape(&mut self.mask1, Self::create_rounded_rectangle(csize(60.0, 60.0), 0.0, 16, black));

        Self::replace_textured_shape(
            &mut self.telegram_sphere,
            Self::create_textured_rectangle(csize(150.0, 150.0), self.telegram_sphere_texture),
        );
        Self::replace_textured_shape(
            &mut self.telegram_mask,
            Self::create_textured_rectangle(csize(200.0, 150.0), self.telegram_mask_texture),
        );
        Self::replace_textured_shape(
            &mut self.telegram_plane,
            Self::create_textured_rectangle(csize(82.0, 74.0), self.telegram_plane_texture),
        );
        self.telegram_plane.params.anchor = xyz(6.0, -5.0, 0.0);

        Self::replace_textured_shape(
            &mut self.fast_body,
            Self::create_textured_rectangle(csize(148.0, 148.0), self.fast_body_texture),
        );
        Self::replace_textured_shape(
            &mut self.fast_arrow_shadow,
            Self::create_textured_rectangle(csize(164.0 / 2.0, 44.0 / 2.0), self.fast_arrow_shadow_texture),
        );
        self.fast_arrow_shadow.params.position.x = -1.0;
        self.fast_arrow_shadow.params.position.y = 2.0;

        Self::replace_textured_shape(
            &mut self.fast_arrow,
            Self::create_textured_rectangle(csize(164.0 / 2.0, 44.0 / 2.0), self.fast_arrow_texture),
        );
        self.fast_arrow.params.anchor.x = -19.0;
        self.fast_arrow_shadow.params.anchor.x = -19.0;

        Self::replace_textured_shape(
            &mut self.spiral,
            Self::create_segmented_square(self.r1, d2r(36.0), d2r(36.0 - 10.0 + 180.0), self.fast_spiral_texture),
        );
        Self::replace_shape(
            &mut self.free_bg,
            Self::create_rectangle(csize(320.0, 320.0), [246.0 / 255.0, 73.0 / 255.0, 55.0 / 255.0, 1.0]),
        );

        Self::replace_textured_shape(
            &mut self.free_knot1,
            Self::create_textured_rectangle(csize(138.0 / 3.0, 138.0 / 3.0), self.free_knot_up_texture),
        );
        self.free_knot1.params.anchor.x = -23.0 + 10.0;
        self.free_knot1.params.anchor.y = 23.0 - 10.0;

        Self::replace_textured_shape(
            &mut self.free_knot2,
            Self::create_textured_rectangle(csize(138.0 / 3.0, 138.0 / 3.0), self.free_knot_up_texture),
        );
        self.free_knot2.params.anchor.x = -23.0 + 10.0;
        self.free_knot2.params.anchor.y = 23.0 - 10.0;

        Self::replace_textured_shape(
            &mut self.free_knot3,
            Self::create_textured_rectangle(csize(150.0 / 3.0, 150.0 / 3.0), self.free_knot_down_texture),
        );
        self.free_knot3.params.anchor.x = -100.0 / 4.0 + 10.0;
        self.free_knot3.params.anchor.y = -100.0 / 4.0 + 10.0;

        Self::replace_textured_shape(
            &mut self.free_knot4,
            Self::create_textured_rectangle(csize(150.0 / 3.0, 150.0 / 3.0), self.free_knot_down_texture),
        );
        self.free_knot4.params.anchor.x = -100.0 / 4.0 + 10.0;
        self.free_knot4.params.anchor.y = -100.0 / 4.0 + 10.0;

        self.ribbon_layer = LayerParams::default();
        Self::replace_shape(&mut self.ribbon1, Self::create_ribbon(self.ribbon_length, white));
        self.ribbon1.params.layer_params = self.ribbon_layer;
        self.ribbon1.params.position.y = -9.0;

        Self::replace_shape(&mut self.ribbon2, Self::create_ribbon(self.ribbon_length, white));
        self.ribbon2.params.rotation = 90.0;
        self.ribbon2.params.layer_params = self.ribbon_layer;
        self.ribbon2.params.position.y = -9.0;

        Self::replace_shape(&mut self.ribbon3, Self::create_ribbon(self.ribbon_length, white));
        self.ribbon3.params.rotation = 180.0;
        self.ribbon3.params.layer_params = self.ribbon_layer;
        self.ribbon3.params.position.y = -9.0;

        Self::replace_shape(&mut self.ribbon4, Self::create_ribbon(self.ribbon_length, white));
        self.ribbon4.params.rotation = 270.0;
        self.ribbon4.params.layer_params = self.ribbon_layer;
        self.ribbon4.params.position.y = -9.0;

        Self::replace_textured_shape(&mut self.ic_bubble_dot, Self::create_textured_rectangle(csize(6.0, 6.0), self.ic_bubble_dot_texture));
        Self::replace_textured_shape(&mut self.ic_bubble, Self::create_textured_rectangle(csize(34.0, 34.0), self.ic_bubble_texture));
        Self::replace_textured_shape(&mut self.ic_cam_lens, Self::create_textured_rectangle(csize(12.0, 12.0), self.ic_cam_lens_texture));
        Self::replace_textured_shape(&mut self.ic_cam, Self::create_textured_rectangle(csize(36.0, 32.0), self.ic_cam_texture));
        Self::replace_textured_shape(&mut self.ic_pencil, Self::create_textured_rectangle(csize(86.0 / 3.0, 86.0 / 3.0), self.ic_pencil_texture));
        Self::replace_textured_shape(&mut self.ic_pin, Self::create_textured_rectangle(csize(30.0, 40.0), self.ic_pin_texture));
        Self::replace_textured_shape(&mut self.ic_smile_eye, Self::create_textured_rectangle(csize(6.0, 6.0), self.ic_smile_eye_texture));
        Self::replace_textured_shape(&mut self.ic_smile, Self::create_textured_rectangle(csize(40.0, 40.0), self.ic_smile_texture));
        Self::replace_textured_shape(&mut self.ic_videocam, Self::create_textured_rectangle(csize(48.0, 28.0), self.ic_videocam_texture));

        self.ic_cam_layer = LayerParams::default();
        self.ic_videocam_layer = LayerParams::default();
        self.ic_smile_layer = LayerParams::default();
        self.ic_bubble_layer = LayerParams::default();
        self.ic_pin_layer = LayerParams::default();
        self.ic_pencil_layer = LayerParams::default();
        self.ic_pin_layer.anchor = xyz(0.0, 25.0, 0.0);
        self.ic_pencil_layer.anchor = xyz(-15.0, 15.0, 0.0);

        Self::replace_shape(&mut self.infinity, Self::create_infinity(11.7, 0.0, 32, white));
        Self::replace_shape(
            &mut self.powerful_bg,
            Self::create_rectangle(csize(200.0, 200.0), [47.0 / 255.0, 90.0 / 255.0, 131.0 / 255.0, 1.0]),
        );
        Self::replace_textured_shape(
            &mut self.powerful_mask,
            Self::create_textured_rectangle(csize(200.0, 200.0), self.powerful_mask_texture),
        );
        Self::replace_textured_shape(
            &mut self.powerful_infinity,
            Self::create_textured_rectangle(csize(366.0 / 3.0, 180.0 / 3.0), self.powerful_infinity_texture),
        );
        Self::replace_textured_shape(
            &mut self.powerful_infinity_white,
            Self::create_textured_rectangle(csize(366.0 / 3.0, 180.0 / 3.0), self.powerful_infinity_white_texture),
        );

        Self::replace_textured_shape(
            &mut self.star,
            Self::create_textured_rectangle(csize(5.25, 5.25), self.powerful_star_texture),
        );
        self.star.params.const_params.is_star = 1;
        for idx in 0..STARS_COUNT {
            let mut p = Params::default();
            p.position = self.star_create_position(-((idx as f32) * 1500.0) / STARS_COUNT as f32);
            self.stars[idx] = p;
        }

        self.private_layer = LayerParams::default();
        Self::replace_shape(
            &mut self.private_bg,
            Self::create_rectangle(csize(240.0, 240.0), [200.0 / 255.0, 207.0 / 255.0, 212.0 / 255.0, 1.0]),
        );
        Self::replace_textured_shape(
            &mut self.private_door,
            Self::create_textured_rectangle(csize(408.0 / 3.0, 408.0 / 3.0), self.private_door_texture),
        );
        Self::replace_textured_shape(
            &mut self.private_keyhole_body,
            Self::create_textured_rectangle(csize(216.0 / 3.0, 216.0 / 3.0), self.private_keyhole_body_texture),
        );
        Self::replace_textured_shape(
            &mut self.private_screw,
            Self::create_textured_rectangle(csize(10.0, 10.0), self.private_screw_texture),
        );
        Self::replace_shape(
            &mut self.private_stroke,
            Self::create_rounded_rectangle_stroked(csize(122.0, 122.0), 21.0, 9.0, 16, white),
        );

        Self::replace_shape(&mut self.cloud_extra_mask1, Self::create_circle(1.0, 64, black));
        Self::replace_shape(&mut self.cloud_extra_mask2, Self::create_circle(1.0, 64, black));
        Self::replace_shape(&mut self.cloud_extra_mask3, Self::create_circle(1.0, 64, black));
        Self::replace_shape(&mut self.cloud_extra_mask4, Self::create_circle(1.0, 64, black));

        Self::replace_shape(&mut self.cloud_cover, Self::create_rectangle(csize(240.0, 100.0), self.background_color));
        self.cloud_cover.params.anchor.y = -50.0;

        Self::replace_shape(
            &mut self.cloud_bg,
            Self::create_rectangle(csize(320.0, 320.0), [42.0 / 255.0, 180.0 / 255.0, 247.0 / 255.0, 1.0]),
        );
        self.surface_created = true;
    }

    #[cfg(target_os = "android")]
    unsafe fn on_surface_changed(&mut self, w_px: i32, h_px: i32, scale_factor: f32, a1: i32) {
        glViewport(0, 0, w_px, h_px);
        let sf = if scale_factor != 0.0 { scale_factor } else { 1.0 };
        self.width = (w_px as f32 / sf) as i32;
        self.height = (h_px as f32 / sf) as i32;
        self.scale_factor = scale_factor;
        self.main_matrix = mat4x4_plain(self.width, self.height);
        self.offset_y = a1 as f32 * self.main_matrix[1][1];
        self.y_offset = self.offset_y;
        self.y_offset_absolute = a1;
        self.stars_matrix = mat4x4_stars(self.width, self.height, a1, scale_factor);
    }

    #[cfg(target_os = "android")]
    unsafe fn on_draw_frame(&mut self, delta_ms: i32) {
        if !self.surface_created {
            glClearColor(
                self.background_color[0],
                self.background_color[1],
                self.background_color[2],
                self.background_color[3],
            );
            glClear(GL_COLOR_BUFFER_BIT);
            return;
        }
        self.time_local += delta_ms as f32 / 1000.0;

        if self.current_page != self.prev_page {
            self.reset_ic();
            self.ms0_anim = self.date;
            self.fps_anim = 0;
            self.count_anim_fps = 1;

            let step = 0.075f32;
            for i in 0..4 {
                self.knot_delays[i] = (0.65 + step * i as f32) * self.duration_const;
            }
            for _ in 0..10 {
                let j1 = self.irand(0, 3) as usize;
                let j2 = self.irand(0, 3) as usize;
                self.knot_delays.swap(j1.min(3), j2.min(3));
            }
            if self.current_page == 2 {
                self.ic_pin_layer.rotation = -15.0;
                self.ic_cam_layer.rotation = 15.0;
                self.ic_smile_layer.rotation = -15.0;
                self.ic_bubble_layer.rotation = -15.0;
            } else if self.current_page == 5 {
                self.ic_pin_layer.rotation = -15.0;
                self.ic_videocam_layer.rotation = -30.0;
                self.ic_cam_layer.rotation = 15.0;
                self.ic_smile_layer.rotation = -15.0;
                self.ic_bubble_layer.rotation = -15.0;
            }
        }

        self.fps_anim = (self.time_local / 0.016) as i32;
        if self.count_anim_fps == 1 && self.date - self.ms0_anim >= self.duration_const {
            self.count_anim_fps = 0;
        }
        if (self.date as f64) - self.ms0 >= 1.0 {
            self.ms0 = self.date as f64;
        }
        self.time = self.date - self.date0;
        let private_back_k = 0.8f32;

        glClearColor(
            self.background_color[0],
            self.background_color[1],
            self.background_color[2],
            self.background_color[3],
        );
        glClear(GL_COLOR_BUFFER_BIT);

        let normal_draw = || {
            glDisable(GL_DEPTH_TEST);
            glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
            glColorMask(1, 1, 1, 1);
            glDepthMask(0);
        };
        let mask_draw = || {
            glEnable(GL_DEPTH_TEST);
            glDisable(GL_BLEND);
            glDepthMask(1);
            glColorMask(0, 0, 0, 0);
            glDepthFunc(GL_GREATER);
            glClearDepthf(0.0);
            glClear(GL_DEPTH_BUFFER_BIT);
        };
        let normal_draw_through_mask = || {
            glColorMask(1, 1, 1, 1);
            glDepthFunc(GL_LESS);
            glDepthMask(0);
        };

        // Pass 1: base layers
        if self.current_page == 0 {
            normal_draw();
            self.scale = 1.0;
            let alpha = if self.direct == 0 {
                let a = self.t(0.0, 1.0, 0.0, self.duration_const, TimingType::Linear);
                self.fast_body.params.alpha = 1.0;
                self.fast_body.params.scale = xyz(self.scale, self.scale, 1.0);
                self.draw_textured_shape(&self.fast_body, &self.main_matrix, TextureProgramType::Normal);
                a
            } else {
                1.0
            };
            self.telegram_sphere.params.alpha = alpha;
            self.telegram_sphere.params.scale = xyz(self.scale, self.scale, 1.0);
            self.telegram_plane.params.alpha = 1.0;
            let tt = (-PI * 125.0 / 180.0 + self.time * PI * 2.0 * 1.5).min(0.0);
            self.telegram_plane.params.position = xyz(tt.sin() * 75.0, -tt.sin() * 60.0, 0.0);
            let s = (tt.cos() + 1.0) * 0.5;
            self.telegram_plane.params.scale = xyz(tt.cos() * s, s, 1.0);
            if tt < d2r(125.0) {
                glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            }
        } else if self.current_page == 1 {
            normal_draw();
            if self.direct == 1 {
                self.fast_body.params.scale = xyz(1.0, 1.0, 1.0);
                self.fast_body.params.alpha = 1.0;
            } else {
                self.fast_body.params.alpha = self.t(0.0, 1.0, 0.0, self.duration_const, TimingType::Linear);
                let s = self.t(0.95, 1.0, 0.0, self.duration_const, TimingType::EaseInEaseOut);
                self.fast_body.params.scale = xyz(s, s, 1.0);
            }
            self.draw_textured_shape(&self.fast_body, &self.main_matrix, TextureProgramType::Normal);
        } else if self.current_page == 2 {
            normal_draw();
            if self.direct == 1 {
                self.fast_body.params.alpha = self.t(1.0, 0.0, 0.0, self.duration_const, TimingType::Linear);
                let s = self.t(1.0, 0.95, 0.0, self.duration_const, TimingType::EaseInEaseOut);
                self.fast_body.params.scale = xyz(s, s, 1.0);
                self.draw_textured_shape(&self.fast_body, &self.main_matrix, TextureProgramType::Normal);
            }
        } else if self.current_page == 4 {
            self.private_layer.rotation = self.private_scroll_offset
                + if self.direct == 1 {
                    self.t(-90.0, 0.0, 0.0, self.duration_const, TimingType::EaseOut)
                } else {
                    self.t(90.0, 0.0, 0.0, self.duration_const * private_back_k, TimingType::EaseOut)
                };
            self.private_matrix = self.mat4x4_layer(&self.private_layer, 1.0, 0.0);
        }

        // Pass 2: depth masks
        mask_draw();
        self.mask1.params.position.z = 1.0;
        self.cloud_extra_mask1.params.position.z = 1.0;
        self.cloud_extra_mask2.params.position.z = 1.0;
        self.cloud_extra_mask3.params.position.z = 1.0;
        self.cloud_extra_mask4.params.position.z = 1.0;

        if self.current_page == 0 && self.direct == 0 {
            Self::change_rounded_rectangle(&mut self.mask1, csize(self.r1 * 2.0, self.r1 * 2.0), self.r1);
            self.mask1.params.rotation = 0.0;
        } else if self.current_page == 1 {
            if self.direct == 1 {
                Self::change_rounded_rectangle(&mut self.mask1, csize(self.r1 * 2.0, self.r1 * 2.0), self.r1);
                self.mask1.params.rotation = 0.0;
            } else {
                let sz = self.t(self.r2 * 2.0, self.r1 * 2.0, 0.0, self.duration_const, TimingType::EaseInEaseOut);
                let rnd = self.t(30.0, self.r1, 0.0, self.duration_const, TimingType::EaseInEaseOut);
                Self::change_rounded_rectangle(&mut self.mask1, csize(sz, sz), rnd);
                self.free_scroll_offset = 0.0;
                self.mask1.params.rotation = self.t(180.0, 0.0, 0.0, self.duration_const, TimingType::EaseInEaseOut);
            }
        } else if self.current_page == 2 {
            if self.direct == 1 {
                let sz = self.t(self.r1 * 2.0, self.r2 * 2.0, 0.0, self.duration_const, TimingType::EaseInEaseOut);
                let rnd = self.t(self.r1, 30.0, 0.0, self.duration_const, TimingType::EaseInEaseOut);
                Self::change_rounded_rectangle(&mut self.mask1, csize(sz, sz), rnd);
                self.free_scroll_offset = self.scroll_offset * 5.0;
                self.mask1.params.rotation =
                    self.t(0.0, 180.0, 0.0, self.duration_const, TimingType::EaseInEaseOut) + self.free_scroll_offset;
            } else {
                self.free_scroll_offset = self.scroll_offset * 5.0;
                let r = 316.0 / 4.0;
                let sz = self.t_reversed(self.r2 * 2.0, r * 2.0, 0.0, self.duration_const, TimingType::EaseInEaseOut);
                let rnd = self.t_reversed(30.0, 20.0, 0.0, self.duration_const, TimingType::EaseInEaseOut);
                Self::change_rounded_rectangle(&mut self.mask1, csize(sz, sz), rnd);
                self.mask1.params.rotation = self.t_reversed(
                    180.0 + self.free_scroll_offset,
                    270.0,
                    0.0,
                    self.duration_const,
                    TimingType::EaseInEaseOut,
                );
            }
        } else if self.current_page == 3 {
            let r = 316.0 / 4.0;
            if self.direct == 1 {
                let sz = self.t(self.r2 * 2.0, r * 2.0, 0.0, self.duration_const, TimingType::EaseInEaseOut);
                let rnd = self.t(30.0, 20.0, 0.0, self.duration_const, TimingType::EaseInEaseOut);
                Self::change_rounded_rectangle(&mut self.mask1, csize(sz, sz), rnd);
                self.mask1.params.rotation = self.t(
                    180.0 + self.free_scroll_offset,
                    270.0,
                    0.0,
                    self.duration_const,
                    TimingType::EaseInEaseOut,
                );
            } else {
                let sz = self.t_reversed(r * 2.0, self.r2 * 2.0, 0.0, self.duration_const, TimingType::EaseOut);
                let rnd = self.t_reversed(20.0, 30.0, 0.0, self.duration_const, TimingType::EaseOut);
                Self::change_rounded_rectangle(&mut self.mask1, csize(sz, sz), rnd);
                self.mask1.params.rotation = self.t_reversed(270.0, 360.0, 0.0, self.duration_const, TimingType::EaseOut);
                self.mask1.params.position = xyz(0.0, 0.0, self.mask1.params.position.z);
            }
        } else if self.current_page == 4 {
            if self.direct == 1 {
                let r = 316.0 / 4.0;
                let sz = self.t(r * 2.0, self.r2 * 2.0, 0.0, self.duration_const, TimingType::EaseOut);
                let rnd = self.t(20.0, 30.0, 0.0, self.duration_const, TimingType::EaseOut);
                Self::change_rounded_rectangle(&mut self.mask1, csize(sz, sz), rnd);
                self.mask1.params.rotation = self.private_scroll_offset
                    + self.t(270.0, 360.0, 0.0, self.duration_const, TimingType::EaseOut);
                self.mask1.params.position = xyz(0.0, 0.0, self.mask1.params.position.z);
            } else {
                let k = private_back_k;
                let sc = self.t_reversed(self.r2 * 2.0, 100.0, 0.0, self.duration_const * k, TimingType::EaseOut);
                let rnd = self.t_reversed(30.0, 50.0, 0.0, self.duration_const * k, TimingType::EaseOut);
                Self::change_rounded_rectangle(&mut self.mask1, csize(sc, sc), rnd);
                let px = self.t_reversed(0.0, 14.5, 0.0, self.duration_const * k, TimingType::EaseOut);
                let py = self.t_reversed(0.0, -9.5, 0.0, self.duration_const * k, TimingType::EaseOut);
                self.mask1.params.position = xyz(px, py, self.mask1.params.position.z);
                self.mask1.params.rotation = self.private_scroll_offset
                    + self.t_reversed(360.0, 450.0, 0.0, self.duration_const * k, TimingType::EaseOut);

                for (mask_idx, (km, r_val, ex, ey)) in [
                    (1.0 * private_back_k, 33.0f32, -61.0f32, 26.0f32),
                    (1.15 * private_back_k, 23.5, -42.0, -14.5),
                    (1.3 * private_back_k, 31.0, 64.0, 28.0),
                    (1.5 * private_back_k, 64.0, 0.0, 50.0),
                ]
                .into_iter()
                .enumerate()
                {
                    let mx = self.t_reversed(0.0, ex, 0.0, self.duration_const * km, TimingType::EaseOut);
                    let my = self.t_reversed(0.0, ey, 0.0, self.duration_const * km, TimingType::EaseOut);
                    let ms = self.t_reversed(0.0, r_val, 0.0, self.duration_const * km, TimingType::EaseOut);
                    let target = match mask_idx {
                        0 => &mut self.cloud_extra_mask1,
                        1 => &mut self.cloud_extra_mask2,
                        2 => &mut self.cloud_extra_mask3,
                        _ => &mut self.cloud_extra_mask4,
                    };
                    target.params.position = xyz(mx, my, target.params.position.z);
                    target.params.scale = xyz(ms, ms, 1.0);
                }
                self.draw_shape(&self.cloud_extra_mask1, &self.main_matrix);
                self.draw_shape(&self.cloud_extra_mask2, &self.main_matrix);
                self.draw_shape(&self.cloud_extra_mask3, &self.main_matrix);
                self.draw_shape(&self.cloud_extra_mask4, &self.main_matrix);
            }
        } else if self.current_page == 5 {
            let k = 0.8f32;
            let sc = self.t(self.r2 * 2.0, 100.0, 0.0, self.duration_const * k, TimingType::EaseOut);
            let rnd = self.t(30.0, 50.0, 0.0, self.duration_const * k, TimingType::EaseOut);
            Self::change_rounded_rectangle(&mut self.mask1, csize(sc, sc), rnd);
            let px = self.t(0.0, 14.5, 0.0, self.duration_const * k, TimingType::EaseOut);
            let py = self.t(0.0, -9.5, 0.0, self.duration_const * k, TimingType::EaseOut);
            self.mask1.params.position = xyz(px, py, self.mask1.params.position.z);
            self.mask1.params.rotation = self.t(360.0, 450.0, 0.0, self.duration_const * k, TimingType::EaseOut);

            for (mask_idx, (km, r_val, ex, ey)) in [
                (1.0f32, 33.0f32, -61.0f32, 26.0f32),
                (1.15, 23.5, -42.0, -14.5),
                (1.3, 31.0, 64.0, 28.0),
                (1.5, 64.0, 0.0, 50.0),
            ]
            .into_iter()
            .enumerate()
            {
                let mx = self.t(0.0, ex, 0.0, self.duration_const * km, TimingType::EaseOut);
                let my = self.t(0.0, ey, 0.0, self.duration_const * km, TimingType::EaseOut);
                let ms = self.t(0.0, r_val, 0.0, self.duration_const * km, TimingType::EaseOut);
                let target = match mask_idx {
                    0 => &mut self.cloud_extra_mask1,
                    1 => &mut self.cloud_extra_mask2,
                    2 => &mut self.cloud_extra_mask3,
                    _ => &mut self.cloud_extra_mask4,
                };
                target.params.position = xyz(mx, my, target.params.position.z);
                target.params.scale = xyz(ms, ms, 1.0);
            }
            self.draw_shape(&self.cloud_extra_mask1, &self.main_matrix);
            self.draw_shape(&self.cloud_extra_mask2, &self.main_matrix);
            self.draw_shape(&self.cloud_extra_mask3, &self.main_matrix);
            self.draw_shape(&self.cloud_extra_mask4, &self.main_matrix);
        }
        self.draw_shape(&self.mask1, &self.main_matrix);

        // Pass 3: content rendered through mask
        let rr = 30.0f32;
        let seg = 15.0f32;
        let ang = 180.0f32;
        normal_draw_through_mask();

        if self.current_page == 0 && self.direct == 0 {
            glEnable(GL_BLEND);
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            let end_a = self.speedometer_scroll_offset
                + self.calculated_speedometer_sin
                + self.t(-seg + ang, 0.0, 0.0, self.duration_const, TimingType::EaseOut);
            Self::change_segmented_square(&mut self.spiral, self.r1, d2r(rr + seg), d2r(end_a));
            self.spiral.params.scale = xyz(1.0, 1.0, 1.0);
            self.spiral.params.rotation = self.t(180.0, 0.0, 0.0, self.duration_const, TimingType::EaseOut);
            self.spiral.params.alpha = self.t(1.0, 0.0, 0.0, self.duration_const, TimingType::Linear);
            self.draw_textured_shape(&self.spiral, &self.main_matrix, TextureProgramType::NormalOne);

            let arrow_a = self.t(1.0, 0.0, 0.0, self.duration_const, TimingType::Linear);
            let arrow_rot = self.t(rr, rr - 340.0, 0.0, self.duration_const, TimingType::EaseOut)
                + self.speedometer_scroll_offset
                + self.calculated_speedometer_sin;
            self.fast_arrow.params.alpha = arrow_a;
            self.fast_arrow_shadow.params.alpha = arrow_a;
            self.fast_arrow.params.rotation = arrow_rot;
            self.fast_arrow_shadow.params.rotation = arrow_rot;
            self.draw_textured_shape(&self.fast_arrow_shadow, &self.main_matrix, TextureProgramType::NormalOne);
            self.draw_textured_shape(&self.fast_arrow, &self.main_matrix, TextureProgramType::NormalOne);
        } else if self.current_page == 1 {
            glEnable(GL_BLEND);
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            self.speedometer_scroll_offset = self.scroll_offset * 25.0;
            self.calculated_speedometer_sin = 0.0;
            if self.direct == 1 {
                let arg = self.time * 50.0;
                let value = 180.0 - 180.0 * 2.71f32.powf(-0.055 * arg * 2.0) * (0.08 * arg * 3.0).cos();
                let ta = self.t(0.0, 180.0, 0.0, self.duration_const, TimingType::EaseOut);
                Self::change_segmented_square(
                    &mut self.spiral,
                    self.r1,
                    d2r(rr + seg),
                    d2r(-seg + value + self.speedometer_scroll_offset),
                );
                self.spiral.params.scale = xyz(1.0, 1.0, 1.0);
                self.spiral.params.rotation = ta;
                self.spiral.params.alpha = self.t(0.0, 1.0, 0.0, self.duration_const, TimingType::Linear);
                self.draw_textured_shape(&self.spiral, &self.main_matrix, TextureProgramType::NormalOne);

                let a = self.t(0.0, 1.0, 0.0, self.duration_const, TimingType::Linear);
                self.fast_arrow.params.alpha = a;
                self.fast_arrow_shadow.params.alpha = a;
                let rot = -330.0 + value + ta + self.speedometer_scroll_offset;
                self.fast_arrow.params.rotation = rot;
                self.fast_arrow_shadow.params.rotation = rot;
                self.draw_textured_shape(&self.fast_arrow_shadow, &self.main_matrix, TextureProgramType::NormalOne);
                self.draw_textured_shape(&self.fast_arrow, &self.main_matrix, TextureProgramType::NormalOne);
            } else {
                self.spiral.params.alpha = 1.0;
                self.fast_arrow.params.alpha = 1.0;
                self.fast_arrow_shadow.params.alpha = 1.0;
                let arg = self.time * 50.0;
                let dangle = 90.0f32;
                let value = -(90.0 - 90.0 * 2.71f32.powf(-0.055 * arg * 2.0) * (0.08 * arg * 3.0).cos());
                let end_a = self.speedometer_scroll_offset
                    + value
                    + self.calculated_speedometer_sin
                    + self.t(360.0, 360.0 - dangle - seg, 0.0, self.duration_const, TimingType::EaseInEaseOut);
                Self::change_segmented_square(&mut self.spiral, self.r1, d2r(rr + seg), d2r(end_a));
                let s = self.t(1.18, 1.0, 0.0, self.duration_const, TimingType::EaseInEaseOut);
                self.spiral.params.scale = xyz(s, s, 1.0);
                self.spiral.params.rotation = self.t(360.0, 180.0, 0.0, self.duration_const, TimingType::EaseInEaseOut);
                self.draw_textured_shape(&self.spiral, &self.main_matrix, TextureProgramType::Normal);

                let rot = self.speedometer_scroll_offset
                    + value
                    + self.calculated_speedometer_sin
                    + self.t(rr + 366.0, rr + 180.0 - dangle, 0.0, self.duration_const, TimingType::EaseInEaseOut);
                self.fast_arrow.params.rotation = rot;
                self.fast_arrow_shadow.params.rotation = rot;
                self.draw_textured_shape(&self.fast_arrow_shadow, &self.main_matrix, TextureProgramType::Normal);
                self.draw_textured_shape(&self.fast_arrow, &self.main_matrix, TextureProgramType::Normal);

                glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
                self.free_bg.params.alpha = self.t(1.0, 0.0, 0.0, self.duration_const, TimingType::Linear);
                self.draw_shape(&self.free_bg, &self.main_matrix);
                self.draw_ic(0);
            }
        } else if self.current_page == 2 {
            glEnable(GL_BLEND);
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            if self.direct == 1 {
                self.spiral.params.alpha = 1.0;
                self.fast_arrow.params.alpha = 1.0;
                self.fast_arrow_shadow.params.alpha = 1.0;
                let end_a = self.t(-seg + ang, 360.0, 0.0, self.duration_const, TimingType::EaseInEaseOut);
                Self::change_segmented_square(
                    &mut self.spiral,
                    self.r1,
                    d2r(rr + seg + self.speedometer_scroll_offset),
                    d2r(end_a),
                );
                let s = self.t(1.0, 1.18, 0.0, self.duration_const, TimingType::EaseInEaseOut);
                self.spiral.params.scale = xyz(s, s, 1.0);
                self.spiral.params.rotation = self.t(180.0, 360.0, 0.0, self.duration_const, TimingType::EaseInEaseOut);
                self.draw_textured_shape(&self.spiral, &self.main_matrix, TextureProgramType::Normal);

                let rot = self.speedometer_scroll_offset
                    + self.t(rr, rr + 366.0, 0.0, self.duration_const, TimingType::EaseInEaseOut);
                self.fast_arrow.params.rotation = rot;
                self.fast_arrow_shadow.params.rotation = rot;
                self.draw_textured_shape(&self.fast_arrow_shadow, &self.main_matrix, TextureProgramType::Normal);
                self.draw_textured_shape(&self.fast_arrow, &self.main_matrix, TextureProgramType::Normal);

                glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
                self.free_bg.params.alpha = self.t(0.0, 1.0, 0.0, self.duration_const, TimingType::Linear);
                self.draw_shape(&self.free_bg, &self.main_matrix);
                self.draw_ic(0);
            } else {
                glDisable(GL_BLEND);
                self.free_bg.params.alpha = 1.0;
                self.draw_shape(&self.free_bg, &self.main_matrix);

                glEnable(GL_BLEND);
                glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
                self.draw_ic(0);

                self.powerful_bg.params.alpha = self.t_reversed(0.0, 1.0, 0.0, self.duration_const, TimingType::Linear);
                self.draw_shape(&self.powerful_bg, &self.main_matrix);
            }
            self.ribbon1.params.rotation = 0.0;
            self.ribbon2.params.rotation = 90.0;
            self.ribbon3.params.rotation = 180.0;
            self.ribbon4.params.rotation = 270.0;
        } else if self.current_page == 3 {
            if self.direct == 1 {
                glDisable(GL_BLEND);
                self.free_bg.params.alpha = 1.0;
                self.draw_shape(&self.free_bg, &self.main_matrix);
                glEnable(GL_BLEND);
                glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
                self.powerful_bg.params.alpha = self.t(0.0, 1.0, 0.0, self.duration_const, TimingType::Linear);
                self.draw_shape(&self.powerful_bg, &self.main_matrix);
                self.draw_stars();
            } else {
                glDisable(GL_BLEND);
                self.private_bg.params.alpha = 1.0;
                self.draw_shape(&self.private_bg, &self.main_matrix);
                let a = self.t(0.0, 1.0, 0.0, self.duration_const, TimingType::EaseOut);
                glEnable(GL_BLEND);
                glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
                self.powerful_bg.params.rotation = 0.0;
                self.powerful_bg.params.alpha = a;
                self.draw_shape(&self.powerful_bg, &self.main_matrix);
                self.draw_stars();
            }
        } else if self.current_page == 4 {
            if self.direct == 1 {
                glDisable(GL_BLEND);
                self.powerful_bg.params.alpha = 1.0;
                self.draw_shape(&self.powerful_bg, &self.main_matrix);
                let a = self.t(0.0, 1.0, 0.0, self.duration_const, TimingType::EaseOut);
                glEnable(GL_BLEND);
                glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
                self.private_bg.params.rotation = self.t(45.0, 0.0, 0.0, self.duration_const, TimingType::EaseOut);
                self.private_bg.params.alpha = a;
                self.draw_shape(&self.private_bg, &self.main_matrix);
            } else {
                glDisable(GL_BLEND);
                self.cloud_bg.params.alpha = 1.0;
                self.draw_shape(&self.cloud_bg, &self.main_matrix);
                let a = self.t(0.0, 1.0, 0.0, self.duration_const * private_back_k, TimingType::EaseOut);
                glEnable(GL_BLEND);
                glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
                self.private_bg.params.alpha = a;
                self.draw_shape(&self.private_bg, &self.main_matrix);
            }
        } else if self.current_page == 5 {
            glDisable(GL_BLEND);
            self.private_bg.params.alpha = 1.0;
            self.draw_shape(&self.private_bg, &self.main_matrix);
            let a = self.t(0.0, 1.0, 0.0, self.duration_const, TimingType::EaseOut);
            glEnable(GL_BLEND);
            glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
            self.cloud_bg.params.alpha = a;
            self.draw_shape(&self.cloud_bg, &self.main_matrix);
            self.cloud_scroll_offset = if self.scroll_offset > 0.0 {
                -self.scroll_offset * 40.0
            } else {
                -self.scroll_offset * 15.0
            };
            self.draw_ic(1);
        }

        // Pass 4: foreground overlays
        if self.current_page == 0 && self.direct == 0 {
            normal_draw();
            self.telegram_sphere.params.alpha = self.t(0.0, 1.0, 0.0, self.duration_const * 0.8, TimingType::Linear);
            self.scale = 1.0;
            self.telegram_sphere.params.scale = xyz(1.0, 1.0, 1.0);
            self.draw_textured_shape(&self.telegram_sphere, &self.main_matrix, TextureProgramType::Normal);

            let tt = (-PI * 125.0 / 180.0 + self.time * PI * 2.0 * 1.5).min(0.0);
            let dx = self.t(-75.0, 0.0, 0.0, 0.15, TimingType::EaseIn);
            let dy = self.t(75.0, 0.0, 0.0, 0.15, TimingType::EaseIn);
            self.telegram_plane.params.position = xyz(dx, dy, 0.0);
            let s = self.t(0.1, 1.0, 0.03, 0.15, TimingType::EaseOut);
            self.telegram_plane.params.scale = xyz(s, s, 1.0);
            if tt < d2r(125.0) {
                glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
                self.draw_textured_shape(&self.telegram_plane, &self.main_matrix, TextureProgramType::NormalOne);
                self.draw_textured_shape(&self.telegram_mask, &self.main_matrix, TextureProgramType::Normal);
            }
        } else if self.current_page == 1 && self.direct == 1 {
            normal_draw();
            self.telegram_sphere.params.alpha = self.t(1.0, 0.0, 0.0, self.duration_const, TimingType::Linear);
            self.draw_textured_shape(&self.telegram_sphere, &self.main_matrix, TextureProgramType::Normal);
            let tt = self.time * PI * 2.0 * 1.5;
            let dx = self.t(0.0, 75.0, 0.0, 0.15, TimingType::EaseOut);
            let dy = self.t(0.0, -75.0, 0.0, 0.15, TimingType::EaseOut);
            self.telegram_plane.params.position = xyz(dx, dy, 0.0);
            let s = self.t(1.0, 0.1, 0.03, 0.15, TimingType::EaseOut);
            self.telegram_plane.params.scale = xyz(s, s, 1.0);
            if tt < d2r(125.0) {
                glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
                self.draw_textured_shape(&self.telegram_plane, &self.main_matrix, TextureProgramType::NormalOne);
                self.draw_textured_shape(&self.telegram_mask, &self.main_matrix, TextureProgramType::Normal);
            }
        } else if self.current_page == 2 {
            normal_draw();
            let dribbon = 87.0f32;
            let dur = self.duration_const * 0.5;
            if self.direct == 1 {
                glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
                self.ribbon_layer.rotation =
                    self.scroll_offset * 5.0 + self.t(180.0, 360.0, 0.0, self.duration_const, TimingType::EaseInEaseOut);
                self.ribbons_layer = self.mat4x4_layer(&self.ribbon_layer, 1.0, 0.0);

                let s0 = self.t(0.0, 1.0, self.knot_delays[0], dur, TimingType::EaseOut);
                self.free_knot1.params.position = xyz(5.0, -14.0, 0.0);
                self.free_knot1.params.scale = xyz(s0, s0, 1.0);
                self.draw_textured_shape(&self.free_knot1, &self.ribbons_layer, TextureProgramType::NormalOne);

                let s1 = self.t(0.0, 1.0, self.knot_delays[1], dur, TimingType::EaseOut);
                self.free_knot2.params.position = xyz(-5.0, -14.0, 0.0);
                self.free_knot2.params.scale = xyz(-s1, s1, 1.0);
                self.draw_textured_shape(&self.free_knot2, &self.ribbons_layer, TextureProgramType::NormalOne);

                let s2 = self.t(0.0, 1.0, self.knot_delays[2], dur, TimingType::EaseOut);
                self.free_knot3.params.position = xyz(-5.0, -4.0, 0.0);
                self.free_knot3.params.scale = xyz(-s2, s2, 1.0);
                self.draw_textured_shape(&self.free_knot3, &self.ribbons_layer, TextureProgramType::NormalOne);

                let s3 = self.t(0.0, 1.0, self.knot_delays[3], dur, TimingType::EaseOut);
                self.free_knot3.params.position = xyz(5.0, -4.0, 0.0);
                self.free_knot3.params.scale = xyz(s3, s3, 1.0);
                self.draw_textured_shape(&self.free_knot3, &self.ribbons_layer, TextureProgramType::NormalOne);

                glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
                let ra = self.t(0.0, 1.0, 0.0, dur, TimingType::EaseInEaseOut);
                self.ribbon1.params.alpha = ra;
                self.ribbon2.params.alpha = ra;
                self.ribbon3.params.alpha = ra;
                self.ribbon4.params.alpha = ra;

                let ribbon_k = if self.time > self.duration_const { 1.0 } else { 0.0 };
                Self::change_ribbon(
                    &mut self.ribbon1,
                    self.ribbon_length - 8.0 * ribbon_k - self.free_scroll_offset / 5.0 * (30.0 - 8.0 * ribbon_k),
                );
                self.ribbon1.params.position.x = self.t(-dribbon, 0.0, 0.0, self.duration_const, TimingType::EaseInEaseOut);
                self.draw_shape(&self.ribbon1, &self.ribbons_layer);

                Self::change_ribbon(
                    &mut self.ribbon2,
                    self.ribbon_length - 10.0 * ribbon_k - self.free_scroll_offset / 5.0 * (22.0 - 10.0 * ribbon_k),
                );
                self.ribbon2.params.position.y =
                    self.scroll_offset * 15.0 + self.t(-9.0 - dribbon, -9.0, 0.0, self.duration_const, TimingType::EaseInEaseOut);
                self.draw_shape(&self.ribbon2, &self.ribbons_layer);

                self.ribbon3.params.position.x = self.t(dribbon, 0.0, 0.0, self.duration_const, TimingType::EaseInEaseOut);
                self.draw_shape(&self.ribbon3, &self.ribbons_layer);

                self.ribbon4.params.position.y = self.t(-9.0 + dribbon, -9.0, 0.0, self.duration_const, TimingType::EaseInEaseOut);
                self.draw_shape(&self.ribbon4, &self.ribbons_layer);

                self.ribbon_layer.anchor.y = 0.0;
                self.ribbon_layer.position.y = 0.0;
                Self::change_ribbon(&mut self.ribbon1, self.ribbon_length);
                Self::change_ribbon(&mut self.ribbon2, self.ribbon_length);
                Self::change_ribbon(&mut self.ribbon3, self.ribbon_length);
                Self::change_ribbon(&mut self.ribbon4, self.ribbon_length);
            } else {
                glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
                let ms = self.t(1.0, 2.0, 0.0, self.duration_const, TimingType::EaseIn);
                self.powerful_mask.params.scale = xyz(ms, ms, 1.0);
                self.draw_textured_shape(&self.powerful_mask, &self.main_matrix, TextureProgramType::NormalOne);

                self.ribbon_layer.rotation =
                    self.free_scroll_offset + self.t_reversed(360.0, 435.0, 0.0, self.duration_const, TimingType::EaseOut);
                self.ribbon_layer.position.y = self.t_reversed(0.0, -8.0, 0.0, self.duration_const * 0.8, TimingType::EaseOut);
                self.ribbon_layer.anchor.y = self.t_reversed(0.0, -9.0, 0.0, self.duration_const * 0.8, TimingType::EaseOut);
                self.ribbons_layer = self.mat4x4_layer(&self.ribbon_layer, 1.0, 0.0);

                let s0 = self.t(0.0, 1.0, self.knot_delays[0], dur, TimingType::EaseOut);
                self.free_knot1.params.position = xyz(5.5, -14.5, 0.0);
                self.free_knot1.params.scale = xyz(s0, s0, 1.0);
                self.draw_textured_shape(&self.free_knot1, &self.ribbons_layer, TextureProgramType::NormalOne);

                let s1 = self.t(0.0, 1.0, self.knot_delays[1], dur, TimingType::EaseOut);
                self.free_knot2.params.position = xyz(-5.5, -14.5, 0.0);
                self.free_knot2.params.scale = xyz(-s1, s1, 1.0);
                self.draw_textured_shape(&self.free_knot2, &self.ribbons_layer, TextureProgramType::NormalOne);

                let s2 = self.t(0.0, 1.0, self.knot_delays[2], dur, TimingType::EaseOut);
                self.free_knot3.params.position = xyz(-5.5, -3.5, 0.0);
                self.free_knot3.params.scale = xyz(-s2, s2, 1.0);
                self.draw_textured_shape(&self.free_knot3, &self.ribbons_layer, TextureProgramType::NormalOne);

                let s3 = self.t(0.0, 1.0, self.knot_delays[3], dur, TimingType::EaseOut);
                self.free_knot3.params.position = xyz(5.5, -3.5, 0.0);
                self.free_knot3.params.scale = xyz(s3, s3, 1.0);
                self.draw_textured_shape(&self.free_knot3, &self.ribbons_layer, TextureProgramType::NormalOne);

                let a1 = -25.0f32;
                self.ribbon1.params.rotation = self.t_reversed(0.0, a1, 0.0, self.duration_const, TimingType::EaseOut);
                self.ribbon3.params.rotation = self.t_reversed(180.0, 180.0 + a1, 0.0, self.duration_const, TimingType::EaseOut);
                self.ribbon2.params.rotation = self.t_reversed(90.0, 90.0, 0.0, self.duration_const, TimingType::EaseOut);
                self.ribbon4.params.rotation = self.t_reversed(270.0, 270.0, 0.0, self.duration_const, TimingType::EaseOut);

                let k = 0.9f32;
                let a24 = self.t_reversed(1.0, 0.0, self.duration_const * 0.5, self.duration_const * 0.1, TimingType::Linear);
                self.ribbon2.params.alpha = a24;
                self.ribbon4.params.alpha = a24;

                let l1 = self.t_reversed(self.ribbon_length, 0.0, 0.0, self.duration_const * 0.9, TimingType::Linear)
                    - self.free_scroll_offset / 5.0 * 30.0;
                Self::change_ribbon(&mut self.ribbon1, l1);
                self.ribbon1.params.position.x = 0.0;
                self.draw_shape(&self.ribbon1, &self.ribbons_layer);

                let l2 = self.t_reversed(self.ribbon_length, 0.0, 0.0, self.duration_const * k, TimingType::Linear)
                    - self.free_scroll_offset / 5.0 * 22.0;
                Self::change_ribbon(&mut self.ribbon2, l2);
                self.ribbon2.params.position.y = self.scroll_offset * 15.0 - 9.0;
                self.draw_shape(&self.ribbon2, &self.ribbons_layer);

                let l3 = self.t_reversed(self.ribbon_length, 0.0, 0.0, self.duration_const * 0.9, TimingType::Linear);
                Self::change_ribbon(&mut self.ribbon3, l3);
                self.draw_shape(&self.ribbon3, &self.ribbons_layer);

                let l4 = self.t_reversed(self.ribbon_length, 0.0, 0.0, self.duration_const * k, TimingType::Linear);
                Self::change_ribbon(&mut self.ribbon4, l4);
                self.draw_shape(&self.ribbon4, &self.ribbons_layer);

                let inf_k = 1.3f32;
                mask_draw();
                let inf_a = self.t_reversed(0.0, 0.99, 0.0, self.duration_const * inf_k, TimingType::EaseOut);
                Self::change_infinity(&mut self.infinity, inf_a);
                let rot1 = self.t(0.0, -50.0, self.duration_const * 0.5, self.duration_const * 0.8, TimingType::EaseOut);
                let rot2 = self.t(0.0, -30.0, self.duration_const * 0.8, self.duration_const, TimingType::EaseOut);
                self.infinity.params.rotation = rot1;
                self.infinity.params.position.z = 1.0;
                self.infinity.params.position.y = -6.0;
                self.infinity.params.anchor = xyz(52.75, 23.5, 0.0);
                self.infinity.params.scale = xyz(1.025, 1.025, 1.0);
                self.draw_shape(&self.infinity, &self.main_matrix);
                self.infinity.params.scale = xyz(-1.025, -1.025, 1.0);
                self.draw_shape(&self.infinity, &self.main_matrix);

                normal_draw_through_mask();
                glEnable(GL_BLEND);
                glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
                self.powerful_infinity_white.params.rotation = rot1 + rot2;
                self.powerful_infinity_white.params.alpha = 1.0;
                self.powerful_infinity_white.params.position.y = -6.0;
                self.draw_textured_shape(&self.powerful_infinity_white, &self.main_matrix, TextureProgramType::NormalOne);
            }
        } else if self.current_page == 3 {
            if self.direct == 1 {
                self.ribbon1.params.position.x = 0.0;
                self.ribbon2.params.position.y = -9.0;
                self.ribbon3.params.position.x = 0.0;
                self.ribbon4.params.position.y = -9.0;
                normal_draw();
                glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
                let s = self.t(2.0, 1.0, 0.0, self.duration_const, TimingType::EaseOut);
                self.powerful_mask.params.scale = xyz(s, s, 1.0);
                self.draw_textured_shape(&self.powerful_mask, &self.main_matrix, TextureProgramType::NormalOne);

                glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
                self.ribbon_layer.rotation =
                    self.free_scroll_offset + self.t(360.0, 435.0, 0.0, self.duration_const * 0.8, TimingType::EaseOut);
                self.ribbon_layer.position.y = self.t(0.0, -8.0, 0.0, self.duration_const * 0.8, TimingType::EaseOut);
                self.ribbon_layer.anchor.y = self.t(0.0, -9.0, 0.0, self.duration_const * 0.8, TimingType::EaseOut);
                self.ribbons_layer = self.mat4x4_layer(&self.ribbon_layer, 1.0, 0.0);

                let a1 = -25.0f32;
                self.ribbon1.params.rotation = self.t(0.0, a1, 0.0, self.duration_const, TimingType::EaseOut);
                self.ribbon3.params.rotation = self.t(180.0, 180.0 + a1, 0.0, self.duration_const, TimingType::EaseOut);
                self.ribbon2.params.rotation = self.t(90.0, 90.0, 0.0, self.duration_const, TimingType::EaseOut);
                self.ribbon4.params.rotation = self.t(270.0, 270.0, 0.0, self.duration_const, TimingType::EaseOut);

                let k = 0.5f32;
                let a24 = self.t(1.0, 0.0, self.duration_const * k * 0.5, self.duration_const * k * 0.1, TimingType::Linear);
                self.ribbon2.params.alpha = a24;
                self.ribbon4.params.alpha = a24;

                let ribbon_k = if self.time > self.duration_const { 1.0 } else { 0.0 };
                let l1 = self.t(
                    self.ribbon_length - 8.0 * ribbon_k - self.free_scroll_offset / 5.0 * (30.0 - 8.0 * ribbon_k),
                    0.0,
                    0.0,
                    self.duration_const * 0.9,
                    TimingType::Linear,
                );
                Self::change_ribbon(&mut self.ribbon1, l1);
                self.draw_shape(&self.ribbon1, &self.ribbons_layer);

                let l2 = self.t(
                    self.ribbon_length - 10.0 * ribbon_k - self.free_scroll_offset / 5.0 * (22.0 - 10.0 * ribbon_k),
                    0.0,
                    0.0,
                    self.duration_const * k,
                    TimingType::Linear,
                );
                Self::change_ribbon(&mut self.ribbon2, l2);
                self.draw_shape(&self.ribbon2, &self.ribbons_layer);

                let l3 = self.t(self.ribbon_length, 0.0, 0.0, self.duration_const * 0.9, TimingType::Linear);
                Self::change_ribbon(&mut self.ribbon3, l3);
                self.draw_shape(&self.ribbon3, &self.ribbons_layer);

                let l4 = self.t(self.ribbon_length, 0.0, 0.0, self.duration_const * k, TimingType::Linear);
                Self::change_ribbon(&mut self.ribbon4, l4);
                self.draw_shape(&self.ribbon4, &self.ribbons_layer);
            } else {
                normal_draw();
                glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
                let s = self.t(2.0, 1.0, 0.0, self.duration_const, TimingType::EaseOut);
                self.powerful_mask.params.scale = xyz(s, s, 1.0);
                self.draw_textured_shape(&self.powerful_mask, &self.main_matrix, TextureProgramType::NormalOne);

                glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
                let ss = self.t(1.0, 2.0, 0.0, self.duration_const, TimingType::EaseOut);
                self.private_stroke.params.scale = xyz(ss, ss, 1.0);
                self.private_stroke.params.rotation = self.t(0.0, -90.0, 0.0, self.duration_const, TimingType::EaseOut);
                self.private_stroke.params.alpha = self.t(1.0, 0.0, 0.0, self.duration_const, TimingType::Linear);
                let py = self.t(0.0, -6.0, 0.0, self.duration_const, TimingType::EaseOut);
                self.private_stroke.params.position = xyz(0.0, py, 0.0);
                let stroke_sz = self.t_reversed(126.0, 126.0, 0.0, self.duration_const, TimingType::EaseOut);
                Self::change_rounded_rectangle_stroked(&mut self.private_stroke, csize(stroke_sz, stroke_sz), stroke_sz / 2.0);
                self.draw_shape(&self.private_stroke, &self.main_matrix);
            }

            let inf_k = 1.1f32;
            if self.time < self.duration_const * inf_k - 0.025 {
                mask_draw();
                let inf_a = self.t(0.0, 0.99, 0.0, self.duration_const * inf_k, TimingType::Linear);
                Self::change_infinity(&mut self.infinity, inf_a);
                self.infinity.params.rotation = 0.0;
                self.infinity.params.position.z = 1.0;
                self.infinity.params.position.y = -6.0;
                self.infinity.params.anchor = xyz(52.75, 23.5, 0.0);
                self.infinity.params.scale = xyz(1.025, 1.025, 1.0);
                self.draw_shape(&self.infinity, &self.main_matrix);
                self.infinity.params.scale = xyz(-1.025, -1.025, 1.0);
                self.draw_shape(&self.infinity, &self.main_matrix);

                normal_draw_through_mask();
                glEnable(GL_BLEND);
                glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
                self.powerful_infinity_white.params.rotation = 0.0;
                self.powerful_infinity_white.params.alpha = 1.0;
                self.powerful_infinity_white.params.position.y = -6.0;
                self.draw_textured_shape(&self.powerful_infinity_white, &self.main_matrix, TextureProgramType::NormalOne);
            } else {
                normal_draw();
                glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
                self.powerful_infinity.params.position.y = -6.0;
                self.powerful_infinity.params.alpha = 1.0;
                self.draw_textured_shape(&self.powerful_infinity, &self.main_matrix, TextureProgramType::NormalOne);
            }
        } else if self.current_page == 4 {
            self.private_stroke.params.scale = xyz(1.0, 1.0, 1.0);
            self.private_scroll_offset = self.scroll_offset * 5.0;
            normal_draw();
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            let s = self.t(1.0, 2.0, 0.0, self.duration_const, TimingType::EaseOut);
            if s < 1.5 {
                self.powerful_mask.params.scale = xyz(s, s, 1.0);
            }
            self.scale = s;
            let rot_dur = if self.direct == 1 {
                self.t(-90.0, 0.0, 0.0, self.duration_const, TimingType::EaseOut)
            } else {
                self.t(90.0, 0.0, 0.0, self.duration_const * private_back_k, TimingType::EaseOut)
            };
            self.private_layer.rotation = self.private_scroll_offset + rot_dur;
            self.private_matrix = self.mat4x4_layer(&self.private_layer, 1.0, 0.0);

            if self.direct == 1 {
                glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
                self.powerful_infinity.params.position.y = -6.0;
                self.powerful_infinity.params.alpha =
                    self.t(1.0, 0.0, 0.0, self.duration_const * 0.25, TimingType::EaseIn);
                self.draw_textured_shape(&self.powerful_infinity, &self.main_matrix, TextureProgramType::NormalOne);

                glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
                let ds = self.t(0.5, 1.0, 0.0, self.duration_const, TimingType::EaseOut);
                self.private_door.params.scale = xyz(ds, ds, 1.0);
                self.private_door.params.alpha = self.t(0.0, 1.0, 0.0, self.duration_const, TimingType::EaseOut);
                self.draw_textured_shape(&self.private_door, &self.main_matrix, TextureProgramType::NormalOne);

                glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
                self.private_stroke.params.rotation = self.private_scroll_offset;
                self.private_stroke.params.alpha = 1.0;
                self.private_stroke.params.position = xyz(0.0, 0.0, 0.0);
                let ss = self.t(63.0, 126.0, 0.0, self.duration_const, TimingType::EaseOut);
                Self::change_rounded_rectangle_stroked(&mut self.private_stroke, csize(ss, ss), ss / 2.0);
                self.draw_shape(&self.private_stroke, &self.main_matrix);

                glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
                let ks = self.t(0.5, 1.0, 0.0, self.duration_const, TimingType::EaseOut);
                self.private_keyhole_body.params.rotation = self.private_scroll_offset;
                self.private_keyhole_body.params.scale = xyz(ks, ks, 1.0);
                self.private_keyhole_body.params.alpha = self.t(0.0, 1.0, 0.0, self.duration_const, TimingType::EaseOut);
                let screw_a = self.t(0.0, 1.0, 0.0, self.duration_const, TimingType::Linear);
                self.draw_safe(0, 1.0, screw_a);
            } else {
                let dur = self.duration_const * private_back_k;
                glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
                let ds = self.t(0.5, 1.0, 0.0, dur, TimingType::EaseOut);
                self.private_door.params.scale = xyz(ds, ds, 1.0);
                self.private_door.params.alpha = self.t(0.0, 1.0, 0.0, dur, TimingType::EaseOut);
                self.draw_textured_shape(&self.private_door, &self.main_matrix, TextureProgramType::NormalOne);

                glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
                self.private_stroke.params.rotation = self.private_scroll_offset;
                self.private_stroke.params.alpha = self.t(0.0, 1.0, 0.0, self.duration_const * 0.25, TimingType::Linear);
                self.private_stroke.params.position = xyz(0.0, 0.0, 0.0);
                let ss = self.t(63.0, 126.0, 0.0, dur, TimingType::EaseOut);
                Self::change_rounded_rectangle_stroked(&mut self.private_stroke, csize(ss, ss), ss / 2.0);
                self.draw_shape(&self.private_stroke, &self.main_matrix);

                glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
                let ks = self.t(0.5, 1.0, 0.0, dur, TimingType::EaseOut);
                self.private_keyhole_body.params.rotation = self.private_scroll_offset;
                self.private_keyhole_body.params.scale = xyz(ks, ks, 1.0);
                self.private_keyhole_body.params.alpha = self.t(0.0, 1.0, 0.0, dur, TimingType::EaseOut);

                if self.time < self.duration_const * 0.4 {
                    self.cloud_cover.params.position.y =
                        self.t_reversed(109.0, 59.0, self.duration_const * 0.8 * private_back_k, dur, TimingType::EaseOut);
                    self.draw_shape(&self.cloud_cover, &self.main_matrix);
                }
                let a = self.t(0.0, 1.0, 0.0, dur, TimingType::Linear);
                let screw_a = self.t(0.0, 1.0, 0.0, self.duration_const, TimingType::Linear);
                self.draw_safe(0, a, screw_a);
            }
        } else if self.current_page == 5 {
            let private_fade_k = 0.5f32;
            normal_draw();

            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            self.scale = 1.0;
            self.private_door.params.scale = xyz(1.0, 1.0, 1.0);
            self.private_door.params.alpha = self.t(1.0, 0.0, 0.0, self.duration_const * private_fade_k * 0.5, TimingType::EaseOut);
            self.draw_textured_shape(&self.private_door, &self.main_matrix, TextureProgramType::NormalOne);

            glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
            self.private_stroke.params.rotation = self.private_scroll_offset;
            self.private_stroke.params.alpha =
                self.t(1.0, 0.0, 0.0, self.duration_const * private_fade_k * 0.5, TimingType::EaseOut);
            let ss = self.t(122.0, self.r2 * 2.0, 0.0, self.duration_const, TimingType::EaseOut);
            Self::change_rounded_rectangle_stroked(&mut self.private_stroke, csize(ss, ss), ss / 2.0);
            self.draw_shape(&self.private_stroke, &self.main_matrix);

            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            self.private_keyhole_body.params.rotation = self.private_scroll_offset;
            self.private_keyhole_body.params.scale = xyz(1.0, 1.0, 1.0);
            self.private_keyhole_body.params.alpha =
                self.t(1.0, 0.0, 0.0, self.duration_const * private_fade_k * 0.5, TimingType::EaseOut);
            self.private_layer.rotation = self.private_scroll_offset;
            let s_mat = self.t(1.0, 0.9, 0.0, self.duration_const * private_fade_k, TimingType::EaseOut);
            self.private_matrix = self.mat4x4_layer(&self.private_layer, s_mat, 0.0);
            self.cloud_cover.params.position.y = self.t(109.0, 59.0, 0.0, self.duration_const, TimingType::EaseOut);
            self.draw_shape(&self.cloud_cover, &self.main_matrix);
        }

        self.prev_page = self.current_page;
    }

    #[cfg(target_os = "android")]
    unsafe fn set_background_color(&mut self, r: f32, g: f32, b: f32, a: f32) {
        self.background_color = [r, g, b, a];
        Self::replace_shape(&mut self.cloud_cover, Self::create_rectangle(csize(240.0, 100.0), self.background_color));
        self.cloud_cover.params.anchor.y = -50.0;

        let prev_params = self.powerful_mask.params;
        Self::replace_textured_shape(
            &mut self.powerful_mask,
            Self::create_textured_rectangle(csize(200.0, 200.0), self.powerful_mask_texture),
        );
        self.powerful_mask.params = prev_params;

        Self::replace_textured_shape(
            &mut self.telegram_mask,
            Self::create_textured_rectangle(csize(200.0, 150.0), self.telegram_mask_texture),
        );
    }
}

// ---------------------------------------------------------------------------
// JNI Exports matching `org.telegram.messenger.Intro`
// ---------------------------------------------------------------------------

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Intro_setBackgroundColor(
    _env: JNIEnv,
    _class: JClass,
    r: jfloat,
    g: jfloat,
    b: jfloat,
    a: jfloat,
) {
    if let Ok(mut eng) = engine_lock().lock() {
        unsafe { eng.set_background_color(r, g, b, a) };
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Intro_onDrawFrame(
    _env: JNIEnv,
    _class: JClass,
    delta_ms: jint,
) {
    if let Ok(mut eng) = engine_lock().lock() {
        unsafe { eng.on_draw_frame(delta_ms) };
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Intro_setScrollOffset(
    _env: JNIEnv,
    _class: JClass,
    a_offset: jfloat,
) {
    if let Ok(mut eng) = engine_lock().lock() {
        eng.scroll_offset = a_offset;
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Intro_setPage(
    _env: JNIEnv,
    _class: JClass,
    page: jint,
) {
    if let Ok(mut eng) = engine_lock().lock() {
        if eng.current_page != page {
            eng.prev_page = eng.current_page;
            eng.current_page = page;
            eng.direct = if eng.current_page > eng.prev_page { 1 } else { 0 };
            eng.date0 = eng.date;
            eng.time = 0.0;
        }
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Intro_setDate(
    _env: JNIEnv,
    _class: JClass,
    a: jfloat,
) {
    if let Ok(mut eng) = engine_lock().lock() {
        eng.date = a;
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Intro_setIcTextures(
    _env: JNIEnv,
    _class: JClass,
    a_ic_bubble_dot: jint,
    a_ic_bubble: jint,
    a_ic_cam_lens: jint,
    a_ic_cam: jint,
    a_ic_pencil: jint,
    a_ic_pin: jint,
    a_ic_smile_eye: jint,
    a_ic_smile: jint,
    a_ic_videocam: jint,
) {
    if let Ok(mut eng) = engine_lock().lock() {
        eng.ic_bubble_dot_texture = a_ic_bubble_dot as u32;
        eng.ic_bubble_texture = a_ic_bubble as u32;
        eng.ic_cam_lens_texture = a_ic_cam_lens as u32;
        eng.ic_cam_texture = a_ic_cam as u32;
        eng.ic_pencil_texture = a_ic_pencil as u32;
        eng.ic_pin_texture = a_ic_pin as u32;
        eng.ic_smile_eye_texture = a_ic_smile_eye as u32;
        eng.ic_smile_texture = a_ic_smile as u32;
        eng.ic_videocam_texture = a_ic_videocam as u32;
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Intro_setTelegramTextures(
    _env: JNIEnv,
    _class: JClass,
    a_telegram_sphere: jint,
    a_telegram_plane: jint,
    a_telegram_mask: jint,
) {
    if let Ok(mut eng) = engine_lock().lock() {
        eng.telegram_sphere_texture = a_telegram_sphere as u32;
        eng.telegram_plane_texture = a_telegram_plane as u32;
        eng.telegram_mask_texture = a_telegram_mask as u32;
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Intro_setFastTextures(
    _env: JNIEnv,
    _class: JClass,
    a_fast_body: jint,
    a_fast_spiral: jint,
    a_fast_arrow: jint,
    a_fast_arrow_shadow: jint,
) {
    if let Ok(mut eng) = engine_lock().lock() {
        eng.fast_body_texture = a_fast_body as u32;
        eng.fast_spiral_texture = a_fast_spiral as u32;
        eng.fast_arrow_texture = a_fast_arrow as u32;
        eng.fast_arrow_shadow_texture = a_fast_arrow_shadow as u32;
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Intro_setFreeTextures(
    _env: JNIEnv,
    _class: JClass,
    a_knot_up: jint,
    a_knot_down: jint,
) {
    if let Ok(mut eng) = engine_lock().lock() {
        eng.free_knot_up_texture = a_knot_up as u32;
        eng.free_knot_down_texture = a_knot_down as u32;
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Intro_setPowerfulTextures(
    _env: JNIEnv,
    _class: JClass,
    a_powerful_mask: jint,
    a_powerful_star: jint,
    a_powerful_infinity: jint,
    a_powerful_infinity_white: jint,
) {
    if let Ok(mut eng) = engine_lock().lock() {
        eng.powerful_mask_texture = a_powerful_mask as u32;
        eng.powerful_star_texture = a_powerful_star as u32;
        eng.powerful_infinity_texture = a_powerful_infinity as u32;
        eng.powerful_infinity_white_texture = a_powerful_infinity_white as u32;
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Intro_setPrivateTextures(
    _env: JNIEnv,
    _class: JClass,
    a_private_door: jint,
    a_private_screw: jint,
) {
    if let Ok(mut eng) = engine_lock().lock() {
        eng.private_door_texture = a_private_door as u32;
        eng.private_screw_texture = a_private_screw as u32;
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Intro_onSurfaceCreated(
    _env: JNIEnv,
    _class: JClass,
) {
    if let Ok(mut eng) = engine_lock().lock() {
        unsafe { eng.on_surface_created() };
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Intro_onSurfaceChanged(
    _env: JNIEnv,
    _class: JClass,
    a_width_px: jint,
    a_height_px: jint,
    a_scale_factor: jfloat,
    a1: jint,
) {
    if let Ok(mut eng) = engine_lock().lock() {
        unsafe { eng.on_surface_changed(a_width_px, a_height_px, a_scale_factor, a1) };
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn intro_timing_and_matrix_math_work() {
        let mut eng = IntroEngine::default();
        assert_eq!(eng.timing(0.0, TimingType::EaseOut), 0.0);
        assert_eq!(eng.timing(1.0, TimingType::EaseOut), 1.0);
        let mid = eng.timing(0.5, TimingType::EaseInEaseOut);
        assert!((mid - 0.5).abs() < 0.05);

        let m = mat4x4_plain(1080, 1920);
        assert!((m[3][3] - 540.0).abs() < 1e-4);
        let sm = mat4x4_stars(1080, 1920, 0, 2.0);
        assert!(sm[0][0] > 0.0);

        let mut layer = LayerParams::default();
        layer.rotation = 30.0;
        eng.main_matrix = m;
        let out_m = eng.mat4x4_layer(&layer, 1.0, 0.25);
        assert!(out_m[3][3].abs() > 0.0);
    }

    #[test]
    fn intro_geometry_generators_produce_valid_buffers() {
        let mut eng = IntroEngine::default();
        let rr = IntroEngine::create_rounded_rectangle(csize(100.0, 60.0), 12.0, 4, [1.0; 4]);
        assert_eq!(rr.num_points, 26);

        let rr_str = IntroEngine::create_rounded_rectangle_stroked(csize(120.0, 120.0), 20.0, 6.0, 4, [1.0; 4]);
        assert_eq!(rr_str.num_points, 50);

        let seg = IntroEngine::create_segmented_square(58.5, 0.2, 2.5, 1);
        assert_eq!(seg.num_points, 7);

        let inf = IntroEngine::create_infinity(11.7, 0.99, 16, [1.0; 4]);
        assert_eq!(inf.num_points, 34);
        assert_ne!(inf.data[0].x, inf.data[1].x);

        let star_pos = eng.star_create_position(-500.0);
        assert_eq!(star_pos.z, -500.0);

        let mut old = IntroEngine::create_circle(10.0, 12, [1.0; 4]);
        let next = IntroEngine::create_ribbon(50.0, [1.0; 4]);
        IntroEngine::replace_shape(&mut old, next);
        assert_eq!(old.num_points, 4);

        let mut old_t = IntroEngine::create_textured_rectangle(csize(10.0, 10.0), 1);
        IntroEngine::replace_textured_shape(&mut old_t, IntroEngine::create_rectangle(csize(1.0, 1.0), [0.0; 4]).into_empty_textured());
    }
}

impl Shape {
    #[cfg(test)]
    fn into_empty_textured(self) -> TexturedShape {
        TexturedShape {
            texture: 0,
            data: self.data,
            buffer: self.buffer,
            num_points: self.num_points,
            params: self.params,
        }
    }
}
