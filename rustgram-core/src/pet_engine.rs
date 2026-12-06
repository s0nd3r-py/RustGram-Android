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
    Inspect = 8, // Sweeping magnifying glass across the message
    Read = 9,    // Wearing glasses & holding a page
    Laptop = 10, // Typing on laptop
    Coffee = 11, // Sipping warm steaming pixel coffee on message bubble
    Carried = 12, // Grabbed/dragged by user finger
    Spin = 13,   // Celebration mid-air flip
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum PetPaletteMode {
    Classic = 0,
    RustOrange = 1,
    ThemeAccent = 2,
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
    kind: u8, // 0=heart, 1=z_big, 2=z_small, 3=excl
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
}

pub struct PetWorldState {
    initialized: bool,
    anchored_to_bubble: bool,
    standing_bubble_id: i32,
    pub x: f32,
    pub y: f32,
    pub vx: f32,
    pub vy: f32,
    pub facing_left: bool,
    pub grounded: bool,
    pub state: PetAnimationState,
    pub fall_distance: f32,
    use_umbrella: bool,
    state_timer: f32,
    anim_timer: f32,
    anim_index: usize,
    blink_timer: f32,
    is_blinking: bool,
    sleep_idle_timer: f32,
    patrol_timer: f32,
    standing_left: f32,
    standing_right: f32,
    standing_y: f32,
    particle_timer: f32,
    parachute_timer: f32,
    inspect_phase: f32,
    inspect_excl_emitted: bool,
    pending_chat_event: i32,
    last_px: f32,
    particles: [FloatingParticle; 12],
    rng: u32,
}

impl Default for PetWorldState {
    fn default() -> Self {
        Self::new(0x5275_7374)
    }
}

impl PetWorldState {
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
            blink_timer: 2.6,
            is_blinking: false,
            sleep_idle_timer: 0.0,
            patrol_timer: 1.6,
            standing_left: 0.0,
            standing_right: 0.0,
            standing_y: 0.0,
            particle_timer: 0.0,
            parachute_timer: 0.0,
            inspect_phase: 0.0,
            inspect_excl_emitted: false,
            pending_chat_event: 0,
            last_px: 2.0,
            particles: [FloatingParticle::default(); 12],
            rng: if seed == 0 { 0x6D2B_79F5 } else { seed },
        }
    }

    pub fn reset(&mut self) {
        let seed = self.rng;
        *self = Self::new(seed);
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

    pub fn on_chat_event(&mut self, event_kind: i32) {
        if self.state == PetAnimationState::Carried {
            return;
        }
        self.sleep_idle_timer = 0.0;
        self.is_blinking = false;
        if event_kind == 3 {
            // Double tap -> joyous spin flip with hearts + sparkles + notes!
            let px = self.last_px.max(1.5);
            self.grounded = false;
            self.anchored_to_bubble = false;
            self.standing_bubble_id = 0;
            self.vy = -260.0 * px;
            self.vx = if self.facing_left { -35.0 * px } else { 35.0 * px };
            self.state = PetAnimationState::Spin;
            self.fall_distance = 0.0;
            self.parachute_timer = 0.0;
            self.spawn_particle(0, self.x - 6.0 * px, self.y - 22.0 * px);
            self.spawn_particle(4, self.x + 6.0 * px, self.y - 24.0 * px);
            self.spawn_particle(5, self.x, self.y - 26.0 * px);
            return;
        }
        self.pending_chat_event = event_kind;
    }

    fn next_rand_u32(&mut self) -> u32 {
        let mut x = self.rng;
        x ^= x << 13;
        x ^= x >> 17;
        x ^= x << 5;
        self.rng = if x == 0 { 0x6D2B_79F5 } else { x };
        self.rng
    }

    fn rand_f32(&mut self) -> f32 {
        (self.next_rand_u32() & 0x00FF_FFFF) as f32 / 16_777_216.0
    }

    pub fn on_tap(&mut self) {
        self.sleep_idle_timer = 0.0;
        self.is_blinking = false;
        self.state = PetAnimationState::Dance;
        self.state_timer = 2.6;
        self.anim_index = 0;
        self.anim_timer = 0.0;
        self.particle_timer = 0.0;
        self.vx = 0.0;
        for i in 0..3 {
            let offset_x = (i as f32 - 1.0) * 14.0;
            self.spawn_particle(0, self.x + offset_x, self.y - 30.0);
        }
    }

    fn spawn_particle(&mut self, kind: u8, px: f32, py: f32) {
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
            0 | 4 => -52.0 - self.rand_f32() * 24.0, // heart / note
            3 => -36.0,                              // excl
            5 => -40.0 - self.rand_f32() * 18.0,     // sparkle
            6 => -18.0 - self.rand_f32() * 10.0,     // coffee steam
            _ => -26.0 - self.rand_f32() * 14.0,     // Zzz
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

    fn floor_y(viewport_h: f32, bottom_inset: f32, top_inset: f32) -> f32 {
        (viewport_h - bottom_inset).max(top_inset + 48.0)
    }

    fn spot_has_clear_headroom(bubbles: &[PlatformBubble], idx: usize, spot_x: f32, px: f32) -> bool {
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

    fn find_clear_spot_on_bubble(bubbles: &[PlatformBubble], idx: usize, viewport_w: f32, px: f32, rand_unit: f32) -> Option<f32> {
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

    fn pick_spawn(&mut self, bubbles: &[PlatformBubble], viewport_w: f32, top_y: f32, floor_y: f32, px: f32) {
        let min_w = 24.0 * px;
        let preferred_y = top_y + (floor_y - top_y) * 0.38;

        let mut best_clear: Option<(usize, f32, f32)> = None;
        let mut best_any: Option<(usize, f32, f32)> = None;

        for (i, b) in bubbles.iter().enumerate() {
            if (b.right - b.left) < min_w || (b.bottom - b.top) < 8.0 * px {
                continue;
            }
            if b.top < top_y + 22.0 * px || b.top > floor_y - 4.0 * px {
                continue;
            }
            let dist = (b.top - preferred_y).abs();
            let ru = self.rand_f32();
            if let Some(spot_x) = Self::find_clear_spot_on_bubble(bubbles, i, viewport_w, px, ru) {
                if best_clear.map_or(true, |cur| dist < cur.2) {
                    best_clear = Some((i, spot_x, dist));
                }
            }
                let right_edge = (viewport_w - 14.0 * px).max(14.0 * px);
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
            self.state_timer = 3.4;
            self.inspect_phase = 0.0;
            self.inspect_excl_emitted = false;
        } else {
            self.x = (viewport_w * 0.5).max(16.0 * px);
            self.y = floor_y;
            self.standing_bubble_id = 0;
            self.standing_left = 10.0 * px;
            self.standing_right = (viewport_w - 10.0 * px).max(20.0 * px);
            self.standing_y = floor_y;
            self.anchored_to_bubble = false;
            self.state = PetAnimationState::Wave;
            self.state_timer = 1.05;
        }
        self.vx = 0.0;
        self.vy = 0.0;
        self.grounded = true;
        self.anim_index = 0;
        self.anim_timer = 0.0;
        self.patrol_timer = 2.6;
        self.sleep_idle_timer = 0.0;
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
            if b.top < top_y + 22.0 * px || b.top > floor_y {
                continue;
            }
            if x >= b.left + pad && x <= b.right - pad && prev_y <= b.top + tol && next_y >= b.top {
                let is_clear = Self::spot_has_clear_headroom(bubbles, i, x, px);
                if let Some((best_i, best_b)) = hit {
                    let best_clear = Self::spot_has_clear_headroom(bubbles, best_i, x, px);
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
            if b.top < top_y + 22.0 * px || b.top > floor_y - 4.0 * px {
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
                if let Some(spot_x) = Self::find_clear_spot_on_bubble(bubbles, i, viewport_w, px, ru) {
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
        let apex_clearance = 22.0 * px;
        let peak_y = self.y.min(target.top) - apex_clearance;
        let up_dist = (self.y - peak_y).max(12.0 * px);
        let vy0 = -(2.0 * gravity * up_dist).sqrt();
        let t_up = -vy0 / gravity;
        let down_dist = (target.top - peak_y).max(8.0 * px);
        let t_down = (2.0 * down_dist / gravity).sqrt();
        let flight_t = (t_up + t_down).max(0.18);

        self.vx = (target_x - self.x) / flight_t;
        self.vy = vy0;
        self.facing_left = self.vx < 0.0;
        self.grounded = false;
        self.anchored_to_bubble = false;
        self.standing_bubble_id = 0;
        self.fall_distance = 0.0;
        self.parachute_timer = 0.0;
        self.use_umbrella = (self.next_rand_u32() & 1) == 1;
        self.state = PetAnimationState::Jump;
        self.anim_index = 0;
        self.anim_timer = 0.0;
        self.sleep_idle_timer = 0.0;
        true
    }

    fn choose_next_action(&mut self, bubbles: &[PlatformBubble], vw: f32, top_y: f32, floor_y: f32, px: f32, gravity: f32) {
        let on_real_bubble = self.anchored_to_bubble;
        let roll = self.next_rand_u32() % 100;
        if on_real_bubble && roll < 24 {
            // Magnifying glass inspect: stands on bubble top and scans message text!
            self.state = PetAnimationState::Inspect;
            self.state_timer = 3.2 + self.rand_f32() * 1.8;
            self.inspect_phase = 0.0;
            self.inspect_excl_emitted = false;
            self.vx = 0.0;
            self.sleep_idle_timer = 0.0;
        } else if on_real_bubble && roll < 38 {
            // Glasses + Page reading mode
            self.state = PetAnimationState::Read;
            self.state_timer = 3.4 + self.rand_f32() * 1.6;
            self.vx = 0.0;
            self.sleep_idle_timer = 0.0;
        } else if roll < 52 {
            // Warm steaming pixel coffee break
            self.state = PetAnimationState::Coffee;
            self.state_timer = 3.6 + self.rand_f32() * 1.8;
            self.particle_timer = 0.1;
            self.vx = 0.0;
            self.sleep_idle_timer = 0.0;
        } else if roll < 66 {
            // Laptop typing animation from clawd.json
            self.state = PetAnimationState::Laptop;
            self.state_timer = 3.2 + self.rand_f32() * 1.6;
            self.anim_index = 0;
            self.anim_timer = 0.0;
            self.vx = 0.0;
            self.sleep_idle_timer = 0.0;
        } else if roll < 82 {
            // Calm stroll across bubble top
            self.state = PetAnimationState::Walk;
            self.facing_left = (self.next_rand_u32() & 1) == 1;
            self.patrol_timer = 1.6 + self.rand_f32() * 1.8;
            self.anim_index = 0;
            self.anim_timer = 0.0;
            self.sleep_idle_timer = 0.0;
        } else if self.try_jump_to_bubble(bubbles, vw, top_y, floor_y, px, gravity) {
            // Graceful leap to another open-headroom bubble
        } else {
            self.state = PetAnimationState::Walk;
            self.facing_left = (self.next_rand_u32() & 1) == 1;
            self.patrol_timer = 1.5 + self.rand_f32() * 1.5;
        }
    }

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
        self.last_px = px;
        let vw = viewport_w.max(64.0);
        let vh = viewport_h.max(64.0);
        let top_y = top_inset.max(0.0);
        let floor_y = Self::floor_y(vh, bottom_inset, top_y);
        let dt = dt_sec.clamp(0.0, 0.05);
        let gravity = 460.0 * px;

        if !self.initialized {
            self.pick_spawn(bubbles, vw, top_y, floor_y, px);
        } else if self.state != PetAnimationState::Carried && !self.anchored_to_bubble && self.grounded && !bubbles.is_empty() {
            // Chat messages finished laying out after opening -> immediately perch onto a real bubble!
            self.pick_spawn(bubbles, vw, top_y, floor_y, px);
        }

        if self.pending_chat_event != 0 && self.state != PetAnimationState::Carried {
            let ev = self.pending_chat_event;
            self.pending_chat_event = 0;
            self.sleep_idle_timer = 0.0;
            if ev == 1 {
                // Message sent: happy wave + gold sparkles
                self.state = PetAnimationState::Wave;
                self.state_timer = 1.5;
                self.anim_index = 0;
                self.anim_timer = 0.0;
                self.spawn_particle(5, self.x - 6.0 * px, self.y - 22.0 * px);
                self.spawn_particle(5, self.x + 6.0 * px, self.y - 24.0 * px);
            } else if ev == 2 {
                // Incoming message: pop "!" and hop to inspect newest visible bubble
                self.spawn_particle(3, self.x + 2.0 * px, self.y - 24.0 * px);
                if !self.try_jump_to_bubble(bubbles, vw, top_y, floor_y, px, gravity) {
                    self.state = PetAnimationState::Inspect;
                    self.state_timer = 3.0;
                    self.inspect_phase = 0.0;
                    self.inspect_excl_emitted = true;
                }
            }
        }

        // Scroll delta wakes sleeping pet cleanly
        if scroll_dy.abs() > 0.01 {
            if self.state == PetAnimationState::Sleep {
                self.state = PetAnimationState::Idle;
                self.sleep_idle_timer = 0.0;
                self.patrol_timer = 1.1;
            }
            if !self.grounded {
                self.y = safe_clamp(self.y + scroll_dy * 0.35, top_y + 18.0 * px, floor_y);
            }
        }

        // Strict per-frame platform sync by stable message bubble ID (keeps feet glued on TOP edge even without scroll_dy!)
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
                if self.y < top_y + 20.0 * px || self.y > floor_y {
                    if !self.try_jump_to_bubble(bubbles, vw, top_y, floor_y, px, gravity) {
                        self.grounded = false;
                        self.anchored_to_bubble = false;
                        self.y = safe_clamp(self.y, top_y + 20.0 * px, floor_y);
                        self.vy = -50.0 * px;
                        self.vx = if self.x < vw * 0.5 { 40.0 * px } else { -40.0 * px };
                        self.facing_left = self.vx < 0.0;
                    }
                }
            } else {
                // Standing bubble scrolled out or vanished
                self.grounded = false;
                self.anchored_to_bubble = false;
                self.standing_bubble_id = 0;
                if self.y < top_y + 22.0 * px {
                    self.y = top_y + 22.0 * px;
                    self.vy = 20.0 * px;
                } else {
                    self.vy = 10.0 * px;
                }
            }
        }

        self.update_particles(dt);

        if self.state == PetAnimationState::Carried {
            self.advance_sequence(dt, &DANCE_SEQUENCE);
        } else if self.grounded {
            match self.state {
                PetAnimationState::Dance => {
                    self.state_timer -= dt;
                    self.particle_timer += dt;
                    if self.particle_timer >= 0.28 {
                        self.particle_timer = 0.0;
                        let p_kind = if (self.next_rand_u32() & 1) == 0 { 0 } else { 4 };
                        self.spawn_particle(p_kind, self.x, self.y - 20.0 * px);
                    }
                    self.advance_sequence(dt, &DANCE_SEQUENCE);
                    if self.state_timer <= 0.0 {
                        self.state = PetAnimationState::Idle;
                        self.patrol_timer = 1.6;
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
                    if self.state_timer <= 0.0 {
                        self.is_blinking = false;
                        self.state = PetAnimationState::Idle;
                        self.patrol_timer = 1.6 + self.rand_f32() * 1.4;
                    }
                }
                PetAnimationState::Wave => {
                    self.state_timer -= dt;
                    self.advance_sequence(dt, &WAVE_SEQUENCE);
                    if self.state_timer <= 0.0 {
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
                        self.patrol_timer = 1.6 + self.rand_f32() * 1.6;
                    }
                }
                PetAnimationState::Read => {
                    self.state_timer -= dt;
                    self.blink_timer -= dt;
                    if self.blink_timer <= 0.0 {
                        self.is_blinking = !self.is_blinking;
                        self.blink_timer = if self.is_blinking { 0.14 } else { 1.8 };
                    }
                    if self.state_timer <= 0.0 {
                        self.is_blinking = false;
                        self.state = PetAnimationState::Idle;
                        self.patrol_timer = 1.5 + self.rand_f32() * 1.5;
                    }
                }
                PetAnimationState::Laptop => {
                    self.state_timer -= dt;
                    self.advance_sequence(dt, &LAPTOP_SEQUENCE);
                    if self.state_timer <= 0.0 {
                        self.state = PetAnimationState::Idle;
                        self.patrol_timer = 1.5 + self.rand_f32() * 1.5;
                    }
                }
                PetAnimationState::Sleep => {
                    self.particle_timer += dt;
                    if self.particle_timer >= 0.85 {
                        self.particle_timer = 0.0;
                        let z_kind = if (self.next_rand_u32() & 1) == 0 { 1 } else { 2 };
                        self.spawn_particle(z_kind, self.x + 8.0 * px, self.y - 18.0 * px);
                    }
                    self.advance_sequence(dt, &NIGHTCAP_SEQUENCE);
                }
                PetAnimationState::Walk => {
                    self.patrol_timer -= dt;
                    let walk_speed = 24.0 * px;
                    let sign = if self.facing_left { -1.0 } else { 1.0 };
                    self.x += sign * walk_speed * dt;
                    self.advance_sequence(dt, &WALK_SEQUENCE);

                    let left_limit = self.standing_left.max(10.0 * px) + 10.0 * px;
                    let right_limit = self.standing_right.min(vw - 10.0 * px) - 10.0 * px;
                    if left_limit < right_limit {
                        if self.x <= left_limit {
                            self.x = left_limit;
                            self.facing_left = false;
                            if (self.next_rand_u32() % 10) < 3 {
                                let _ = self.try_jump_to_bubble(bubbles, vw, top_y, floor_y, px, gravity);
                            }
                        } else if self.x >= right_limit {
                            self.x = right_limit;
                            self.facing_left = true;
                            if (self.next_rand_u32() % 10) < 3 {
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
        } else {
            // Airborne physics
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
                self.advance_sequence(dt, &DANCE_SEQUENCE);
            } else if self.vy < 0.0 {
                self.state = PetAnimationState::Jump;
                self.advance_sequence(dt, &JUMP_SEQUENCE);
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
                    // Frequently inspect the message he just landed on!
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
                    self.state = PetAnimationState::Idle;
                    self.patrol_timer = 1.5 + self.rand_f32() * 1.4;
                }
            }
        }

        // Dynamic palette application
        let mut palette = BASE_PALETTE;
        match palette_mode {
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
            PetPaletteMode::Classic => {}
        }

        let body_idx = match self.state {
            PetAnimationState::Walk => WALK_SEQUENCE[self.anim_index % WALK_SEQUENCE.len()],
            PetAnimationState::Jump | PetAnimationState::Fall | PetAnimationState::Parachute => {
                if self.vy < -20.0 * px {
                    JUMP_SEQUENCE[(self.anim_index % 4) + 3]
                } else {
                    JUMP_SEQUENCE[5]
                }
            }
            PetAnimationState::Dance | PetAnimationState::Carried | PetAnimationState::Spin => {
                DANCE_SEQUENCE[self.anim_index % DANCE_SEQUENCE.len()]
            }
            PetAnimationState::Wave => WAVE_SEQUENCE[self.anim_index % WAVE_SEQUENCE.len()],
            PetAnimationState::Laptop => LAPTOP_SEQUENCE[self.anim_index % LAPTOP_SEQUENCE.len()],
            PetAnimationState::Inspect | PetAnimationState::Read => {
                if self.is_blinking {
                    FRAME_BLINK
                } else {
                    FRAME_LOOK_DOWN
                }
            }
            PetAnimationState::Coffee | PetAnimationState::Idle => {
                if self.is_blinking {
                    FRAME_BLINK
                } else {
                    FRAME_IDLE
                }
            }
            PetAnimationState::Sleep => FRAME_SLEEP,
        };

        let body_frame = FRAMES[body_idx];
        let body_w_px = body_frame.width as f32 * px;
        let origin_x = (self.x - body_w_px * 0.5).round();
        let origin_y = (self.y - body_frame.feet_y as f32 * px).round();

        let mut written = 0usize;
        let cap = (out_rects.len() / 4).min(out_colors.len());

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
            emit_frame(gear, gx, gy, px, false, &palette, out_rects, out_colors, &mut written, cap);
        }

        // Main Clawd body
        emit_frame(body_frame, origin_x, origin_y, px, self.facing_left, &palette, out_rects, out_colors, &mut written, cap);

        // Props layered cleanly in front of Clawd
        match self.state {
            PetAnimationState::Sleep => {
                let cap_idx = NIGHTCAP_SEQUENCE[(self.anim_index / 2) % NIGHTCAP_SEQUENCE.len()];
                let cap_frame = FRAMES[cap_idx];
                let cx = if self.facing_left {
                    origin_x + (body_frame.width as f32 * 0.5 - cap_frame.width as f32 * 0.42) * px
                } else {
                    origin_x + (body_frame.width as f32 * 0.5 - cap_frame.width as f32 * 0.58) * px
                };
                let cy = origin_y - (cap_frame.height as f32 - 4.0) * px;
                emit_frame(cap_frame, cx.round(), cy.round(), px, self.facing_left, &palette, out_rects, out_colors, &mut written, cap);
            }
            PetAnimationState::Inspect => {
                // Sweep magnifying glass smoothly left-right across the message top right below Clawd
                let mag = FRAMES[FRAME_PROP_MAGNIFIER];
                let sweep = self.inspect_phase.sin() * 8.0 * px;
                let mx = (self.x - 4.0 * px + sweep).round();
                let my = (origin_y + 8.5 * px).round();
                emit_frame(mag, mx, my, px, false, &palette, out_rects, out_colors, &mut written, cap);
            }
            PetAnimationState::Read => {
                let glasses = FRAMES[FRAME_PROP_GLASSES];
                let gx = (origin_x + 3.0 * px).round();
                let gy = (origin_y + 1.0 * px).round();
                emit_frame(glasses, gx, gy, px, false, &palette, out_rects, out_colors, &mut written, cap);

                let page = FRAMES[FRAME_PROP_PAGE];
                let pgx = (origin_x + 8.0 * px).round();
                let pgy = (origin_y + 6.5 * px).round();
                emit_frame(page, pgx, pgy, px, false, &palette, out_rects, out_colors, &mut written, cap);
            }
            PetAnimationState::Coffee => {
                let cup = FRAMES[FRAME_PROP_COFFEE];
                let cx = if self.facing_left {
                    (origin_x - 3.0 * px).round()
                } else {
                    (origin_x + (body_frame.width as f32 - 5.0) * px).round()
                };
                let cy = (origin_y + 8.0 * px).round();
                emit_frame(cup, cx, cy, px, self.facing_left, &palette, out_rects, out_colors, &mut written, cap);
            }
            _ => {}
        }

        // Particles (hearts, Zzz, !, notes, sparkles, steam)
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
            emit_frame_with_alpha(pf, px_x, px_y, p_scale, false, a_byte, &palette, out_rects, out_colors, &mut written, cap);
        }

        // Ground shadow projection on nearest surface below Clawd (flush with bubble roof!)
        let mut shadow_y = floor_y;
        for &b in bubbles {
            if self.x >= b.left && self.x <= b.right && b.top >= self.y - 2.0 * px && b.top < shadow_y {
                shadow_y = b.top;
            }
        }
        let dist_to_ground = (shadow_y - self.y).max(0.0);
        let shadow_fade = (1.0 - dist_to_ground / (90.0 * px)).clamp(0.18, 1.0);
        let shadow = PetShadow {
            cx: self.x,
            cy: shadow_y,
            rx: 9.0 * px * (0.65 + 0.35 * shadow_fade),
            ry: 1.8 * px * (0.65 + 0.35 * shadow_fade),
            alpha: (72.0 * shadow_fade) as i32,
        };

        let is_settled = self.grounded
            && !any_particles
            && scroll_dy.abs() < 0.01
            && matches!(self.state, PetAnimationState::Idle | PetAnimationState::Sleep | PetAnimationState::Read);

        PetStepOutput {
            rect_count: written,
            hit_left: origin_x,
            hit_top: origin_y,
            hit_right: origin_x + body_w_px,
            hit_bottom: self.y,
            state: self.state as i32,
            is_settled,
            shadow,
        }
    }

    fn advance_sequence(&mut self, dt: f32, seq: &[usize]) {
        if seq.is_empty() {
            return;
        }
        let cur_idx = self.anim_index % seq.len();
        let dur = (FRAMES[seq[cur_idx]].duration_ms as f32 / 1000.0).max(0.04);
        self.anim_timer += dt;
        while self.anim_timer >= dur {
            self.anim_timer -= dur;
            self.anim_index = (self.anim_index + 1) % seq.len();
        }
    }
}

fn emit_frame(
    frame: SpriteFrame,
    origin_x: f32,
    origin_y: f32,
    px: f32,
    flip_x: bool,
    palette: &[u32],
    out_rects: &mut [f32],
    out_colors: &mut [i32],
    written: &mut usize,
    cap: usize,
) {
    emit_frame_with_alpha(frame, origin_x, origin_y, px, flip_x, 255, palette, out_rects, out_colors, written, cap);
}

fn emit_frame_with_alpha(
    frame: SpriteFrame,
    origin_x: f32,
    origin_y: f32,
    px: f32,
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
        let top = origin_y + sy * px;
        let right = left + sw * px;
        let bottom = top + px;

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
        let mut rects = [0.0f32; 640 * 4];
        let mut colors = [0i32; 640];
        let out = world.step(0.016, 0.0, &[], 360.0, 640.0, 48.0, 64.0, 2.0, &mut rects, &mut colors, PetPaletteMode::Classic, 0);
        assert!(out.rect_count > 10);
        assert!(out.hit_right > out.hit_left);
        assert!(out.hit_bottom > out.hit_top);
    }

    #[test]
    fn bubble_landing_delayed_spawn_and_id_tracking_work() {
        let mut world = PetWorldState::new(7);
        let mut rects = [0.0f32; 640 * 4];
        let mut colors = [0i32; 640];
        // Frame 1 before chat bubbles lay out -> falls back temporarily to floor
        world.step(0.016, 0.0, &[], 360.0, 640.0, 48.0, 64.0, 2.0, &mut rects, &mut colors, PetPaletteMode::RustOrange, 0);
        assert!(!world.anchored_to_bubble);

        // Frame 2 once bubbles render -> immediately anchors onto bubble top + enters Inspect (magnifier)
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

        // Even with scroll_dy == 0 (layout resize), Clawd stays glued cleanly to bubble 101's top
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
        let mut rects = [0.0f32; 640 * 4];
        let mut colors = [0i32; 640];
        let upper_right = PlatformBubble { id: 1, left: 160.0, top: 200.0, right: 330.0, bottom: 298.0 };
        let lower_wide = PlatformBubble { id: 2, left: 20.0, top: 300.0, right: 320.0, bottom: 380.0 };
        // lower_wide's right side [160..320] is covered directly above by upper_right, left side [20..150] has open headroom!
        assert!(PetWorldState::spot_has_clear_headroom(&[upper_right, lower_wide], 1, 70.0, 2.0));
        assert!(!PetWorldState::spot_has_clear_headroom(&[upper_right, lower_wide], 1, 240.0, 2.0));
        let spot = PetWorldState::find_clear_spot_on_bubble(&[upper_right, lower_wide], 1, 360.0, 2.0, 0.8);
        assert!(spot.is_some());
        assert!(spot.unwrap() < 150.0);
        let _ = world.step(0.016, 0.0, &[upper_right, lower_wide], 360.0, 640.0, 48.0, 64.0, 2.0, &mut rects, &mut colors, PetPaletteMode::Classic, 0);
        assert!(world.anchored_to_bubble);
    }

    #[test]
    fn long_fall_deploys_parachute_and_lands() {
        let mut world = PetWorldState::new(99);
        let mut rects = [0.0f32; 640 * 4];
        let mut colors = [0i32; 640];
        world.initialized = true;
        world.grounded = false;
        world.x = 180.0;
        world.y = 80.0;
        world.vy = 20.0;

        let mut saw_parachute = false;
        for _ in 0..220 {
            let out = world.step(0.03, 0.0, &[], 360.0, 640.0, 40.0, 40.0, 2.0, &mut rects, &mut colors, PetPaletteMode::ThemeAccent, 0xFF33AAFF);
            if out.state == PetAnimationState::Parachute as i32 {
                saw_parachute = true;
            }
            if world.grounded {
                break;
            }
        }
        assert!(saw_parachute);
        assert!(world.grounded);
        assert!((world.y - 600.0).abs() < 0.5);
    }

    #[test]
    fn idle_transitions_to_sleep_and_tap_wakes_with_dance() {
        let mut world = PetWorldState::new(11);
        let mut rects = [0.0f32; 640 * 4];
        let mut colors = [0i32; 640];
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
        let mut rects = [0.0f32; 640 * 4];
        let mut colors = [0i32; 640];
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
        let mut rects = [0.0f32; 640 * 4];
        let mut colors = [0i32; 640];
        let tiny_bubble = [PlatformBubble {
            id: 99,
            left: 100.0,
            top: 300.0,
            right: 112.0,
            bottom: 340.0,
        }];
        // Small viewport where top_y + 18*px > floor_y must never panic in safe_clamp
        let out = world.step(0.016, 120.0, &tiny_bubble, 200.0, 320.0, 220.0, 120.0, 2.5, &mut rects, &mut colors, PetPaletteMode::RustOrange, 0);
        assert!(out.rect_count > 0);
    }
}
