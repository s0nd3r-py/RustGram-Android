use std::ops::{Deref, DerefMut};

use crate::pet_sprites::{
    SpriteFrame, BASE_PALETTE, DANCE_SEQUENCE, FRAMES, FRAME_BLINK, FRAME_IDLE, FRAME_LOOK_DOWN,
    FRAME_PARACHUTE_OPEN, FRAME_PARACHUTE_UNFURL, FRAME_PARTICLE_EXCL, FRAME_PARTICLE_HEART,
    FRAME_PARTICLE_NOTE, FRAME_PARTICLE_SPARKLE, FRAME_PARTICLE_STEAM, FRAME_PARTICLE_Z_BIG,
    FRAME_PARTICLE_Z_SMALL, FRAME_PROP_COFFEE, FRAME_PROP_GLASSES, FRAME_PROP_MAGNIFIER,
    FRAME_PROP_PAGE, FRAME_SLEEP, FRAME_UMBRELLA, IDX_HIGHLIGHT, IDX_PRIMARY, IDX_SHADE,
    JUMP_SEQUENCE, LAPTOP_SEQUENCE, NIGHTCAP_SEQUENCE, SPANS, WALK_SEQUENCE, WAVE_SEQUENCE,
};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum PetAnimationState {
    Idle = 0,
    Walk = 1,
    Jump = 2,
    Fall = 3,
    Parachute = 4,
    Sleep = 5,
    Dance = 6,
    Wave = 7,
    Inspect = 8,    // Sweeping magnifying glass across the message
    Read = 9,       // Wearing glasses & holding a page
    Laptop = 10,    // Typing on laptop
    Coffee = 11,    // Sipping warm steaming pixel coffee
    Carried = 12,   // Grabbed/dragged by user finger
    Spin = 13,      // Celebration mid-air flip
    Stretch = 14,   // Cozy squash & stretch pose
    Peek = 15,      // Curious look left & right
    Celebrate = 16, // Happy hop dance with hearts & notes
    #[allow(dead_code)]
    Social = 17,    // Communicating/playing with companion Clawd
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum PetPaletteMode {
    Classic = 0,
    RustOrange = 1,
    ThemeAccent = 2,
    SoftGreen = 3,
}

#[derive(Clone, Copy, Debug, Default)]
pub struct PlatformBubble {
    pub id: i32,
    pub left: f32,
    pub top: f32,
    pub right: f32,
    pub bottom: f32,
}

#[derive(Clone, Copy, Debug, Default)]
struct FloatingParticle {
    active: bool,
    kind: u8, // 0=heart, 1=z_big, 2=z_small, 3=excl, 4=note, 5=sparkle, 6=steam
    x: f32,
    y: f32,
    vx: f32,
    vy: f32,
    age: f32,
    lifetime: f32,
    phase: f32,
}

#[derive(Clone, Copy, Debug, Default)]
pub struct PetShadow {
    pub cx: f32,
    pub cy: f32,
    pub rx: f32,
    pub ry: f32,
    pub alpha: i32,
}

#[derive(Clone, Copy, Debug, Default)]
pub struct PetStepOutput {
    pub rect_count: usize,
    pub hit_left: f32,
    pub hit_top: f32,
    pub hit_right: f32,
    pub hit_bottom: f32,
    pub state: i32,
    pub is_settled: bool,
    pub shadow: PetShadow,
    pub companion_visible: bool,
    pub companion_hit_left: f32,
    pub companion_hit_top: f32,
    pub companion_hit_right: f32,
    pub companion_hit_bottom: f32,
    pub companion_shadow: PetShadow,
    pub primary_facing_left: bool,
    pub companion_facing_left: bool,
    pub companion_state: i32,
    pub primary_center_x: f32,
    pub primary_bottom_y: f32,
    pub primary_scale_y: f32,
    pub companion_center_x: f32,
    pub companion_bottom_y: f32,
    pub companion_scale_y: f32,
}

#[derive(Clone, Copy, Debug, Default)]
struct ActorRenderResult {
    hit_left: f32,
    hit_top: f32,
    hit_right: f32,
    hit_bottom: f32,
    shadow: PetShadow,
    is_settled: bool,
    body_center_x: f32,
    body_bottom_y: f32,
    body_scale_y: f32,
}

pub struct PetActor {
    pub initialized: bool,
    pub anchored_to_bubble: bool,
    pub standing_bubble_id: i32,
    pub x: f32,
    pub y: f32,
    pub vx: f32,
    pub vy: f32,
    pub facing_left: bool,
    pub grounded: bool,
    pub state: PetAnimationState,
    pub fall_distance: f32,
    pub use_umbrella: bool,
    pub state_timer: f32,
    anim_timer: f32,
    anim_index: usize,
    blink_timer: f32,
    is_blinking: bool,
    sleep_idle_timer: f32,
    pub patrol_timer: f32,
    standing_left: f32,
    standing_right: f32,
    standing_y: f32,
    particle_timer: f32,
    parachute_timer: f32,
    inspect_phase: f32,
    inspect_excl_emitted: bool,
    effect_phase: f32,
    appear_progress: f32,
    last_px: f32,
    remote_target: Option<(f32, f32)>,
    remote_vel: (f32, f32),
    remote_age_sec: f32,
    particles: [FloatingParticle; 12],
    rng: u32,
}

impl PetActor {
    pub fn new(seed: u32) -> Self {
        Self {
            initialized: false,
            anchored_to_bubble: false,
            standing_bubble_id: 0,
            x: 0.0,
            y: 0.0,
            vx: 0.0,
            vy: 0.0,
            facing_left: false,
            grounded: false,
            state: PetAnimationState::Idle,
            fall_distance: 0.0,
            use_umbrella: false,
            state_timer: 0.0,
            anim_timer: 0.0,
            anim_index: 0,
            blink_timer: 2.4,
            is_blinking: false,
            sleep_idle_timer: 0.0,
            patrol_timer: 1.5,
            standing_left: 0.0,
            standing_right: 0.0,
            standing_y: 0.0,
            particle_timer: 0.0,
            parachute_timer: 0.0,
            inspect_phase: 0.0,
            inspect_excl_emitted: false,
            effect_phase: 0.0,
            appear_progress: 1.0,
            last_px: 2.0,
            remote_target: None,
            remote_vel: (0.0, 0.0),
            remote_age_sec: 0.0,
            particles: [FloatingParticle::default(); 12],
            rng: if seed == 0 { 0x6D2B_79F5 } else { seed },
        }
    }

    pub fn next_rand_u32(&mut self) -> u32 {
        let mut x = self.rng;
        x ^= x << 13;
        x ^= x >> 17;
        x ^= x << 5;
        self.rng = if x == 0 { 0x6D2B_79F5 } else { x };
        self.rng
    }

    pub fn rand_f32(&mut self) -> f32 {
        (self.next_rand_u32() & 0x00FF_FFFF) as f32 / 16_777_216.0
    }

    pub fn spawn_particle(&mut self, kind: u8, px: f32, py: f32) {
        let mut free_idx = None;
        for (i, slot) in self.particles.iter().enumerate() {
            if !slot.active {
                free_idx = Some(i);
                break;
            }
        }
        let Some(idx) = free_idx else {
            return;
        };
        let jitter = (self.rand_f32() - 0.5) * 16.0;
        let vx = if kind == 3 {
            0.0
        } else {
            (self.rand_f32() - 0.5) * 24.0
        };
        let vy = match kind {
            0 | 4 => -52.0 - self.rand_f32() * 24.0,
            3 => -36.0,
            5 => -40.0 - self.rand_f32() * 18.0,
            6 => -18.0 - self.rand_f32() * 10.0,
            _ => -26.0 - self.rand_f32() * 14.0,
        };
        let phase = self.rand_f32() * std::f32::consts::TAU;
        let slot = &mut self.particles[idx];
        slot.active = true;
        slot.kind = kind;
        slot.x = px + jitter;
        slot.y = py;
        slot.vx = vx;
        slot.vy = vy;
        slot.age = 0.0;
        slot.lifetime = match kind {
            0 | 4 => 1.15,
            3 => 0.85,
            5 => 0.90,
            6 => 1.10,
            _ => 1.65,
        };
        slot.phase = phase;
    }

    fn update_particles(&mut self, dt: f32) {
        for slot in &mut self.particles {
            if !slot.active {
                continue;
            }
            slot.age += dt;
            if slot.age >= slot.lifetime {
                slot.active = false;
                continue;
            }
            slot.phase += dt * 4.0;
            let sway = if slot.kind == 3 { 0.0 } else { slot.phase.sin() * 9.0 };
            slot.x += (slot.vx + sway) * dt;
            slot.y += slot.vy * dt;
        }
    }

    pub fn on_drag_start(&mut self, px_x: f32, px_y: f32) {
        self.state = PetAnimationState::Carried;
        self.grounded = false;
        self.anchored_to_bubble = false;
        self.standing_bubble_id = 0;
        self.vx = 0.0;
        self.vy = 0.0;
        self.fall_distance = 0.0;
        self.sleep_idle_timer = 0.0;
        self.is_blinking = false;
        self.appear_progress = 1.0;
        self.x = px_x;
        self.y = px_y + 10.0 * self.last_px.max(1.5);
        self.anim_index = 0;
        self.anim_timer = 0.0;
    }

    pub fn on_drag_move(&mut self, px_x: f32, px_y: f32) {
        if self.state != PetAnimationState::Carried {
            self.state = PetAnimationState::Carried;
        }
        let dx = px_x - self.x;
        if dx.abs() > 0.5 {
            self.facing_left = dx < 0.0;
        }
        self.x = px_x;
        self.y = px_y + 10.0 * self.last_px.max(1.5);
        self.grounded = false;
        self.anchored_to_bubble = false;
        self.vx = 0.0;
        self.vy = 0.0;
    }

    pub fn on_drag_end(&mut self, vel_x: f32, vel_y: f32) {
        let scale = self.last_px.max(1.5);
        let max_v = 720.0 * scale;
        self.vx = vel_x.clamp(-max_v, max_v);
        self.vy = vel_y.clamp(-max_v, max_v);
        if self.vx.abs() > 12.0 {
            self.facing_left = self.vx < 0.0;
        }
        self.grounded = false;
        self.anchored_to_bubble = false;
        self.standing_bubble_id = 0;
        self.fall_distance = 0.0;
        self.parachute_timer = 0.0;
        self.use_umbrella = (self.next_rand_u32() & 1) == 1;
        self.state = if vel_x.hypot(vel_y) > 360.0 {
            self.spawn_particle(5, self.x, self.y - 16.0 * scale);
            PetAnimationState::Spin
        } else {
            PetAnimationState::Jump
        };
    }

    pub fn on_tap(&mut self) {
        let px = self.last_px.max(1.5);
        self.sleep_idle_timer = 0.0;
        self.is_blinking = false;
        self.appear_progress = 1.0;
        self.state = PetAnimationState::Dance;
        self.state_timer = 2.6;
        self.anim_index = 0;
        self.anim_timer = 0.0;
        self.particle_timer = 0.0;
        self.vx = 0.0;
        for i in 0..3 {
            let offset_x = (i as f32 - 1.0) * 10.0 * px;
            self.spawn_particle(if i == 1 { 4 } else { 0 }, self.x + offset_x, self.y - 18.0 * px);
        }
    }

    fn trigger_spin_celebration(&mut self) {
        let px = self.last_px.max(1.5);
        self.grounded = false;
        self.anchored_to_bubble = false;
        self.standing_bubble_id = 0;
        self.vy = -250.0 * px;
        self.vx = if self.facing_left { -35.0 * px } else { 35.0 * px };
        self.state = PetAnimationState::Spin;
        self.fall_distance = 0.0;
        self.parachute_timer = 0.0;
        self.spawn_particle(0, self.x - 6.0 * px, self.y - 22.0 * px);
        self.spawn_particle(4, self.x + 6.0 * px, self.y - 24.0 * px);
        self.spawn_particle(5, self.x, self.y - 26.0 * px);
    }

    fn snap_to_floor(&mut self, vw: f32, floor_y: f32, px: f32) {
        self.y = floor_y;
        self.standing_bubble_id = 0;
        self.standing_left = 10.0 * px;
        self.standing_right = (vw - 10.0 * px).max(20.0 * px);
        self.standing_y = floor_y;
        self.anchored_to_bubble = false;
        self.grounded = true;
        self.vx = 0.0;
        self.vy = 0.0;
        self.fall_distance = 0.0;
        self.x = safe_clamp(self.x, self.standing_left + 10.0 * px, self.standing_right - 10.0 * px);
    }

    fn launch_jump_to(&mut self, target_x: f32, target_y: f32, target_bubble_id: i32, px: f32, gravity: f32) {
        let apex_clearance = 22.0 * px;
        let peak_y = self.y.min(target_y) - apex_clearance;
        let up_dist = (self.y - peak_y).max(12.0 * px);
        let vy0 = -(2.0 * gravity * up_dist).sqrt();
        let t_up = -vy0 / gravity;
        let down_dist = (target_y - peak_y).max(8.0 * px);
        let t_down = (2.0 * down_dist / gravity).sqrt();
        let flight_t = (t_up + t_down).max(0.18);

        self.vx = (target_x - self.x) / flight_t;
        self.vy = vy0;
        self.facing_left = self.vx < 0.0;
        self.grounded = false;
        self.anchored_to_bubble = false;
        self.standing_bubble_id = if target_bubble_id != 0 { 0 } else { self.standing_bubble_id };
        self.fall_distance = 0.0;
        self.parachute_timer = 0.0;
        self.use_umbrella = (self.next_rand_u32() & 1) == 1;
        self.state = PetAnimationState::Jump;
        self.anim_index = 0;
        self.anim_timer = 0.0;
        self.sleep_idle_timer = 0.0;
    }

    fn pick_spawn(&mut self, bubbles: &[PlatformBubble], vw: f32, top_y: f32, floor_y: f32, px: f32, prefer_right: bool) {
        let min_w = 24.0 * px;
        let preferred_y = top_y + (floor_y - top_y) * if prefer_right { 0.48 } else { 0.36 };

        let mut best_clear: Option<(usize, f32, f32)> = None;
        let mut best_any: Option<(usize, f32, f32)> = None;

        for (i, b) in bubbles.iter().enumerate() {
            if (b.right - b.left) < min_w || (b.bottom - b.top) < 8.0 * px {
                continue;
            }
            if b.top < top_y + 22.0 * px || b.top > floor_y - 6.0 * px {
                continue;
            }
            let dist = (b.top - preferred_y).abs();
            let ru = self.rand_f32();
            if let Some(spot_x) = PetWorldState::find_clear_spot_on_bubble(bubbles, i, vw, px, ru) {
                if best_clear.map_or(true, |cur| dist < cur.2) {
                    best_clear = Some((i, spot_x, dist));
                }
            }
            let right_edge = (vw - 14.0 * px).max(14.0 * px);
            let fallback_x = safe_clamp((b.left + b.right) * 0.5, 14.0 * px, right_edge);
            if best_any.map_or(true, |cur| dist < cur.2) {
                best_any = Some((i, fallback_x, dist));
            }
        }

        if let Some((idx, sx, _)) = best_clear.or(best_any) {
            let b = bubbles[idx];
            self.x = sx;
            self.y = b.top;
            self.standing_bubble_id = b.id;
            self.standing_left = b.left;
            self.standing_right = b.right;
            self.standing_y = b.top;
            self.anchored_to_bubble = true;
            self.state = PetAnimationState::Inspect;
            self.state_timer = 3.2;
            self.inspect_phase = 0.0;
            self.inspect_excl_emitted = false;
        } else {
            self.x = (vw * if prefer_right { 0.68 } else { 0.36 }).max(16.0 * px);
            self.snap_to_floor(vw, floor_y, px);
            self.state = PetAnimationState::Wave;
            self.state_timer = 1.1;
        }
        self.vx = 0.0;
        self.vy = 0.0;
        self.grounded = true;
        self.anim_index = 0;
        self.anim_timer = 0.0;
        self.patrol_timer = 2.4;
        self.sleep_idle_timer = 0.0;
        self.appear_progress = 1.0;
        self.initialized = true;
    }

    fn find_landing_bubble(&self, bubbles: &[PlatformBubble], x: f32, prev_y: f32, next_y: f32, top_y: f32, floor_y: f32, px: f32) -> Option<PlatformBubble> {
        let pad = 6.0 * px;
        let tol = 10.0 * px;
        let mut hit: Option<(usize, PlatformBubble)> = None;
        for (i, &b) in bubbles.iter().enumerate() {
            if (b.right - b.left) < 20.0 * px || (b.bottom - b.top) < 8.0 * px {
                continue;
            }
            if b.top < top_y + 22.0 * px || b.top > floor_y - 4.0 * px {
                continue;
            }
            if x >= b.left + pad && x <= b.right - pad && prev_y <= b.top + tol && next_y >= b.top {
                let is_clear = PetWorldState::spot_has_clear_headroom(bubbles, i, x, px);
                if let Some((best_i, best_b)) = hit {
                    let best_clear = PetWorldState::spot_has_clear_headroom(bubbles, best_i, x, px);
                    if (is_clear && !best_clear) || (is_clear == best_clear && b.top < best_b.top) {
                        hit = Some((i, b));
                    }
                } else {
                    hit = Some((i, b));
                }
            }
        }
        hit.map(|(_, b)| b)
    }

    fn try_jump_to_bubble(&mut self, bubbles: &[PlatformBubble], viewport_w: f32, top_y: f32, floor_y: f32, px: f32, gravity: f32) -> bool {
        let mut clear_candidates = [(0usize, 0.0f32); 16];
        let mut clear_count = 0usize;
        let mut any_candidates = [(0usize, 0.0f32); 16];
        let mut any_count = 0usize;
        let max_jump_dy = (floor_y - top_y).min(240.0 * (px / 2.5).max(1.0));
        for (i, b) in bubbles.iter().enumerate() {
            if (b.right - b.left) < 24.0 * px || (b.bottom - b.top) < 8.0 * px {
                continue;
            }
            if b.top < top_y + 22.0 * px || b.top > floor_y - 6.0 * px {
                continue;
            }
            if b.id != 0 && b.id == self.standing_bubble_id {
                continue;
            }
            if (b.top - self.y).abs() < 12.0 * px && self.x >= b.left && self.x <= b.right {
                continue;
            }
            if (b.top - self.y).abs() <= max_jump_dy {
                let ru = self.rand_f32();
                if let Some(spot_x) = PetWorldState::find_clear_spot_on_bubble(bubbles, i, viewport_w, px, ru) {
                    if clear_count < clear_candidates.len() {
                        clear_candidates[clear_count] = (i, spot_x);
                        clear_count += 1;
                    }
                }
                if any_count < any_candidates.len() {
                    let margin = 12.0 * px;
                    let lo = (b.left + margin).min((b.left + b.right) * 0.5);
                    let hi = (b.right - margin).max((b.left + b.right) * 0.5);
                    any_candidates[any_count] = (i, lo + (hi - lo) * ru);
                    any_count += 1;
                }
            }
        }

        let (chosen_idx, target_x) = if clear_count > 0 {
            clear_candidates[(self.next_rand_u32() as usize) % clear_count]
        } else if any_count > 0 {
            any_candidates[(self.next_rand_u32() as usize) % any_count]
        } else {
            return false;
        };

        let target = bubbles[chosen_idx];
        self.launch_jump_to(target_x, target.top, target.id, px, gravity);
        self.standing_bubble_id = 0;
        true
    }

    fn choose_next_action(&mut self, bubbles: &[PlatformBubble], vw: f32, top_y: f32, floor_y: f32, px: f32, gravity: f32) {
        let on_real_bubble = self.anchored_to_bubble;
        let roll = self.next_rand_u32() % 100;
        self.sleep_idle_timer = 0.0;
        self.effect_phase = 0.0;

        if on_real_bubble && roll < 18 {
            self.state = PetAnimationState::Inspect;
            self.state_timer = 3.0 + self.rand_f32() * 1.6;
            self.inspect_phase = 0.0;
            self.inspect_excl_emitted = false;
            self.vx = 0.0;
        } else if on_real_bubble && roll < 30 {
            self.state = PetAnimationState::Read;
            self.state_timer = 3.2 + self.rand_f32() * 1.4;
            self.vx = 0.0;
        } else if roll < 42 {
            self.state = PetAnimationState::Coffee;
            self.state_timer = 3.2 + self.rand_f32() * 1.6;
            self.particle_timer = 0.1;
            self.vx = 0.0;
        } else if roll < 52 {
            self.state = PetAnimationState::Laptop;
            self.state_timer = 2.8 + self.rand_f32() * 1.4;
            self.anim_index = 0;
            self.anim_timer = 0.0;
            self.vx = 0.0;
        } else if roll < 62 {
            self.state = PetAnimationState::Stretch;
            self.state_timer = 1.9;
            self.vx = 0.0;
        } else if roll < 72 {
            self.state = PetAnimationState::Peek;
            self.state_timer = 2.2;
            self.inspect_excl_emitted = false;
            self.vx = 0.0;
        } else if roll < 81 {
            self.state = if (roll & 1) == 0 { PetAnimationState::Celebrate } else { PetAnimationState::Dance };
            self.state_timer = 2.4;
            self.anim_index = 0;
            self.anim_timer = 0.0;
            self.particle_timer = 0.0;
            self.vx = 0.0;
        } else if roll < 90 {
            self.state = PetAnimationState::Walk;
            self.facing_left = (self.next_rand_u32() & 1) == 1;
            self.patrol_timer = 1.6 + self.rand_f32() * 1.8;
            self.anim_index = 0;
            self.anim_timer = 0.0;
        } else if self.try_jump_to_bubble(bubbles, vw, top_y, floor_y, px, gravity) {
            // Hopped to another open bubble
        } else if on_real_bubble && (floor_y - self.y) > 18.0 * px {
            // Tall message or scrolled past bubbles -> gracefully hop down onto the bottom panel!
            let floor_x = safe_clamp(self.x + (self.rand_f32() - 0.5) * 48.0 * px, 24.0 * px, (vw - 24.0 * px).max(24.0 * px));
            self.launch_jump_to(floor_x, floor_y, 0, px, gravity);
            self.standing_bubble_id = 0;
        } else {
            self.state = PetAnimationState::Walk;
            self.facing_left = (self.next_rand_u32() & 1) == 1;
            self.patrol_timer = 1.5 + self.rand_f32() * 1.5;
        }
    }

    fn advance_sequence(&mut self, dt: f32, seq: &[usize], speed_mul: f32) {
        if seq.is_empty() {
            return;
        }
        let cur_idx = self.anim_index % seq.len();
        let dur = (FRAMES[seq[cur_idx]].duration_ms as f32 / 1000.0).max(0.04);
        self.anim_timer += dt * speed_mul;
        while self.anim_timer >= dur {
            self.anim_timer -= dur;
            self.anim_index = (self.anim_index + 1) % seq.len();
        }
    }

    fn enter_floor_laptop(&mut self, desk_x: f32, floor_y: f32, vw: f32, px: f32) {
        let was_elsewhere = !self.initialized
            || self.anchored_to_bubble
            || !self.grounded
            || (self.y - floor_y).abs() > 8.0 * px
            || (self.x - desk_x).abs() > 72.0 * px;
        if was_elsewhere {
            if self.initialized {
                self.spawn_particle(5, self.x - 4.0 * px, self.y - 16.0 * px);
                self.spawn_particle(5, self.x + 4.0 * px, self.y - 14.0 * px);
            }
            self.x = safe_clamp(desk_x, 22.0 * px, (vw - 22.0 * px).max(22.0 * px));
            self.appear_progress = 0.0;
        }
        self.snap_to_floor(vw, floor_y, px);
        self.facing_left = false;
        self.sleep_idle_timer = 0.0;
        self.is_blinking = false;
        if self.state != PetAnimationState::Laptop {
            self.state = PetAnimationState::Laptop;
            self.anim_index = 0;
            self.anim_timer = 0.0;
        }
        self.state_timer = 0.75;
    }

    #[allow(clippy::too_many_arguments)]
    fn step_physics(
        &mut self,
        dt: f32,
        scroll_dy: f32,
        bubbles: &[PlatformBubble],
        vw: f32,
        top_y: f32,
        floor_y: f32,
        px: f32,
        gravity: f32,
        typing_hold: Option<f32>,
        in_social: bool,
    ) {
        self.last_px = px;
        if self.appear_progress < 1.0 {
            self.appear_progress = (self.appear_progress + dt * 4.2).min(1.0);
        }

        // Scroll delta wakes sleeping pet & carries airborne motion subtly
        if scroll_dy.abs() > 0.01 {
            if self.state == PetAnimationState::Sleep {
                self.state = PetAnimationState::Idle;
                self.sleep_idle_timer = 0.0;
                self.patrol_timer = 1.1;
            }
            if !self.grounded && self.state != PetAnimationState::Carried {
                self.y = safe_clamp(self.y + scroll_dy * 0.35, top_y + 18.0 * px, floor_y);
            }
        }

        // Handle active typing mode (smoothly anchors to bottom message panel)
        if let Some(desk_x) = typing_hold {
            if self.state != PetAnimationState::Carried {
                let target_x = safe_clamp(desk_x, 22.0 * px, (vw - 22.0 * px).max(22.0 * px));
                if !self.grounded || self.anchored_to_bubble || (self.y - floor_y).abs() > 8.0 * px || self.state != PetAnimationState::Laptop {
                    self.enter_floor_laptop(target_x, floor_y, vw, px);
                } else {
                    self.x += (target_x - self.x) * (1.0 - (-9.0 * dt).exp());
                    self.snap_to_floor(vw, floor_y, px);
                }
                self.state = PetAnimationState::Laptop;
                self.state_timer = 0.55;
                self.effect_phase += dt;
                self.particle_timer += dt;
                self.advance_sequence(dt, &LAPTOP_SEQUENCE, 1.35);
                if self.particle_timer >= 0.72 {
                    self.particle_timer = 0.0;
                    let kind = if (self.next_rand_u32() % 4) == 0 { 4 } else { 5 };
                    self.spawn_particle(kind, self.x + 8.0 * px, self.y - 20.0 * px);
                }
                self.update_particles(dt);
                return;
            }
        }

        // Strict per-frame platform sync (bubbles OR bottom message panel floor)
        if self.grounded && self.anchored_to_bubble {
            let mut matched: Option<PlatformBubble> = None;
            if self.standing_bubble_id != 0 {
                for &b in bubbles {
                    if b.id == self.standing_bubble_id {
                        matched = Some(b);
                        break;
                    }
                }
            }
            if matched.is_none() && scroll_dy.abs() > 0.01 {
                let target_y = self.standing_y + scroll_dy;
                let max_snap = 16.0 * px + scroll_dy.abs();
                for &b in bubbles {
                    if (b.right - b.left) >= 20.0 * px
                        && self.x >= b.left + 2.0 * px
                        && self.x <= b.right - 2.0 * px
                        && (b.top - target_y).abs() <= max_snap
                    {
                        matched = Some(b);
                        break;
                    }
                }
            }

            if let Some(b) = matched {
                self.y = b.top;
                self.standing_bubble_id = b.id;
                self.standing_left = b.left;
                self.standing_right = b.right;
                self.standing_y = b.top;
                let pad = 10.0 * px;
                if b.right - b.left > pad * 2.0 {
                    self.x = safe_clamp(self.x, b.left + pad, b.right - pad);
                } else {
                    self.x = (b.left + b.right) * 0.5;
                }
                if self.y < top_y + 20.0 * px {
                    if !self.try_jump_to_bubble(bubbles, vw, top_y, floor_y, px, gravity) {
                        self.grounded = false;
                        self.anchored_to_bubble = false;
                        self.y = safe_clamp(self.y, top_y + 20.0 * px, floor_y);
                        self.vy = -40.0 * px;
                        self.vx = if self.x < vw * 0.5 { 36.0 * px } else { -36.0 * px };
                        self.facing_left = self.vx < 0.0;
                    }
                } else if self.y > floor_y - 2.0 * px {
                    // Bubble scrolled underneath bottom panel -> stay right on top of the bottom panel!
                    self.snap_to_floor(vw, floor_y, px);
                }
            } else {
                // Standing bubble scrolled out / tall message with off-screen top: fall safely to another bubble or floor_y!
                self.grounded = false;
                self.anchored_to_bubble = false;
                self.standing_bubble_id = 0;
                self.fall_distance = 0.0;
                self.parachute_timer = 0.0;
                self.use_umbrella = (self.next_rand_u32() & 1) == 1;
                if self.y >= floor_y - 4.0 * px {
                    self.snap_to_floor(vw, floor_y, px);
                } else if self.y < top_y + 22.0 * px {
                    self.y = top_y + 22.0 * px;
                    self.vy = 20.0 * px;
                } else {
                    self.vy = 10.0 * px;
                }
            }
        } else if self.grounded && !self.anchored_to_bubble {
            // Resting on the bottom message bar -> always track floor_y even when keyboard/reply bar resizes!
            self.y = floor_y;
            self.standing_left = 10.0 * px;
            self.standing_right = (vw - 10.0 * px).max(20.0 * px);
            self.standing_y = floor_y;
            self.x = safe_clamp(self.x, self.standing_left + 10.0 * px, self.standing_right - 10.0 * px);
        }

        self.update_particles(dt);

        if self.state == PetAnimationState::Carried {
            if let Some((tx, ty)) = self.remote_target {
                self.remote_age_sec = (self.remote_age_sec + dt).min(0.14);
                let ex = tx + self.remote_vel.0 * self.remote_age_sec;
                let ey = (ty + self.remote_vel.1 * self.remote_age_sec).min(floor_y);
                let lerp = 1.0 - (-28.0 * dt).exp();
                let dx = ex - self.x;
                if dx.abs() > 0.5 {
                    self.facing_left = dx < 0.0;
                }
                self.x += dx * lerp;
                self.y += (ey - self.y) * lerp;
            }
            self.advance_sequence(dt, &DANCE_SEQUENCE, 1.0);
        } else if self.grounded {
            self.effect_phase += dt;
            match self.state {
                PetAnimationState::Dance | PetAnimationState::Celebrate => {
                    self.state_timer -= dt;
                    self.particle_timer += dt;
                    if self.particle_timer >= 0.28 {
                        self.particle_timer = 0.0;
                        let p_kind = match self.next_rand_u32() % 3 {
                            0 => 0,
                            1 => 4,
                            _ => 5,
                        };
                        self.spawn_particle(p_kind, self.x, self.y - 20.0 * px);
                    }
                    self.advance_sequence(dt, &DANCE_SEQUENCE, 1.0);
                    if self.state_timer <= 0.0 && !in_social {
                        self.state = PetAnimationState::Idle;
                        self.patrol_timer = 1.5;
                    }
                }
                PetAnimationState::Coffee => {
                    self.state_timer -= dt;
                    self.particle_timer += dt;
                    if self.particle_timer >= 0.42 {
                        self.particle_timer = 0.0;
                        let steam_x = if self.facing_left { self.x - 10.0 * px } else { self.x + 10.0 * px };
                        self.spawn_particle(6, steam_x, self.y - 11.0 * px);
                    }
                    self.blink_timer -= dt;
                    if self.blink_timer <= 0.0 {
                        self.is_blinking = !self.is_blinking;
                        self.blink_timer = if self.is_blinking { 0.14 } else { 2.0 };
                    }
                    if self.state_timer <= 0.0 && !in_social {
                        self.is_blinking = false;
                        self.state = PetAnimationState::Idle;
                        self.patrol_timer = 1.5 + self.rand_f32() * 1.4;
                    }
                }
                PetAnimationState::Wave => {
                    self.state_timer -= dt;
                    self.advance_sequence(dt, &WAVE_SEQUENCE, 1.0);
                    if self.state_timer <= 0.0 && !in_social {
                        self.state = PetAnimationState::Idle;
                        self.patrol_timer = 1.2;
                    }
                }
                PetAnimationState::Inspect => {
                    self.state_timer -= dt;
                    self.inspect_phase += dt * 2.6;
                    self.facing_left = self.inspect_phase.cos() < 0.0;
                    if !self.inspect_excl_emitted && self.state_timer < 1.8 {
                        self.inspect_excl_emitted = true;
                        self.spawn_particle(3, self.x + 2.0 * px, self.y - 22.0 * px);
                    }
                    if self.state_timer <= 0.0 {
                        self.state = PetAnimationState::Idle;
                        self.patrol_timer = 1.5 + self.rand_f32() * 1.5;
                    }
                }
                PetAnimationState::Read => {
                    self.state_timer -= dt;
                    self.blink_timer -= dt;
                    if self.blink_timer <= 0.0 {
                        self.is_blinking = !self.is_blinking;
                        self.blink_timer = if self.is_blinking { 0.14 } else { 1.8 };
                    }
                    if self.state_timer <= 0.0 && !in_social {
                        self.is_blinking = false;
                        self.state = PetAnimationState::Idle;
                        self.patrol_timer = 1.5 + self.rand_f32() * 1.5;
                    }
                }
                PetAnimationState::Laptop => {
                    self.state_timer -= dt;
                    self.advance_sequence(dt, &LAPTOP_SEQUENCE, 1.0);
                    if self.state_timer <= 0.0 && !in_social {
                        self.state = PetAnimationState::Idle;
                        self.patrol_timer = 1.4 + self.rand_f32() * 1.4;
                    }
                }
                PetAnimationState::Stretch => {
                    self.state_timer -= dt;
                    if !self.inspect_excl_emitted && self.state_timer < 0.9 {
                        self.inspect_excl_emitted = true;
                        self.spawn_particle(5, self.x, self.y - 24.0 * px);
                    }
                    self.advance_sequence(dt, &WAVE_SEQUENCE, 0.7);
                    if self.state_timer <= 0.0 && !in_social {
                        self.inspect_excl_emitted = false;
                        self.state = PetAnimationState::Idle;
                        self.patrol_timer = 1.2 + self.rand_f32() * 1.2;
                    }
                }
                PetAnimationState::Peek => {
                    self.state_timer -= dt;
                    self.inspect_phase += dt * 4.2;
                    self.facing_left = self.inspect_phase.sin() < 0.0;
                    if !self.inspect_excl_emitted && self.state_timer < 1.3 {
                        self.inspect_excl_emitted = true;
                        self.spawn_particle(3, self.x + if self.facing_left { -4.0 } else { 4.0 } * px, self.y - 22.0 * px);
                    }
                    if self.state_timer <= 0.0 && !in_social {
                        self.inspect_excl_emitted = false;
                        self.state = PetAnimationState::Idle;
                        self.patrol_timer = 1.3 + self.rand_f32() * 1.4;
                    }
                }
                PetAnimationState::Social => {
                    self.state_timer -= dt;
                    self.advance_sequence(dt, &WAVE_SEQUENCE, 0.9);
                    if self.state_timer <= 0.0 && !in_social {
                        self.state = PetAnimationState::Idle;
                        self.patrol_timer = 1.2;
                    }
                }
                PetAnimationState::Sleep => {
                    self.particle_timer += dt;
                    if self.particle_timer >= 0.85 {
                        self.particle_timer = 0.0;
                        let z_kind = if (self.next_rand_u32() & 1) == 0 { 1 } else { 2 };
                        self.spawn_particle(z_kind, self.x + 8.0 * px, self.y - 18.0 * px);
                    }
                    self.advance_sequence(dt, &NIGHTCAP_SEQUENCE, 1.0);
                }
                PetAnimationState::Walk => {
                    self.patrol_timer -= dt;
                    let walk_speed = 24.0 * px;
                    let sign = if self.facing_left { -1.0 } else { 1.0 };
                    self.x += sign * walk_speed * dt;
                    self.advance_sequence(dt, &WALK_SEQUENCE, 1.0);

                    let left_limit = self.standing_left.max(10.0 * px) + 10.0 * px;
                    let right_limit = self.standing_right.min(vw - 10.0 * px) - 10.0 * px;
                    if left_limit < right_limit {
                        if self.x <= left_limit {
                            self.x = left_limit;
                            self.facing_left = false;
                            if !in_social && (self.next_rand_u32() % 10) < 3 {
                                let _ = self.try_jump_to_bubble(bubbles, vw, top_y, floor_y, px, gravity);
                            }
                        } else if self.x >= right_limit {
                            self.x = right_limit;
                            self.facing_left = true;
                            if !in_social && (self.next_rand_u32() % 10) < 3 {
                                let _ = self.try_jump_to_bubble(bubbles, vw, top_y, floor_y, px, gravity);
                            }
                        }
                    } else {
                        let right_edge = (vw - 12.0 * px).max(12.0 * px);
                        self.x = safe_clamp(self.x, 12.0 * px, right_edge);
                    }

                    if self.grounded && self.patrol_timer <= 0.0 {
                        self.state = PetAnimationState::Idle;
                        self.vx = 0.0;
                        self.patrol_timer = 1.4 + self.rand_f32() * 1.6;
                    }
                }
                _ => {
                    self.state = PetAnimationState::Idle;
                    self.sleep_idle_timer += dt;
                    self.blink_timer -= dt;
                    if self.blink_timer <= 0.0 {
                        self.is_blinking = !self.is_blinking;
                        self.blink_timer = if self.is_blinking { 0.14 } else { 2.2 + self.rand_f32() * 2.4 };
                    }
                    if !in_social {
                        if self.sleep_idle_timer >= 10.0 {
                            self.state = PetAnimationState::Sleep;
                            self.is_blinking = false;
                            self.particle_timer = 0.5;
                            self.anim_index = 0;
                            self.anim_timer = 0.0;
                        } else {
                            self.patrol_timer -= dt;
                            if self.patrol_timer <= 0.0 {
                                self.choose_next_action(bubbles, vw, top_y, floor_y, px, gravity);
                            }
                        }
                    }
                }
            }
        } else {
            // Airborne physics — strictly prevented from falling past floor_y!
            let prev_y = self.y;
            let was_spinning = self.state == PetAnimationState::Spin;
            self.vy += gravity * dt;
            if self.vy > 0.0 {
                self.fall_distance += self.vy * dt;
            } else {
                self.fall_distance = 0.0;
            }

            let chute_threshold = 44.0 * px;
            if self.vy > 0.0 && self.fall_distance >= chute_threshold {
                self.state = PetAnimationState::Parachute;
                self.parachute_timer += dt;
                let max_glide_vy = 48.0 * px;
                if self.vy > max_glide_vy {
                    self.vy = max_glide_vy;
                }
                self.x += (self.parachute_timer * 4.5).sin() * 18.0 * px * dt;
            } else if was_spinning {
                self.state = PetAnimationState::Spin;
                self.advance_sequence(dt, &DANCE_SEQUENCE, 1.0);
            } else if self.state == PetAnimationState::Wave && self.state_timer > 0.0 {
                self.state_timer -= dt;
                self.advance_sequence(dt, &WAVE_SEQUENCE, 1.0);
            } else if self.vy < 0.0 {
                self.state = PetAnimationState::Jump;
                self.advance_sequence(dt, &JUMP_SEQUENCE, 1.0);
            } else {
                self.state = PetAnimationState::Fall;
            }

            self.x += self.vx * dt;
            self.y += self.vy * dt;

            let min_x = 12.0 * px;
            let max_x = (vw - 12.0 * px).max(min_x);
            if self.x < min_x {
                self.x = min_x;
                self.vx = self.vx.abs() * 0.7;
                self.facing_left = false;
            } else if self.x > max_x {
                self.x = max_x;
                self.vx = -self.vx.abs() * 0.7;
                self.facing_left = true;
            }
            if self.y < top_y + 18.0 * px {
                self.y = top_y + 18.0 * px;
                if self.vy < 0.0 {
                    self.vy = -self.vy * 0.45;
                }
            }

            if self.vy >= 0.0 {
                if let Some(landed) = self.find_landing_bubble(bubbles, self.x, prev_y, self.y, top_y, floor_y, px) {
                    self.y = landed.top;
                    self.standing_bubble_id = landed.id;
                    self.standing_left = landed.left;
                    self.standing_right = landed.right;
                    self.standing_y = landed.top;
                    self.anchored_to_bubble = true;
                    self.grounded = true;
                    self.vx = 0.0;
                    self.vy = 0.0;
                    self.fall_distance = 0.0;
                    self.sleep_idle_timer = 0.0;
                    if (self.next_rand_u32() % 10) < 6 {
                        self.state = PetAnimationState::Inspect;
                        self.state_timer = 3.2;
                        self.inspect_phase = 0.0;
                        self.inspect_excl_emitted = false;
                    } else {
                        self.state = PetAnimationState::Idle;
                        self.patrol_timer = 1.4 + self.rand_f32() * 1.4;
                    }
                } else if self.y >= floor_y {
                    // Always land cleanly right on top of the bottom panel!
                    self.snap_to_floor(vw, floor_y, px);
                    self.spawn_particle(5, self.x, self.y - 16.0 * px);
                    self.state = if (self.next_rand_u32() & 1) == 0 {
                        self.state_timer = 1.05;
                        PetAnimationState::Wave
                    } else {
                        self.patrol_timer = 1.3 + self.rand_f32() * 1.2;
                        PetAnimationState::Idle
                    };
                    self.anim_index = 0;
                    self.anim_timer = 0.0;
                }
            }
        }

        // Unbreakable bottom floor collider invariant across ALL states (including dragging / rising keyboard)
        if self.state == PetAnimationState::Carried {
            if self.y > floor_y {
                self.y = floor_y;
            }
        } else if self.y >= floor_y {
            self.snap_to_floor(vw, floor_y, px);
            if matches!(
                self.state,
                PetAnimationState::Jump | PetAnimationState::Fall | PetAnimationState::Parachute | PetAnimationState::Spin
            ) {
                self.state = PetAnimationState::Idle;
                self.patrol_timer = 1.2;
            }
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn render_actor(
        &self,
        bubbles: &[PlatformBubble],
        floor_y: f32,
        px: f32,
        palette: &[u32],
        out_rects: &mut [f32],
        out_colors: &mut [i32],
        written: &mut usize,
        cap: usize,
        accent_argb: u32,
        draw_body: bool,
    ) -> ActorRenderResult {
        let body_idx = match self.state {
            PetAnimationState::Walk => WALK_SEQUENCE[self.anim_index % WALK_SEQUENCE.len()],
            PetAnimationState::Jump | PetAnimationState::Fall | PetAnimationState::Parachute => {
                if self.vy < -20.0 * px {
                    JUMP_SEQUENCE[(self.anim_index % 4) + 3]
                } else {
                    JUMP_SEQUENCE[5]
                }
            }
            PetAnimationState::Dance | PetAnimationState::Carried | PetAnimationState::Spin | PetAnimationState::Celebrate => {
                DANCE_SEQUENCE[self.anim_index % DANCE_SEQUENCE.len()]
            }
            PetAnimationState::Wave | PetAnimationState::Social => WAVE_SEQUENCE[self.anim_index % WAVE_SEQUENCE.len()],
            PetAnimationState::Stretch => {
                if self.state_timer > 1.35 {
                    FRAME_IDLE
                } else if self.state_timer > 0.45 {
                    WAVE_SEQUENCE[2]
                } else {
                    FRAME_BLINK
                }
            }
            PetAnimationState::Laptop => LAPTOP_SEQUENCE[self.anim_index % LAPTOP_SEQUENCE.len()],
            PetAnimationState::Inspect | PetAnimationState::Read => {
                if self.is_blinking { FRAME_BLINK } else { FRAME_LOOK_DOWN }
            }
            PetAnimationState::Peek | PetAnimationState::Coffee | PetAnimationState::Idle => {
                if self.is_blinking { FRAME_BLINK } else { FRAME_IDLE }
            }
            PetAnimationState::Sleep => FRAME_SLEEP,
        };

        let body_frame = FRAMES[body_idx];
        let body_w_px = body_frame.width as f32 * px;

        // Smooth motion polish (pop-in rise, stretch squash/elongate, celebrate hop, peek shift)
        let pop_t = self.appear_progress.clamp(0.0, 1.0);
        let smooth_pop = 1.0 - (1.0 - pop_t).powi(3);
        let alpha_byte = (smooth_pop * 255.0).round().clamp(0.0, 255.0) as u32;
        let pop_lift = (1.0 - smooth_pop) * 8.0 * px;

        let scale_y = match self.state {
            PetAnimationState::Stretch => {
                if self.state_timer > 1.35 {
                    0.86
                } else if self.state_timer > 0.45 {
                    1.16
                } else {
                    0.96
                }
            }
            PetAnimationState::Celebrate => 1.0 + (self.effect_phase * 8.0).sin().abs() * 0.08,
            _ => 1.0,
        };
        let extra_y = match self.state {
            PetAnimationState::Celebrate => -(self.effect_phase * 7.5).sin().abs() * 4.5 * px,
            _ => 0.0,
        };
        let extra_x = match self.state {
            PetAnimationState::Peek => (self.inspect_phase * 1.1).sin() * 2.5 * px,
            _ => 0.0,
        };

        let feet_pos_y = self.y + extra_y - pop_lift;
        let origin_x = (self.x + extra_x - body_w_px * 0.5).round();
        let origin_y = (feet_pos_y - body_frame.feet_y as f32 * px * scale_y).round();

        if self.state == PetAnimationState::Parachute {
            let gear_idx = if self.use_umbrella {
                FRAME_UMBRELLA
            } else if self.parachute_timer < 0.14 {
                FRAME_PARACHUTE_UNFURL
            } else {
                FRAME_PARACHUTE_OPEN
            };
            let gear = FRAMES[gear_idx];
            let gx = (self.x - gear.width as f32 * 0.5 * px).round();
            let gy = origin_y - (gear.feet_y as f32 - 8.0) * px;
            emit_frame_scaled(gear, gx, gy, px, 1.0, false, alpha_byte, palette, out_rects, out_colors, written, cap);
        }

        // Main Clawd body (skipped for claude-pets species so Android draws their sprite under identical physics, props, and particles)
        if draw_body {
            emit_frame_scaled(body_frame, origin_x, origin_y, px, scale_y, self.facing_left, alpha_byte, palette, out_rects, out_colors, written, cap);
        }

        // Laptop glow & layered props
        match self.state {
            PetAnimationState::Laptop => {
                // Soft pulsing pixel screen glow on laptop back
                let pulse = 0.55 + 0.45 * (self.effect_phase * 6.5).sin();
                let glow_a = ((72.0 + 48.0 * pulse) * smooth_pop) as u32;
                let glow_rgb = if (accent_argb & 0x00FF_FFFF) != 0 {
                    accent_argb & 0x00FF_FFFF
                } else {
                    0x0088_D8FF
                };
                let gx = origin_x + (body_frame.width as f32 * 0.52) * px;
                let gy = origin_y + 10.0 * px;
                emit_solid_rect(gx, gy, 7.0 * px, 4.0 * px, (glow_a << 24) | glow_rgb, out_rects, out_colors, written, cap);
                emit_solid_rect(gx + px, gy + px, 5.0 * px, 2.0 * px, ((glow_a / 2) << 24) | 0x00FF_FFFF, out_rects, out_colors, written, cap);
            }
            PetAnimationState::Sleep => {
                let cap_idx = NIGHTCAP_SEQUENCE[(self.anim_index / 2) % NIGHTCAP_SEQUENCE.len()];
                let cap_frame = FRAMES[cap_idx];
                let cx = if self.facing_left {
                    origin_x + (body_frame.width as f32 * 0.5 - cap_frame.width as f32 * 0.42) * px
                } else {
                    origin_x + (body_frame.width as f32 * 0.5 - cap_frame.width as f32 * 0.58) * px
                };
                let cy = origin_y - (cap_frame.height as f32 - 4.0) * px;
                emit_frame_scaled(cap_frame, cx.round(), cy.round(), px, 1.0, self.facing_left, alpha_byte, palette, out_rects, out_colors, written, cap);
            }
            PetAnimationState::Inspect => {
                let mag = FRAMES[FRAME_PROP_MAGNIFIER];
                let sweep = self.inspect_phase.sin() * 8.0 * px;
                let mx = (self.x - 4.0 * px + sweep).round();
                let my = (origin_y + 8.5 * px).round();
                emit_frame_scaled(mag, mx, my, px, 1.0, false, alpha_byte, palette, out_rects, out_colors, written, cap);
            }
            PetAnimationState::Read => {
                let glasses = FRAMES[FRAME_PROP_GLASSES];
                emit_frame_scaled(glasses, (origin_x + 3.0 * px).round(), (origin_y + 1.0 * px).round(), px, 1.0, false, alpha_byte, palette, out_rects, out_colors, written, cap);
                let page = FRAMES[FRAME_PROP_PAGE];
                emit_frame_scaled(page, (origin_x + 8.0 * px).round(), (origin_y + 6.5 * px).round(), px, 1.0, false, alpha_byte, palette, out_rects, out_colors, written, cap);
            }
            PetAnimationState::Coffee => {
                let cup = FRAMES[FRAME_PROP_COFFEE];
                let cx = if self.facing_left {
                    (origin_x - 3.0 * px).round()
                } else {
                    (origin_x + (body_frame.width as f32 - 5.0) * px).round()
                };
                let cy = (origin_y + 8.0 * px).round();
                emit_frame_scaled(cup, cx, cy, px, 1.0, self.facing_left, alpha_byte, palette, out_rects, out_colors, written, cap);
            }
            _ => {}
        }

        // Particles
        let mut any_particles = false;
        for p in &self.particles {
            if !p.active {
                continue;
            }
            any_particles = true;
            let pf_idx = match p.kind {
                0 => FRAME_PARTICLE_HEART,
                1 => FRAME_PARTICLE_Z_BIG,
                3 => FRAME_PARTICLE_EXCL,
                4 => FRAME_PARTICLE_NOTE,
                5 => FRAME_PARTICLE_SPARKLE,
                6 => FRAME_PARTICLE_STEAM,
                _ => FRAME_PARTICLE_Z_SMALL,
            };
            let pf = FRAMES[pf_idx];
            let p_scale = (px * 0.85).max(1.0);
            let alpha_mul = (1.0 - (p.age / p.lifetime).powi(2)).clamp(0.0, 1.0);
            let a_byte = (alpha_mul * 255.0) as u32;
            let px_x = (p.x - pf.width as f32 * 0.5 * p_scale).round();
            let px_y = (p.y - pf.height as f32 * 0.5 * p_scale).round();
            emit_frame_scaled(pf, px_x, px_y, p_scale, 1.0, false, a_byte, palette, out_rects, out_colors, written, cap);
        }

        // Ground shadow on nearest surface below feet
        let mut shadow_y = floor_y;
        for &b in bubbles {
            if self.x >= b.left && self.x <= b.right && b.top >= self.y - 2.0 * px && b.top < shadow_y {
                shadow_y = b.top;
            }
        }
        let dist_to_ground = (shadow_y - self.y).max(0.0);
        let shadow_fade = (1.0 - dist_to_ground / (90.0 * px)).clamp(0.18, 1.0);
        let shadow = PetShadow {
            cx: self.x + extra_x,
            cy: shadow_y,
            rx: 9.0 * px * (0.65 + 0.35 * shadow_fade),
            ry: 1.8 * px * (0.65 + 0.35 * shadow_fade),
            alpha: (72.0 * shadow_fade * smooth_pop) as i32,
        };

        let is_settled = self.grounded
            && !any_particles
            && self.appear_progress >= 1.0
            && matches!(self.state, PetAnimationState::Idle | PetAnimationState::Sleep | PetAnimationState::Read);

        ActorRenderResult {
            hit_left: origin_x,
            hit_top: origin_y,
            hit_right: origin_x + body_w_px,
            hit_bottom: self.y,
            shadow,
            is_settled,
            body_center_x: self.x + extra_x,
            body_bottom_y: feet_pos_y,
            body_scale_y: scale_y,
        }
    }
}

pub struct PetWorldState {
    pub primary: PetActor,
    pub companion: PetActor,
    pub companion_active: bool,
    pub companion_typing: bool,
    pub user_typing: bool,
    user_typing_tail: f32,
    pending_chat_event: i32,
    social_cooldown: f32,
    social_active: bool,
    social_kind: u8,
    social_timer: f32,
    social_tick: f32,
    sync_pair_seed: u64,
    sync_is_lower_id: bool,
    sync_server_time_sec: f64,
    last_sync_beat: u64,
    last_vw: f32,
    last_top_y: f32,
    last_floor_y: f32,
    sim_time_ms: u64,
    local_dragging_primary: bool,
    local_dragging_companion: bool,
    primary_local_lock_until_ms: u64,
    companion_local_lock_until_ms: u64,
    primary_remote_lock_until_ms: u64,
    companion_remote_lock_until_ms: u64,
    pub render_primary: bool,
    pub render_companion: bool,
}

impl Default for PetWorldState {
    fn default() -> Self {
        Self::new(0x5275_7374)
    }
}

impl Deref for PetWorldState {
    type Target = PetActor;
    fn deref(&self) -> &Self::Target {
        &self.primary
    }
}

impl DerefMut for PetWorldState {
    fn deref_mut(&mut self) -> &mut Self::Target {
        &mut self.primary
    }
}

impl PetWorldState {
    pub fn new(seed: u32) -> Self {
        let companion_seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
        Self {
            primary: PetActor::new(seed),
            companion: PetActor::new(companion_seed),
            companion_active: false,
            companion_typing: false,
            user_typing: false,
            user_typing_tail: 0.0,
            pending_chat_event: 0,
            social_cooldown: 4.5,
            social_active: false,
            social_kind: 0,
            social_timer: 0.0,
            social_tick: 0.0,
            sync_pair_seed: 0,
            sync_is_lower_id: true,
            sync_server_time_sec: 0.0,
            last_sync_beat: 0,
            last_vw: 360.0,
            last_top_y: 48.0,
            last_floor_y: 560.0,
            sim_time_ms: 0,
            local_dragging_primary: false,
            local_dragging_companion: false,
            primary_local_lock_until_ms: 0,
            companion_local_lock_until_ms: 0,
            primary_remote_lock_until_ms: 0,
            companion_remote_lock_until_ms: 0,
            render_primary: true,
            render_companion: true,
        }
    }

    pub fn set_render_mask(&mut self, draw_primary: bool, draw_companion: bool) {
        self.render_primary = draw_primary;
        self.render_companion = draw_companion;
    }

    pub fn reset(&mut self) {
        let seed = self.primary.rng;
        let comp = self.companion_active;
        let comp_t = self.companion_typing;
        let user_t = self.user_typing;
        let pair_seed = self.sync_pair_seed;
        let is_lower = self.sync_is_lower_id;
        let sync_t = self.sync_server_time_sec;
        let rp = self.render_primary;
        let rc = self.render_companion;
        *self = Self::new(seed);
        self.render_primary = rp;
        self.render_companion = rc;
        self.companion_active = comp;
        self.companion_typing = comp_t;
        self.user_typing = user_t;
        self.sync_pair_seed = pair_seed;
        self.sync_is_lower_id = is_lower;
        self.sync_server_time_sec = sync_t;
    }

    pub fn set_typing(&mut self, typing: bool) {
        if self.user_typing == typing {
            return;
        }
        self.user_typing = typing;
        if typing {
            self.user_typing_tail = 0.45;
            self.social_active = false;
        } else {
            self.user_typing_tail = 0.45;
        }
    }

    #[allow(dead_code)]
    pub fn set_companion(&mut self, active: bool, companion_typing: bool) {
        self.set_companion_sync(active, companion_typing, self.sync_pair_seed, self.sync_is_lower_id, self.sync_server_time_sec);
    }

    pub fn set_companion_sync(
        &mut self,
        active: bool,
        companion_typing: bool,
        pair_seed: u64,
        is_lower_id: bool,
        server_time_sec: f64,
    ) {
        if !self.companion_active && active {
            // Reset companion to parachute gracefully onto screen when friend enters DM!
            self.companion.initialized = false;
            self.social_cooldown = 2.0;
            self.last_sync_beat = 0;
        }
        if !active {
            self.social_active = false;
        }
        self.companion_active = active;
        self.companion_typing = companion_typing;
        if pair_seed != 0 {
            self.sync_pair_seed = pair_seed;
            self.sync_is_lower_id = is_lower_id;
        }
        if server_time_sec > 0.0 && (self.sync_server_time_sec <= 0.0 || (server_time_sec - self.sync_server_time_sec).abs() > 1.2) {
            self.sync_server_time_sec = server_time_sec;
        }
    }

    pub fn on_drag_start(&mut self, px_x: f32, px_y: f32) {
        self.social_active = false;
        let pick_comp = self.companion_active
            && self.companion.initialized
            && !self.is_primary_hit(px_x, px_y)
            && (px_x - self.companion.x).hypot(px_y - (self.companion.y - 12.0 * self.companion.last_px))
                < (px_x - self.primary.x).hypot(px_y - (self.primary.y - 12.0 * self.primary.last_px));
        self.on_drag_start_target(pick_comp, px_x, px_y);
    }

    fn is_primary_hit(&self, px_x: f32, px_y: f32) -> bool {
        let px = self.primary.last_px.max(1.0);
        (px_x - self.primary.x).abs() <= 16.0 * px
            && px_y >= self.primary.y - 24.0 * px
            && px_y <= self.primary.y + 4.0 * px
    }

    pub fn on_drag_start_target(&mut self, target_companion: bool, px_x: f32, px_y: f32) {
        const LOCK_TTL_MS: u64 = 250;
        self.social_active = false;
        if target_companion && self.companion_active && self.companion.initialized {
            self.local_dragging_companion = true;
            self.companion_local_lock_until_ms = self.sim_time_ms.saturating_add(LOCK_TTL_MS);
            self.companion_remote_lock_until_ms = 0;
            self.companion.remote_target = None;
            self.companion.remote_vel = (0.0, 0.0);
            self.companion.on_drag_start(px_x, px_y);
        } else {
            self.local_dragging_primary = true;
            self.primary_local_lock_until_ms = self.sim_time_ms.saturating_add(LOCK_TTL_MS);
            self.primary_remote_lock_until_ms = 0;
            self.primary.remote_target = None;
            self.primary.remote_vel = (0.0, 0.0);
            self.primary.on_drag_start(px_x, px_y);
        }
    }

    pub fn apply_remote_grab(&mut self, target_primary: bool, nx: f32, ny: f32) {
        const LOCK_TTL_MS: u64 = 250;
        let target_is_prim = target_primary || !self.companion_active;
        if (target_is_prim && self.local_dragging_primary)
            || (!target_is_prim && self.local_dragging_companion)
        {
            // Local finger holds authority over this pet; never allow incoming sync to steal it.
            return;
        }
        let vw = self.last_vw.max(64.0);
        let top_y = self.last_top_y;
        let work_h = (self.last_floor_y - top_y).max(48.0);
        let tx = nx.clamp(0.0, 1.0) * vw;
        let ty = (top_y + ny.clamp(0.0, 1.0) * work_h).min(self.last_floor_y);
        self.social_active = false;
        let sim_now = self.sim_time_ms;
        if target_is_prim {
            self.primary_remote_lock_until_ms = sim_now.saturating_add(LOCK_TTL_MS);
        } else {
            self.companion_remote_lock_until_ms = sim_now.saturating_add(LOCK_TTL_MS);
        }
        let actor = if target_is_prim {
            &mut self.primary
        } else {
            &mut self.companion
        };
        if !actor.initialized {
            actor.x = tx;
            actor.y = ty;
            actor.initialized = true;
        }
        if let Some((prev_x, prev_y)) = actor.remote_target {
            let dt_est = actor.remote_age_sec.max(0.025);
            actor.remote_vel = (
                ((tx - prev_x) / dt_est).clamp(-4.0 * vw, 4.0 * vw),
                ((ty - prev_y) / dt_est).clamp(-4.0 * work_h, 4.0 * work_h),
            );
        } else {
            actor.remote_vel = (0.0, 0.0);
        }
        actor.remote_age_sec = 0.0;
        actor.state = PetAnimationState::Carried;
        actor.grounded = false;
        actor.anchored_to_bubble = false;
        actor.standing_bubble_id = 0;
        actor.vx = 0.0;
        actor.vy = 0.0;
        actor.remote_target = Some((tx, ty));
    }

    pub fn apply_remote_throw(&mut self, target_primary: bool, nx: f32, ny: f32, nvx: f32, nvy: f32) {
        let target_is_prim = target_primary || !self.companion_active;
        if (target_is_prim && self.local_dragging_primary)
            || (!target_is_prim && self.local_dragging_companion)
        {
            return;
        }
        let vw = self.last_vw.max(64.0);
        let top_y = self.last_top_y;
        let work_h = (self.last_floor_y - top_y).max(48.0);
        let px_x = nx.clamp(0.0, 1.0) * vw;
        let px_y = (top_y + ny.clamp(0.0, 1.0) * work_h).min(self.last_floor_y);
        let vx = nvx.clamp(-4.0, 4.0) * vw;
        let vy = nvy.clamp(-4.0, 4.0) * work_h;
        self.social_active = false;
        if target_is_prim {
            self.primary_remote_lock_until_ms = 0;
        } else {
            self.companion_remote_lock_until_ms = 0;
        }
        let actor = if target_is_prim {
            &mut self.primary
        } else {
            &mut self.companion
        };
        actor.remote_target = None;
        actor.remote_vel = (0.0, 0.0);
        actor.x = px_x;
        actor.y = px_y;
        actor.on_drag_end(vx, vy);
    }

    pub fn apply_remote_tap_peer(&mut self) {
        if self.companion_active {
            self.on_tap_companion();
        } else {
            self.on_tap();
        }
    }

    pub fn on_drag_move(&mut self, px_x: f32, px_y: f32) {
        let target_comp = self.local_dragging_companion && !self.local_dragging_primary;
        self.on_drag_move_target(target_comp, px_x, px_y);
    }

    pub fn on_drag_move_target(&mut self, target_companion: bool, px_x: f32, px_y: f32) {
        const LOCK_TTL_MS: u64 = 250;
        if target_companion && self.local_dragging_companion {
            self.companion_local_lock_until_ms = self.sim_time_ms.saturating_add(LOCK_TTL_MS);
            self.companion.on_drag_move(px_x, px_y);
        } else if !target_companion && self.local_dragging_primary {
            self.primary_local_lock_until_ms = self.sim_time_ms.saturating_add(LOCK_TTL_MS);
            self.primary.on_drag_move(px_x, px_y);
        }
    }

    pub fn on_drag_end(&mut self, vel_x: f32, vel_y: f32) {
        let target_comp = self.local_dragging_companion && !self.local_dragging_primary;
        self.on_drag_end_target(target_comp, vel_x, vel_y);
    }

    pub fn on_drag_end_target(&mut self, target_companion: bool, vel_x: f32, vel_y: f32) {
        if target_companion && self.local_dragging_companion {
            self.local_dragging_companion = false;
            self.companion_local_lock_until_ms = 0;
            self.companion.on_drag_end(vel_x, vel_y);
        } else if !target_companion && self.local_dragging_primary {
            self.local_dragging_primary = false;
            self.primary_local_lock_until_ms = 0;
            self.primary.on_drag_end(vel_x, vel_y);
        }
    }

    pub fn on_tap(&mut self) {
        self.primary.on_tap();
        if self.companion_active && self.companion.initialized && self.companion.state != PetAnimationState::Carried {
            self.companion.facing_left = self.companion.x > self.primary.x;
            self.companion.state = PetAnimationState::Celebrate;
            self.companion.state_timer = 1.8;
            let px = self.companion.last_px.max(1.5);
            self.companion.spawn_particle(0, self.companion.x, self.companion.y - 20.0 * px);
        }
    }

    pub fn on_tap_companion(&mut self) {
        if self.companion_active {
            self.companion.on_tap();
            self.primary.facing_left = self.primary.x > self.companion.x;
            if self.primary.grounded && !self.user_typing {
                self.primary.state = PetAnimationState::Celebrate;
                self.primary.state_timer = 1.8;
                let px = self.primary.last_px.max(1.5);
                self.primary.spawn_particle(0, self.primary.x, self.primary.y - 20.0 * px);
            }
        } else {
            self.on_tap();
        }
    }

    pub fn on_chat_event(&mut self, event_kind: i32) {
        if self.primary.state == PetAnimationState::Carried {
            return;
        }
        self.primary.sleep_idle_timer = 0.0;
        self.primary.is_blinking = false;
        if event_kind == 3 {
            self.primary.trigger_spin_celebration();
            if self.companion_active && self.companion.initialized {
                self.companion.trigger_spin_celebration();
            }
            return;
        }
        self.pending_chat_event = event_kind;
    }

    fn floor_y(viewport_h: f32, bottom_inset: f32, top_inset: f32) -> f32 {
        (viewport_h - bottom_inset).max(top_inset + 48.0)
    }

    pub fn spot_has_clear_headroom(bubbles: &[PlatformBubble], idx: usize, spot_x: f32, px: f32) -> bool {
        let target = bubbles[idx];
        let clearance = 22.0 * px;
        let half_w = 11.0 * px;
        for (j, other) in bubbles.iter().enumerate() {
            if j == idx {
                continue;
            }
            let horiz_overlap = other.right >= (spot_x - half_w) && other.left <= (spot_x + half_w);
            if horiz_overlap && other.bottom >= (target.top - clearance) && other.top < target.top {
                return false;
            }
        }
        true
    }

    pub fn find_clear_spot_on_bubble(bubbles: &[PlatformBubble], idx: usize, viewport_w: f32, px: f32, rand_unit: f32) -> Option<f32> {
        let b = bubbles[idx];
        let margin = 12.0 * px;
        let lo = (b.left + margin).max(14.0 * px);
        let hi = (b.right - margin).min((viewport_w - 14.0 * px).max(lo));
        if hi < lo {
            return None;
        }
        let mid = lo + (hi - lo) * 0.5;
        let left_s = lo + (hi - lo) * 0.25;
        let right_s = lo + (hi - lo) * 0.75;
        let candidates = if rand_unit < 0.33 {
            [left_s, mid, right_s]
        } else if rand_unit < 0.66 {
            [mid, left_s, right_s]
        } else {
            [right_s, mid, left_s]
        };
        for cand in candidates {
            if Self::spot_has_clear_headroom(bubbles, idx, cand, px) {
                return Some(cand);
            }
        }
        None
    }

    fn resolve_palette(mode: PetPaletteMode, accent_argb: u32) -> [u32; BASE_PALETTE.len()] {
        let mut palette = BASE_PALETTE;
        match mode {
            PetPaletteMode::RustOrange => {
                palette[IDX_PRIMARY as usize] = 0xFFFF7A2F;
                palette[IDX_SHADE as usize] = 0xFFD95812;
                palette[IDX_HIGHLIGHT as usize] = 0xFFFFA568;
            }
            PetPaletteMode::ThemeAccent => {
                let primary = 0xFF00_0000 | (accent_argb & 0x00FF_FFFF);
                palette[IDX_PRIMARY as usize] = primary;
                palette[IDX_SHADE as usize] = scale_rgb(primary, 0.78);
                palette[IDX_HIGHLIGHT as usize] = blend_to_white(primary, 0.28);
            }
            PetPaletteMode::SoftGreen => {
                palette[IDX_PRIMARY as usize] = 0xFF7BE0A0;
                palette[IDX_SHADE as usize] = 0xFF52B87A;
                palette[IDX_HIGHLIGHT as usize] = 0xFFB8F5CE;
            }
            PetPaletteMode::Classic => {}
        }
        palette
    }

    fn step_social(&mut self, dt: f32, vw: f32, floor_y: f32, px: f32, gravity: f32) {
        if !self.companion_active
            || self.user_typing
            || self.companion_typing
            || self.primary.state == PetAnimationState::Carried
            || self.companion.state == PetAnimationState::Carried
        {
            self.social_active = false;
            return;
        }

        // Deterministic shared DM choreography synced across both peers via Telegram server time + sorted pair IDs!
        if self.sync_pair_seed != 0 && self.sync_server_time_sec > 0.0 {
            let beat = (self.sync_server_time_sec / 6.0).floor() as u64;
            let beat_elapsed = (self.sync_server_time_sec - (beat as f64) * 6.0) as f32;
            if beat != self.last_sync_beat && beat_elapsed < 3.6 && self.primary.grounded && self.companion.grounded {
                self.last_sync_beat = beat;
                self.start_synced_social_beat(beat, vw, floor_y, px, gravity);
                return;
            }
        }

        if !self.social_active {
            if self.sync_pair_seed == 0 && self.primary.grounded && self.companion.grounded {
                self.social_cooldown -= dt;
                if self.social_cooldown <= 0.0 {
                    self.start_social(vw, floor_y, px, gravity);
                }
            }
            return;
        }

        self.social_timer -= dt;
        self.social_tick += dt;
        let dx = self.companion.x - self.primary.x;
        let dy = (self.companion.y - self.primary.y).abs();

        // While approaching across heights, wait cleanly until both are grounded nearby
        if self.primary.grounded && self.companion.grounded && dy < 16.0 * px && dx.abs() > 38.0 * px {
            let walk_step = 30.0 * px * dt;
            if self.primary.anchored_to_bubble && !self.companion.anchored_to_bubble {
                // Move primary within current platform slightly or nudge toward partner on floor
            }
            let min_p = self.primary.standing_left.max(12.0 * px) + 8.0 * px;
            let max_p = self.primary.standing_right.min(vw - 12.0 * px) - 8.0 * px;
            if min_p < max_p && dx.abs() > 36.0 * px {
                self.primary.facing_left = dx < 0.0;
                self.primary.x = safe_clamp(self.primary.x + dx.signum() * walk_step, min_p, max_p);
            }
            let min_c = self.companion.standing_left.max(12.0 * px) + 8.0 * px;
            let max_c = self.companion.standing_right.min(vw - 12.0 * px) - 8.0 * px;
            if min_c < max_c && dx.abs() > 36.0 * px {
                self.companion.facing_left = dx > 0.0;
                self.companion.x = safe_clamp(self.companion.x - dx.signum() * walk_step, min_c, max_c);
            }
        }

        // Face each other!
        if self.primary.grounded && self.companion.grounded && dx.abs() > 2.0 * px {
            self.primary.facing_left = self.primary.x > self.companion.x;
            self.companion.facing_left = self.companion.x > self.primary.x;
        }

        if self.social_tick >= 0.65 {
            self.social_tick = 0.0;
            let mid_x = (self.primary.x + self.companion.x) * 0.5;
            let top_p_y = self.primary.y.min(self.companion.y) - 22.0 * px;
            match self.social_kind {
                0 => {
                    // Wave & heart chat
                    self.primary.spawn_particle(0, mid_x - 3.0 * px, top_p_y);
                    self.companion.spawn_particle(3, self.companion.x, self.companion.y - 22.0 * px);
                }
                1 => {
                    // Sync dance with notes & hearts
                    self.primary.spawn_particle(4, self.primary.x, self.primary.y - 22.0 * px);
                    self.companion.spawn_particle(0, self.companion.x, self.companion.y - 22.0 * px);
                }
                2 => {
                    // Shared coffee/read break
                    self.companion.spawn_particle(0, mid_x, top_p_y);
                }
                4 => {
                    // Duo laptop coding sparkles
                    self.primary.spawn_particle(5, self.primary.x + 6.0 * px, self.primary.y - 20.0 * px);
                    self.companion.spawn_particle(5, self.companion.x - 6.0 * px, self.companion.y - 20.0 * px);
                }
                _ => {}
            }
        }

        if self.social_timer <= 0.0 {
            self.social_active = false;
            self.social_cooldown = 7.5 + self.primary.rand_f32() * 5.0;
            if self.primary.grounded {
                self.primary.state = PetAnimationState::Idle;
                self.primary.patrol_timer = 1.4;
            }
            if self.companion.grounded {
                self.companion.state = PetAnimationState::Idle;
                self.companion.patrol_timer = 1.6;
            }
        }
    }

    fn start_social(&mut self, vw: f32, floor_y: f32, px: f32, gravity: f32) {
        self.social_active = true;
        self.social_kind = (self.primary.next_rand_u32() % 5) as u8;
        self.social_timer = 3.6;
        self.social_tick = 0.0;

        // If on different platforms, companion hops to primary's Y level cleanly!
        if (self.companion.y - self.primary.y).abs() > 14.0 * px || (self.companion.x - self.primary.x).abs() > 110.0 * px {
            let offset = if self.primary.x < vw * 0.5 { 26.0 * px } else { -26.0 * px };
            let target_x = safe_clamp(self.primary.x + offset, 22.0 * px, (vw - 22.0 * px).max(22.0 * px));
            let target_y = if self.primary.anchored_to_bubble { self.primary.y } else { floor_y };
            self.companion.launch_jump_to(target_x, target_y, self.primary.standing_bubble_id, px, gravity);
        }

        match self.social_kind {
            0 => {
                // Mutual wave + heart chat
                self.primary.state = PetAnimationState::Wave;
                self.primary.state_timer = 3.6;
                self.companion.state = PetAnimationState::Wave;
                self.companion.state_timer = 3.6;
                self.primary.spawn_particle(0, self.primary.x, self.primary.y - 22.0 * px);
            }
            1 => {
                // Synchronized celebratory dance!
                self.primary.state = PetAnimationState::Celebrate;
                self.primary.state_timer = 3.6;
                self.primary.anim_index = 0;
                self.companion.state = PetAnimationState::Celebrate;
                self.companion.state_timer = 3.6;
                self.companion.anim_index = 0;
            }
            2 => {
                // Coffee + book hangout
                self.primary.state = PetAnimationState::Coffee;
                self.primary.state_timer = 3.6;
                self.companion.state = PetAnimationState::Read;
                self.companion.state_timer = 3.6;
            }
            3 => {
                // Playful leapfrog spin over partner!
                let dir = if self.primary.x <= self.companion.x { 1.0 } else { -1.0 };
                let hop_target = safe_clamp(self.companion.x + dir * 24.0 * px, 22.0 * px, (vw - 22.0 * px).max(22.0 * px));
                self.primary.launch_jump_to(hop_target, self.companion.y, self.companion.standing_bubble_id, px, gravity);
                self.primary.state = PetAnimationState::Spin;
                self.primary.spawn_particle(3, self.primary.x, self.primary.y - 22.0 * px);
                self.companion.state = PetAnimationState::Celebrate;
                self.companion.state_timer = 2.8;
                self.social_timer = 2.8;
            }
            _ => {
                // Pair programming together
                self.primary.state = PetAnimationState::Laptop;
                self.primary.state_timer = 3.6;
                self.companion.state = PetAnimationState::Laptop;
                self.companion.state_timer = 3.6;
            }
        }
    }

    fn start_synced_social_beat(&mut self, beat: u64, vw: f32, floor_y: f32, px: f32, gravity: f32) {
        let h = splitmix64(self.sync_pair_seed ^ beat.wrapping_mul(0x9E37_79B9_7F4A_7C15));
        let kind = (h % 6) as u8;
        let center_norm = 0.28 + ((h >> 16) & 0xFF) as f32 / 255.0 * 0.44;
        let center_x = safe_clamp(vw * center_norm, 42.0 * px, (vw - 42.0 * px).max(42.0 * px));
        let span = 18.0 * px;

        let (lower_x, higher_x) = (center_x - span, center_x + span);
        let (target_primary_x, target_comp_x) = if self.sync_is_lower_id {
            (lower_x, higher_x)
        } else {
            (higher_x, lower_x)
        };

        // Anchor companion to primary's platform/floor height cleanly when far away
        if (self.companion.y - self.primary.y).abs() > 14.0 * px || (self.companion.x - target_comp_x).abs() > 80.0 * px {
            let ty = if self.primary.anchored_to_bubble { self.primary.y } else { floor_y };
            self.companion.launch_jump_to(target_comp_x, ty, self.primary.standing_bubble_id, px, gravity);
        }

        let swap = (h & 8) != 0;
        let (state_a, state_b) = match kind {
            0 => (PetAnimationState::Wave, PetAnimationState::Wave),
            1 => (PetAnimationState::Celebrate, PetAnimationState::Celebrate),
            2 => if swap {
                (PetAnimationState::Read, PetAnimationState::Coffee)
            } else {
                (PetAnimationState::Coffee, PetAnimationState::Read)
            },
            3 => if swap {
                (PetAnimationState::Celebrate, PetAnimationState::Spin)
            } else {
                (PetAnimationState::Spin, PetAnimationState::Celebrate)
            },
            4 => (PetAnimationState::Laptop, PetAnimationState::Laptop),
            _ => (PetAnimationState::Stretch, PetAnimationState::Peek),
        };

        let (p_state, c_state) = if self.sync_is_lower_id { (state_a, state_b) } else { (state_b, state_a) };

        self.social_active = true;
        self.social_kind = kind.min(4);
        self.social_timer = 3.4;
        self.social_tick = 0.0;

        if p_state == PetAnimationState::Spin {
            self.primary.launch_jump_to(target_primary_x, self.companion.y, self.companion.standing_bubble_id, px, gravity);
            self.primary.state = PetAnimationState::Spin;
            self.primary.spawn_particle(3, self.primary.x, self.primary.y - 22.0 * px);
        } else {
            self.primary.state = p_state;
            self.primary.state_timer = 3.4;
            self.primary.anim_index = 0;
            self.primary.anim_timer = 0.0;
        }

        if c_state == PetAnimationState::Spin {
            self.companion.launch_jump_to(target_comp_x, self.primary.y, self.primary.standing_bubble_id, px, gravity);
            self.companion.state = PetAnimationState::Spin;
            self.companion.spawn_particle(3, self.companion.x, self.companion.y - 22.0 * px);
        } else {
            self.companion.state = c_state;
            self.companion.state_timer = 3.4;
            self.companion.anim_index = 0;
            self.companion.anim_timer = 0.0;
        }
    }

    #[allow(clippy::too_many_arguments)]
    pub fn step(
        &mut self,
        dt_sec: f32,
        scroll_dy: f32,
        bubbles: &[PlatformBubble],
        viewport_w: f32,
        viewport_h: f32,
        top_inset: f32,
        bottom_inset: f32,
        pixel_size: f32,
        out_rects: &mut [f32],
        out_colors: &mut [i32],
        palette_mode: PetPaletteMode,
        accent_argb: u32,
    ) -> PetStepOutput {
        let px = pixel_size.max(1.0);
        let vw = viewport_w.max(64.0);
        let vh = viewport_h.max(64.0);
        let top_y = top_inset.max(0.0);
        let floor_y = Self::floor_y(vh, bottom_inset, top_y);
        self.last_vw = vw;
        self.last_top_y = top_y;
        self.last_floor_y = floor_y;
        let dt = dt_sec.clamp(0.0, 0.05);
        if self.sync_server_time_sec > 0.0 {
            self.sync_server_time_sec += dt as f64;
        }
        let gravity = 460.0 * px;

        if !self.primary.initialized {
            self.primary.pick_spawn(bubbles, vw, top_y, floor_y, px, false);
        } else if self.primary.state != PetAnimationState::Carried
            && !self.primary.anchored_to_bubble
            && self.primary.grounded
            && !bubbles.is_empty()
            && !self.user_typing
            && self.user_typing_tail <= 0.0
            && !self.social_active
        {
            // Only hop up from initial empty-list spawn if bubbles appeared right away
            if self.primary.patrol_timer > 2.0 && self.primary.state == PetAnimationState::Wave {
                self.primary.pick_spawn(bubbles, vw, top_y, floor_y, px, false);
            }
        }

        if !self.user_typing && self.user_typing_tail > 0.0 {
            self.user_typing_tail = (self.user_typing_tail - dt).max(0.0);
        }

        if self.pending_chat_event != 0 && self.primary.state != PetAnimationState::Carried {
            let ev = self.pending_chat_event;
            self.pending_chat_event = 0;
            self.primary.sleep_idle_timer = 0.0;
            if ev == 1 {
                self.primary.state = PetAnimationState::Wave;
                self.primary.state_timer = 1.5;
                self.primary.anim_index = 0;
                self.primary.anim_timer = 0.0;
                self.primary.spawn_particle(5, self.primary.x - 6.0 * px, self.primary.y - 22.0 * px);
                self.primary.spawn_particle(5, self.primary.x + 6.0 * px, self.primary.y - 24.0 * px);
                if self.companion_active && self.companion.initialized {
                    self.companion.spawn_particle(0, self.companion.x, self.companion.y - 22.0 * px);
                }
            } else if ev == 2 {
                self.primary.spawn_particle(3, self.primary.x + 2.0 * px, self.primary.y - 24.0 * px);
                if !self.user_typing && !self.primary.try_jump_to_bubble(bubbles, vw, top_y, floor_y, px, gravity) {
                    self.primary.state = PetAnimationState::Inspect;
                    self.primary.state_timer = 3.0;
                    self.primary.inspect_phase = 0.0;
                    self.primary.inspect_excl_emitted = true;
                }
                if self.companion_active && self.companion.initialized && self.companion.state != PetAnimationState::Carried {
                    self.companion.state = PetAnimationState::Wave;
                    self.companion.state_timer = 1.4;
                    self.companion.spawn_particle(0, self.companion.x, self.companion.y - 22.0 * px);
                }
            }
        }

        let primary_typing_hold = if self.user_typing || self.user_typing_tail > 0.0 {
            let ratio = if self.companion_active && self.companion_typing { 0.66 } else { 0.72 };
            Some(vw * ratio)
        } else {
            None
        };

        self.primary.step_physics(
            dt,
            scroll_dy,
            bubbles,
            vw,
            top_y,
            floor_y,
            px,
            gravity,
            primary_typing_hold,
            self.social_active,
        );

        // Initialize & step soft-green companion when active!
        if self.companion_active {
            if !self.companion.initialized {
                self.companion.x = (vw * 0.72).clamp(24.0 * px, (vw - 24.0 * px).max(24.0 * px));
                self.companion.y = top_y + 24.0 * px;
                self.companion.vx = -22.0 * px;
                self.companion.vy = 18.0 * px;
                self.companion.grounded = false;
                self.companion.anchored_to_bubble = false;
                self.companion.fall_distance = 48.0 * px;
                self.companion.parachute_timer = 0.0;
                self.companion.use_umbrella = false;
                self.companion.state = PetAnimationState::Parachute;
                self.companion.appear_progress = 0.0;
                self.companion.last_px = px;
                self.companion.initialized = true;
            }

            let companion_typing_hold = if self.companion_typing {
                let ratio = if self.user_typing { 0.34 } else { 0.44 };
                Some(vw * ratio)
            } else {
                None
            };

            self.companion.step_physics(
                dt,
                scroll_dy,
                bubbles,
                vw,
                top_y,
                floor_y,
                px,
                gravity,
                companion_typing_hold,
                self.social_active,
            );

            self.step_social(dt, vw, floor_y, px, gravity);

            // Advance monotonic lock clock and release expired remote holds (>250ms TTL)
            self.sim_time_ms = self.sim_time_ms.saturating_add((dt * 1000.0).round().max(1.0) as u64);
            if self.primary.remote_target.is_some() && self.sim_time_ms > self.primary_remote_lock_until_ms {
                self.primary.remote_target = None;
                self.primary.on_drag_end(self.primary.remote_vel.0 * 0.4, self.primary.remote_vel.1 * 0.4);
            }
            if self.companion.remote_target.is_some() && self.sim_time_ms > self.companion_remote_lock_until_ms {
                self.companion.remote_target = None;
                self.companion.on_drag_end(self.companion.remote_vel.0 * 0.4, self.companion.remote_vel.1 * 0.4);
            }

            // Momentum transfer when throwing one pet into the other (outside choreographed social beats)
            if !self.social_active && self.primary.initialized && self.companion.initialized {
                let dx = self.companion.x - self.primary.x;
                let dy = self.companion.y - self.primary.y;
                if dx.hypot(dy) <= 22.0 * px {
                    let p_speed = self.primary.vx.hypot(self.primary.vy);
                    let c_speed = self.companion.vx.hypot(self.companion.vy);
                    let p_throw_air = !self.primary.grounded
                        && !matches!(self.primary.state, PetAnimationState::Spin | PetAnimationState::Parachute)
                        && p_speed > 130.0 * px;
                    let c_throw_air = !self.companion.grounded
                        && !matches!(self.companion.state, PetAnimationState::Spin | PetAnimationState::Parachute)
                        && c_speed > 130.0 * px;
                    if p_throw_air && !self.local_dragging_companion && self.companion.state != PetAnimationState::Carried {
                        self.companion.grounded = false;
                        self.companion.anchored_to_bubble = false;
                        self.companion.vx += self.primary.vx * 0.65;
                        self.companion.vy = (self.primary.vy * 0.55).min(-180.0 * px);
                        self.primary.vx *= -0.35;
                        self.primary.vy *= -0.35;
                        self.companion.spawn_particle(4, self.companion.x, self.companion.y - 16.0 * px);
                    } else if c_throw_air && !self.local_dragging_primary && self.primary.state != PetAnimationState::Carried {
                        self.primary.grounded = false;
                        self.primary.anchored_to_bubble = false;
                        self.primary.vx += self.companion.vx * 0.65;
                        self.primary.vy = (self.companion.vy * 0.55).min(-180.0 * px);
                        self.companion.vx *= -0.35;
                        self.companion.vy *= -0.35;
                        self.primary.spawn_particle(4, self.primary.x, self.primary.y - 16.0 * px);
                    }
                }
            }

            // Both typing behind laptops on bottom bar -> periodic heart between them!
            if self.user_typing && self.companion_typing && (self.primary.effect_phase % 1.9) < dt * 1.2 {
                let mid_x = (self.primary.x + self.companion.x) * 0.5;
                self.primary.spawn_particle(0, mid_x, floor_y - 22.0 * px);
            }
        }

        let primary_palette = Self::resolve_palette(palette_mode, accent_argb);
        let companion_palette = Self::resolve_palette(PetPaletteMode::SoftGreen, accent_argb);

        let mut written = 0usize;
        let cap = (out_rects.len() / 4).min(out_colors.len());

        let comp_res = if self.companion_active {
            Some(self.companion.render_actor(
                bubbles,
                floor_y,
                px,
                &companion_palette,
                out_rects,
                out_colors,
                &mut written,
                cap,
                0xFF7BE0A0,
                self.render_companion,
            ))
        } else {
            None
        };

        let prim_res = self.primary.render_actor(
            bubbles,
            floor_y,
            px,
            &primary_palette,
            out_rects,
            out_colors,
            &mut written,
            cap,
            accent_argb,
            self.render_primary,
        );

        let all_settled = prim_res.is_settled
            && scroll_dy.abs() < 0.01
            && !self.user_typing
            && !self.companion_typing
            && !self.social_active
            && comp_res.map_or(true, |c| c.is_settled);

        let comp = comp_res.unwrap_or_default();

        PetStepOutput {
            rect_count: written,
            hit_left: prim_res.hit_left,
            hit_top: prim_res.hit_top,
            hit_right: prim_res.hit_right,
            hit_bottom: prim_res.hit_bottom,
            state: self.primary.state as i32,
            is_settled: all_settled,
            shadow: prim_res.shadow,
            companion_visible: self.companion_active,
            companion_hit_left: comp.hit_left,
            companion_hit_top: comp.hit_top,
            companion_hit_right: comp.hit_right,
            companion_hit_bottom: comp.hit_bottom,
            companion_shadow: comp.shadow,
            primary_facing_left: self.primary.facing_left,
            companion_facing_left: self.companion.facing_left,
            companion_state: self.companion.state as i32,
            primary_center_x: prim_res.body_center_x,
            primary_bottom_y: prim_res.body_bottom_y,
            primary_scale_y: prim_res.body_scale_y,
            companion_center_x: comp.body_center_x,
            companion_bottom_y: comp.body_bottom_y,
            companion_scale_y: comp.body_scale_y,
        }
    }
}

fn emit_solid_rect(
    left: f32,
    top: f32,
    width: f32,
    height: f32,
    argb: u32,
    out_rects: &mut [f32],
    out_colors: &mut [i32],
    written: &mut usize,
    cap: usize,
) {
    if *written >= cap {
        return;
    }
    let base = *written * 4;
    out_rects[base] = left;
    out_rects[base + 1] = top;
    out_rects[base + 2] = left + width;
    out_rects[base + 3] = top + height;
    out_colors[*written] = argb as i32;
    *written += 1;
}

#[allow(clippy::too_many_arguments)]
fn emit_frame_scaled(
    frame: SpriteFrame,
    origin_x: f32,
    origin_y: f32,
    px: f32,
    scale_y: f32,
    flip_x: bool,
    alpha_byte: u32,
    palette: &[u32],
    out_rects: &mut [f32],
    out_colors: &mut [i32],
    written: &mut usize,
    cap: usize,
) {
    let start = frame.span_start as usize;
    let end = start + frame.span_len as usize;
    let fw = frame.width as f32;
    let row_h = (px * scale_y).max(1.0);
    for span in &SPANS[start..end] {
        if *written >= cap {
            return;
        }
        let sx = span.x as f32;
        let sw = span.w as f32;
        let sy = span.y as f32;
        let left = if flip_x {
            origin_x + (fw - sx - sw) * px
        } else {
            origin_x + sx * px
        };
        let top = origin_y + sy * px * scale_y;
        let right = left + sw * px;
        let bottom = top + row_h;

        let base = *written * 4;
        out_rects[base] = left;
        out_rects[base + 1] = top;
        out_rects[base + 2] = right;
        out_rects[base + 3] = bottom;

        let raw = palette[span.color_idx as usize];
        let modulated = if alpha_byte >= 255 {
            raw
        } else {
            let orig_a = (raw >> 24) & 0xFF;
            let final_a = (orig_a * alpha_byte) / 255;
            (final_a << 24) | (raw & 0x00FF_FFFF)
        };
        out_colors[*written] = modulated as i32;
        *written += 1;
    }
}

#[inline]
fn splitmix64(mut x: u64) -> u64 {
    x = x.wrapping_add(0x9E37_79B9_7F4A_7C15);
    x = (x ^ (x >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
    x = (x ^ (x >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
    x ^ (x >> 31)
}

#[inline]
fn safe_clamp(val: f32, a: f32, b: f32) -> f32 {
    let (lo, hi) = if a <= b { (a, b) } else { (b, a) };
    if val.is_nan() {
        return lo;
    }
    val.max(lo).min(hi)
}

fn scale_rgb(argb: u32, factor: f32) -> u32 {
    let a = (argb >> 24) & 0xFF;
    let r = (((argb >> 16) & 0xFF) as f32 * factor).clamp(0.0, 255.0) as u32;
    let g = (((argb >> 8) & 0xFF) as f32 * factor).clamp(0.0, 255.0) as u32;
    let b = ((argb & 0xFF) as f32 * factor).clamp(0.0, 255.0) as u32;
    (a << 24) | (r << 16) | (g << 8) | b
}

fn blend_to_white(argb: u32, t: f32) -> u32 {
    let a = (argb >> 24) & 0xFF;
    let r0 = ((argb >> 16) & 0xFF) as f32;
    let g0 = ((argb >> 8) & 0xFF) as f32;
    let b0 = (argb & 0xFF) as f32;
    let r = (r0 + (255.0 - r0) * t).clamp(0.0, 255.0) as u32;
    let g = (g0 + (255.0 - g0) * t).clamp(0.0, 255.0) as u32;
    let b = (b0 + (255.0 - b0) * t).clamp(0.0, 255.0) as u32;
    (a << 24) | (r << 16) | (g << 8) | b
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sprites_and_idle_emit_valid_quads() {
        let mut world = PetWorldState::new(42);
        let mut rects = [0.0f32; 1024 * 4];
        let mut colors = [0i32; 1024];
        let out = world.step(0.016, 0.0, &[], 360.0, 640.0, 48.0, 64.0, 2.0, &mut rects, &mut colors, PetPaletteMode::Classic, 0);
        assert!(out.rect_count > 10);
        assert!(out.hit_right > out.hit_left);
        assert!(out.hit_bottom > out.hit_top);
    }

    #[test]
    fn bubble_landing_delayed_spawn_and_id_tracking_work() {
        let mut world = PetWorldState::new(7);
        let mut rects = [0.0f32; 1024 * 4];
        let mut colors = [0i32; 1024];
        world.step(0.016, 0.0, &[], 360.0, 640.0, 48.0, 64.0, 2.0, &mut rects, &mut colors, PetPaletteMode::RustOrange, 0);
        assert!(!world.anchored_to_bubble);

        let bubbles = [PlatformBubble {
            id: 101,
            left: 40.0,
            top: 300.0,
            right: 260.0,
            bottom: 380.0,
        }];
        let out = world.step(0.016, 0.0, &bubbles, 360.0, 640.0, 48.0, 64.0, 2.0, &mut rects, &mut colors, PetPaletteMode::RustOrange, 0);
        assert!(world.anchored_to_bubble);
        assert_eq!(world.standing_bubble_id, 101);
        assert_eq!(out.state, PetAnimationState::Inspect as i32);
        assert!((world.y - 300.0).abs() < 0.01);

        let shifted = [PlatformBubble {
            id: 101,
            left: 40.0,
            top: 260.0,
            right: 260.0,
            bottom: 340.0,
        }];
        world.step(0.016, 0.0, &shifted, 360.0, 640.0, 48.0, 64.0, 2.0, &mut rects, &mut colors, PetPaletteMode::RustOrange, 0);
        assert!((world.y - 260.0).abs() < 0.01);
    }

    #[test]
    fn prefers_open_headroom_bubble_side() {
        let mut world = PetWorldState::new(5);
        let mut rects = [0.0f32; 1024 * 4];
        let mut colors = [0i32; 1024];
        let upper_right = PlatformBubble { id: 1, left: 160.0, top: 200.0, right: 330.0, bottom: 298.0 };
        let lower_wide = PlatformBubble { id: 2, left: 20.0, top: 300.0, right: 320.0, bottom: 380.0 };
        assert!(PetWorldState::spot_has_clear_headroom(&[upper_right, lower_wide], 1, 70.0, 2.0));
        assert!(!PetWorldState::spot_has_clear_headroom(&[upper_right, lower_wide], 1, 240.0, 2.0));
        let spot = PetWorldState::find_clear_spot_on_bubble(&[upper_right, lower_wide], 1, 360.0, 2.0, 0.8);
        assert!(spot.is_some());
        assert!(spot.unwrap() < 150.0);
        let _ = world.step(0.016, 0.0, &[upper_right, lower_wide], 360.0, 640.0, 48.0, 64.0, 2.0, &mut rects, &mut colors, PetPaletteMode::Classic, 0);
        assert!(world.anchored_to_bubble);
    }

    #[test]
    fn long_fall_deploys_parachute_and_lands_on_bottom_panel() {
        let mut world = PetWorldState::new(99);
        let mut rects = [0.0f32; 1024 * 4];
        let mut colors = [0i32; 1024];
        world.initialized = true;
        world.grounded = false;
        world.x = 180.0;
        world.y = 80.0;
        world.vy = 20.0;

        let mut saw_parachute = false;
        for _ in 0..220 {
            let out = world.step(0.03, 0.0, &[], 360.0, 640.0, 40.0, 56.0, 2.0, &mut rects, &mut colors, PetPaletteMode::ThemeAccent, 0xFF33AAFF);
            if out.state == PetAnimationState::Parachute as i32 {
                saw_parachute = true;
            }
            if world.grounded {
                break;
            }
        }
        assert!(saw_parachute);
        assert!(world.grounded);
        assert!((world.y - 584.0).abs() < 0.5);
    }

    #[test]
    fn tall_message_never_falls_into_void_when_floor_rises() {
        let mut world = PetWorldState::new(31);
        let mut rects = [0.0f32; 1024 * 4];
        let mut colors = [0i32; 1024];
        world.step(0.016, 0.0, &[], 360.0, 640.0, 40.0, 52.0, 2.0, &mut rects, &mut colors, PetPaletteMode::Classic, 0);
        // Simulate keyboard opening (bottom_inset rises dramatically to 260) -> Clawd must ride floor_y!
        world.step(0.016, 0.0, &[], 360.0, 640.0, 40.0, 260.0, 2.0, &mut rects, &mut colors, PetPaletteMode::Classic, 0);
        assert!(world.grounded);
        assert!((world.y - 380.0).abs() < 0.5);

        // Even while dragged below floor_y, collider prevents falling past floor_y
        world.on_drag_start(180.0, 500.0);
        world.on_drag_move(180.0, 620.0);
        world.step(0.016, 0.0, &[], 360.0, 640.0, 40.0, 260.0, 2.0, &mut rects, &mut colors, PetPaletteMode::Classic, 0);
        assert!(world.y <= 380.01);
        world.on_drag_end(0.0, 300.0);
        world.step(0.05, 0.0, &[], 360.0, 640.0, 40.0, 260.0, 2.0, &mut rects, &mut colors, PetPaletteMode::Classic, 0);
        assert!(world.grounded);
        assert!((world.y - 380.0).abs() < 0.5);
    }

    #[test]
    fn user_typing_smoothly_spawns_laptop_clawd_on_bottom_panel() {
        let mut world = PetWorldState::new(17);
        let mut rects = [0.0f32; 1024 * 4];
        let mut colors = [0i32; 1024];
        let bubbles = [PlatformBubble { id: 77, left: 40.0, top: 180.0, right: 300.0, bottom: 260.0 }];
        world.step(0.016, 0.0, &bubbles, 360.0, 640.0, 40.0, 56.0, 2.0, &mut rects, &mut colors, PetPaletteMode::RustOrange, 0);
        assert!(world.anchored_to_bubble);

        world.set_typing(true);
        let out = world.step(0.03, 0.0, &bubbles, 360.0, 640.0, 40.0, 56.0, 2.0, &mut rects, &mut colors, PetPaletteMode::RustOrange, 0);
        assert_eq!(out.state, PetAnimationState::Laptop as i32);
        assert!(!world.anchored_to_bubble);
        assert!((world.y - 584.0).abs() < 0.5);
    }

    #[test]
    fn soft_green_companion_and_social_play_emit_distinct_green_clawd() {
        let mut world = PetWorldState::new(23);
        let mut rects = [0.0f32; 1024 * 4];
        let mut colors = [0i32; 1024];
        world.set_companion(true, false);
        let mut saw_soft_green = false;
        let mut last_out = PetStepOutput::default();
        for _ in 0..160 {
            last_out = world.step(0.05, 0.0, &[], 360.0, 640.0, 40.0, 56.0, 2.0, &mut rects, &mut colors, PetPaletteMode::RustOrange, 0);
            for &c in &colors[..last_out.rect_count] {
                if (c as u32 & 0x00FF_FFFF) == 0x007B_E0A0 {
                    saw_soft_green = true;
                    break;
                }
            }
        }
        assert!(last_out.companion_visible);
        assert!(last_out.companion_hit_right > last_out.companion_hit_left);
        assert!(saw_soft_green);
    }

    #[test]
    fn idle_transitions_to_sleep_and_tap_wakes_with_dance() {
        let mut world = PetWorldState::new(11);
        let mut rects = [0.0f32; 1024 * 4];
        let mut colors = [0i32; 1024];
        world.step(0.016, 0.0, &[], 360.0, 640.0, 40.0, 40.0, 2.0, &mut rects, &mut colors, PetPaletteMode::Classic, 0);
        for _ in 0..240 {
            world.grounded = true;
            world.patrol_timer = 100.0;
            if world.state == PetAnimationState::Wave {
                world.state_timer = 0.0;
            }
            world.step(0.05, 0.0, &[], 360.0, 640.0, 40.0, 40.0, 2.0, &mut rects, &mut colors, PetPaletteMode::Classic, 0);
        }
        assert_eq!(world.state, PetAnimationState::Sleep);

        world.on_tap();
        let out = world.step(0.016, 0.0, &[], 360.0, 640.0, 40.0, 40.0, 2.0, &mut rects, &mut colors, PetPaletteMode::Classic, 0);
        assert_eq!(world.state, PetAnimationState::Dance);
        assert!(out.rect_count > 10);
    }

    #[test]
    fn drag_throw_and_chat_events_work() {
        let mut world = PetWorldState::new(77);
        let mut rects = [0.0f32; 1024 * 4];
        let mut colors = [0i32; 1024];
        let bubbles = [PlatformBubble {
            id: 500,
            left: 30.0,
            top: 320.0,
            right: 280.0,
            bottom: 400.0,
        }];
        world.step(0.016, 0.0, &bubbles, 360.0, 640.0, 40.0, 40.0, 2.0, &mut rects, &mut colors, PetPaletteMode::Classic, 0);
        world.on_drag_start(150.0, 120.0);
        assert_eq!(world.state, PetAnimationState::Carried);
        world.on_drag_move(175.0, 140.0);
        assert!((world.x - 175.0).abs() < 0.01);
        world.on_drag_end(420.0, -320.0);
        assert!(!world.grounded);

        world.on_chat_event(1);
        let out = world.step(0.016, 0.0, &bubbles, 360.0, 640.0, 40.0, 40.0, 2.0, &mut rects, &mut colors, PetPaletteMode::Classic, 0);
        assert_eq!(out.state, PetAnimationState::Wave as i32);
    }

    #[test]
    fn degenerate_bounds_and_scroll_never_panic() {
        let mut world = PetWorldState::new(19);
        let mut rects = [0.0f32; 1024 * 4];
        let mut colors = [0i32; 1024];
        let tiny_bubble = [PlatformBubble {
            id: 99,
            left: 100.0,
            top: 300.0,
            right: 112.0,
            bottom: 340.0,
        }];
        let out = world.step(0.016, 120.0, &tiny_bubble, 200.0, 320.0, 220.0, 120.0, 2.5, &mut rects, &mut colors, PetPaletteMode::RustOrange, 0);
        assert!(out.rect_count > 0);
    }

    #[test]
    fn dm_synced_choreography_mirrors_identically_for_both_users() {
        let mut alice = PetWorldState::new(101);
        let mut bob = PetWorldState::new(202);
        let mut rects_a = [0.0f32; 1024 * 4];
        let mut colors_a = [0i32; 1024];
        let mut rects_b = [0.0f32; 1024 * 4];
        let mut colors_b = [0i32; 1024];

        let pair_seed = 0xDEAD_BEEF_CAFE_BABEu64;
        // Pick beat=2 -> sync_server_time_sec = 12.1s
        alice.set_companion_sync(true, false, pair_seed, true, 12.1);
        bob.set_companion_sync(true, false, pair_seed, false, 12.1);

        // Step through initial parachute drop (~6.5s) onto floor_y so both pets land cleanly
        for _ in 0..140 {
            alice.step(0.05, 0.0, &[], 360.0, 640.0, 40.0, 56.0, 2.0, &mut rects_a, &mut colors_a, PetPaletteMode::RustOrange, 0);
            bob.step(0.05, 0.0, &[], 360.0, 640.0, 40.0, 56.0, 2.0, &mut rects_b, &mut colors_b, PetPaletteMode::RustOrange, 0);
        }

        // Advance cleanly to next beat (24.05s -> beat 4) so both are grounded and enter beat 4 together!
        alice.set_companion_sync(true, false, pair_seed, true, 24.05);
        bob.set_companion_sync(true, false, pair_seed, false, 24.05);
        alice.step(0.016, 0.0, &[], 360.0, 640.0, 40.0, 56.0, 2.0, &mut rects_a, &mut colors_a, PetPaletteMode::RustOrange, 0);
        bob.step(0.016, 0.0, &[], 360.0, 640.0, 40.0, 56.0, 2.0, &mut rects_b, &mut colors_b, PetPaletteMode::RustOrange, 0);

        assert_eq!(alice.primary.state, bob.companion.state);
        assert_eq!(bob.primary.state, alice.companion.state);
    }

    #[test]
    fn simultaneous_dual_pet_locks_never_steal_local_drag() {
        let mut world = PetWorldState::new(77);
        world.set_companion_sync(true, false, 999, true, 1.0);
        let mut rects = [0.0f32; 1024 * 4];
        let mut colors = [0i32; 1024];
        for _ in 0..30 {
            world.step(0.05, 0.0, &[], 360.0, 640.0, 40.0, 56.0, 2.0, &mut rects, &mut colors, PetPaletteMode::Classic, 0);
        }

        // Player grabs primary locally while peer remotely grabs companion
        world.on_drag_start_target(false, 120.0, 300.0);
        world.apply_remote_grab(false, 0.75, 0.25);

        // Remote attempt to grab primary must NOT override active local drag
        world.apply_remote_grab(true, 0.1, 0.1);
        world.on_drag_move_target(false, 150.0, 280.0);
        assert!((world.primary.x - 150.0).abs() < 1.0);
        assert!(world.companion.remote_target.is_some());

        world.on_drag_end_target(false, 200.0, -300.0);
        assert_eq!(world.local_dragging_primary, false);
    }

    #[test]
    fn custom_pet_keeps_props_and_particles_without_body() {
        let mut world = PetWorldState::new(314);
        let mut rects = [0.0f32; 1024 * 4];
        let mut colors = [0i32; 1024];
        world.primary.state = PetAnimationState::Sleep;
        world.primary.appear_progress = 1.0;
        world.primary.spawn_particle(1, 180.0, 480.0);

        world.set_render_mask(true, true);
        let with_body = world.step(0.016, 0.0, &[], 360.0, 640.0, 40.0, 56.0, 2.0, &mut rects, &mut colors, PetPaletteMode::Classic, 0);

        world.set_render_mask(false, false);
        let without_body = world.step(0.016, 0.0, &[], 360.0, 640.0, 40.0, 56.0, 2.0, &mut rects, &mut colors, PetPaletteMode::Classic, 0);

        assert!(with_body.rect_count > without_body.rect_count, "body sprite should be omitted when render_primary is false");
        assert!(without_body.rect_count > 0, "nightcap prop and Zzz particle must still emit for custom pets");
        assert!(without_body.primary_scale_y > 0.5 && without_body.primary_scale_y < 1.5);
    }
}
