use crate::pet_sprites::{
    SpriteFrame, BASE_PALETTE, DANCE_SEQUENCE, FRAMES, FRAME_BLINK, FRAME_IDLE,
    FRAME_PARACHUTE_OPEN, FRAME_PARACHUTE_UNFURL, FRAME_PARTICLE_HEART, FRAME_PARTICLE_Z_BIG,
    FRAME_PARTICLE_Z_SMALL, FRAME_SLEEP, FRAME_UMBRELLA, IDX_HIGHLIGHT, IDX_PRIMARY, IDX_SHADE,
    JUMP_SEQUENCE, NIGHTCAP_SEQUENCE, SPANS, WALK_SEQUENCE, WAVE_SEQUENCE,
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
    pub left: f32,
    pub top: f32,
    pub right: f32,
    pub bottom: f32,
}

#[derive(Clone, Copy, Debug, Default)]
struct FloatingParticle {
    active: bool,
    kind: u8, // 0=heart, 1=z_big, 2=z_small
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
    pub shadow: PetShadow,
}

pub struct PetWorldState {
    initialized: bool,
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
    idle_since_interaction: f32,
    patrol_timer: f32,
    standing_left: f32,
    standing_right: f32,
    standing_y: f32,
    particle_timer: f32,
    parachute_timer: f32,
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
            idle_since_interaction: 0.0,
            patrol_timer: 1.4,
            standing_left: 0.0,
            standing_right: 0.0,
            standing_y: 0.0,
            particle_timer: 0.0,
            parachute_timer: 0.0,
            particles: [FloatingParticle::default(); 12],
            rng: if seed == 0 { 0x6D2B_79F5 } else { seed },
        }
    }

    pub fn reset(&mut self) {
        let seed = self.rng;
        *self = Self::new(seed);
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
        self.idle_since_interaction = 0.0;
        self.is_blinking = false;
        self.state = PetAnimationState::Dance;
        self.state_timer = 2.6;
        self.anim_index = 0;
        self.anim_timer = 0.0;
        self.particle_timer = 0.0;
        self.vx = 0.0;
        // Spawn an immediate burst of pixel hearts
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
        let jitter = (self.rand_f32() - 0.5) * 18.0;
        let vx = (self.rand_f32() - 0.5) * 26.0;
        let vy = if kind == 0 {
            -52.0 - self.rand_f32() * 24.0
        } else {
            -28.0 - self.rand_f32() * 14.0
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
        slot.lifetime = if kind == 0 { 1.15 } else { 1.65 };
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
            slot.x += (slot.vx + slot.phase.sin() * 10.0) * dt;
            slot.y += slot.vy * dt;
        }
    }

    fn floor_y(viewport_h: f32, bottom_inset: f32, top_inset: f32) -> f32 {
        (viewport_h - bottom_inset).max(top_inset + 48.0)
    }

    fn pick_spawn(&mut self, bubbles: &[PlatformBubble], viewport_w: f32, top_y: f32, floor_y: f32, px: f32) {
        let min_w = 22.0 * px;
        let mut best_idx: Option<usize> = None;
        let target_y = top_y + (floor_y - top_y) * 0.45;
        let mut best_dist = f32::MAX;
        for (i, b) in bubbles.iter().enumerate() {
            if (b.right - b.left) >= min_w && b.top >= top_y + 18.0 * px && b.top <= floor_y - 4.0 {
                let d = (b.top - target_y).abs();
                if d < best_dist {
                    best_dist = d;
                    best_idx = Some(i);
                }
            }
        }
        if let Some(idx) = best_idx {
            let b = bubbles[idx];
            self.x = ((b.left + b.right) * 0.5).clamp(16.0 * px, (viewport_w - 16.0 * px).max(16.0 * px));
            self.y = b.top;
            self.standing_left = b.left;
            self.standing_right = b.right;
            self.standing_y = b.top;
        } else {
            self.x = (viewport_w * 0.5).max(16.0 * px);
            self.y = floor_y;
            self.standing_left = 10.0 * px;
            self.standing_right = (viewport_w - 10.0 * px).max(20.0 * px);
            self.standing_y = floor_y;
        }
        self.vx = 0.0;
        self.vy = 0.0;
        self.grounded = true;
        self.state = PetAnimationState::Wave;
        self.state_timer = 1.05;
        self.anim_index = 0;
        self.anim_timer = 0.0;
        self.patrol_timer = 1.1;
        self.initialized = true;
    }

    fn find_landing_bubble(&self, bubbles: &[PlatformBubble], x: f32, prev_y: f32, next_y: f32, top_y: f32, floor_y: f32, px: f32) -> Option<PlatformBubble> {
        let pad = 4.0 * px;
        let tol = 10.0 * px;
        let mut hit: Option<PlatformBubble> = None;
        for &b in bubbles {
            if (b.right - b.left) < 18.0 * px || (b.bottom - b.top) < 6.0 * px {
                continue;
            }
            if b.top < top_y + 18.0 * px || b.top > floor_y {
                continue;
            }
            if x >= b.left + pad && x <= b.right - pad && prev_y <= b.top + tol && next_y >= b.top {
                if hit.map_or(true, |cur| b.top < cur.top) {
                    hit = Some(b);
                }
            }
        }
        hit
    }

    fn try_jump_to_bubble(&mut self, bubbles: &[PlatformBubble], top_y: f32, floor_y: f32, px: f32, gravity: f32) -> bool {
        let mut candidates = [0usize; 16];
        let mut count = 0usize;
        let max_jump_dy = (floor_y - top_y).min(240.0 * (px / 2.5).max(1.0));
        for (i, b) in bubbles.iter().enumerate() {
            if (b.right - b.left) < 22.0 * px {
                continue;
            }
            if b.top < top_y + 20.0 * px || b.top > floor_y - 4.0 {
                continue;
            }
            // Skip virtually same platform
            if (b.top - self.y).abs() < 12.0 * px && self.x >= b.left && self.x <= b.right {
                continue;
            }
            if (b.top - self.y).abs() <= max_jump_dy {
                candidates[count] = i;
                count += 1;
                if count == candidates.len() {
                    break;
                }
            }
        }
        if count == 0 {
            return false;
        }
        let chosen_idx = candidates[(self.next_rand_u32() as usize) % count];
        let target = bubbles[chosen_idx];
        let margin = 10.0 * px;
        let lo = (target.left + margin).min((target.left + target.right) * 0.5);
        let hi = (target.right - margin).max((target.left + target.right) * 0.5);
        let target_x = lo + (hi - lo) * self.rand_f32();

        // Compute parabolic arc from (self.x, self.y) to (target_x, target.top)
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
        self.fall_distance = 0.0;
        self.parachute_timer = 0.0;
        self.use_umbrella = (self.next_rand_u32() & 1) == 1;
        self.state = PetAnimationState::Jump;
        self.anim_index = 0;
        self.anim_timer = 0.0;
        true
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
        let vw = viewport_w.max(64.0);
        let vh = viewport_h.max(64.0);
        let top_y = top_inset.max(0.0);
        let floor_y = Self::floor_y(vh, bottom_inset, top_y);
        let dt = dt_sec.clamp(0.0, 0.05);
        let gravity = 460.0 * px;

        if !self.initialized {
            self.pick_spawn(bubbles, vw, top_y, floor_y, px);
        }

        // Scroll anchor tracking
        if scroll_dy.abs() > 0.01 {
            if self.state == PetAnimationState::Sleep {
                self.state = PetAnimationState::Idle;
                self.idle_since_interaction = 0.0;
                self.patrol_timer = 1.0;
            }
            if self.grounded {
                self.y += scroll_dy;
                self.standing_y += scroll_dy;
                // Keep platform tracking crisp if standing on a bubble
                let mut reattached = false;
                let max_snap = 16.0 * px + scroll_dy.abs();
                for &b in bubbles {
                    if (b.right - b.left) >= 18.0 * px
                        && self.x >= b.left + 2.0 * px
                        && self.x <= b.right - 2.0 * px
                        && (b.top - self.y).abs() <= max_snap
                    {
                        self.y = b.top;
                        self.standing_left = b.left;
                        self.standing_right = b.right;
                        self.standing_y = b.top;
                        reattached = true;
                        break;
                    }
                }
                if !reattached && (self.standing_y - floor_y).abs() > 8.0 * px {
                    // Standing bubble disappeared or clipped -> hop down/into view
                    self.grounded = false;
                    self.vy = 20.0 * px;
                }
                if self.y < top_y + 18.0 * px || self.y > floor_y + 4.0 * px {
                    self.grounded = false;
                    self.y = self.y.clamp(top_y + 18.0 * px, floor_y);
                    self.vy = -65.0 * px;
                    self.vx = if self.x < vw * 0.5 { 45.0 * px } else { -45.0 * px };
                    self.facing_left = self.vx < 0.0;
                    self.state = PetAnimationState::Jump;
                }
            } else {
                self.y = (self.y + scroll_dy * 0.35).clamp(top_y + 16.0 * px, floor_y);
            }
        }

        self.update_particles(dt);

        if self.grounded {
            self.idle_since_interaction += dt;
            if (self.y - floor_y).abs() > 2.0 * px && bubbles.is_empty() {
                // Standing bubble gone when bubbles list emptied
                self.grounded = false;
                self.fall_distance = 0.0;
            }
        }

        if self.grounded {
            match self.state {
                PetAnimationState::Dance => {
                    self.state_timer -= dt;
                    self.particle_timer += dt;
                    if self.particle_timer >= 0.28 {
                        self.particle_timer = 0.0;
                        self.spawn_particle(0, self.x, self.y - 20.0 * px);
                    }
                    self.advance_sequence(dt, &DANCE_SEQUENCE);
                    if self.state_timer <= 0.0 {
                        self.state = PetAnimationState::Idle;
                        self.patrol_timer = 1.4;
                    }
                }
                PetAnimationState::Wave => {
                    self.state_timer -= dt;
                    self.advance_sequence(dt, &WAVE_SEQUENCE);
                    if self.state_timer <= 0.0 {
                        self.state = PetAnimationState::Idle;
                        self.patrol_timer = 0.9;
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
                    let walk_speed = 26.0 * px;
                    let sign = if self.facing_left { -1.0 } else { 1.0 };
                    self.x += sign * walk_speed * dt;
                    self.advance_sequence(dt, &WALK_SEQUENCE);

                    let left_limit = self.standing_left.max(10.0 * px) + 10.0 * px;
                    let right_limit = self.standing_right.min(vw - 10.0 * px) - 10.0 * px;
                    if left_limit < right_limit {
                        if self.x <= left_limit {
                            self.x = left_limit;
                            self.facing_left = false;
                            if (self.next_rand_u32() % 10) < 4 && self.try_jump_to_bubble(bubbles, top_y, floor_y, px, gravity) {
                                // launched jump cleanly
                            }
                        } else if self.x >= right_limit {
                            self.x = right_limit;
                            self.facing_left = true;
                            if (self.next_rand_u32() % 10) < 4 && self.try_jump_to_bubble(bubbles, top_y, floor_y, px, gravity) {
                                // launched jump cleanly
                            }
                        }
                    } else {
                        self.x = self.x.clamp(12.0 * px, (vw - 12.0 * px).max(12.0 * px));
                    }

                    if self.grounded && self.patrol_timer <= 0.0 {
                        self.state = PetAnimationState::Idle;
                        self.vx = 0.0;
                        self.patrol_timer = 1.2 + self.rand_f32() * 1.8;
                    }
                }
                _ => {
                    self.state = PetAnimationState::Idle;
                    self.blink_timer -= dt;
                    if self.blink_timer <= 0.0 {
                        self.is_blinking = !self.is_blinking;
                        self.blink_timer = if self.is_blinking { 0.14 } else { 2.2 + self.rand_f32() * 2.4 };
                    }
                    if self.idle_since_interaction >= 10.0 {
                        self.state = PetAnimationState::Sleep;
                        self.is_blinking = false;
                        self.particle_timer = 0.5;
                        self.anim_index = 0;
                        self.anim_timer = 0.0;
                    } else {
                        self.patrol_timer -= dt;
                        if self.patrol_timer <= 0.0 {
                            let roll = self.next_rand_u32() % 10;
                            if roll < 5 && self.try_jump_to_bubble(bubbles, top_y, floor_y, px, gravity) {
                                // Jumped!
                            } else {
                                self.state = PetAnimationState::Walk;
                                self.facing_left = (self.next_rand_u32() & 1) == 1;
                                self.patrol_timer = 1.4 + self.rand_f32() * 2.0;
                                self.anim_index = 0;
                                self.anim_timer = 0.0;
                            }
                        }
                    }
                }
            }
        } else {
            // Airborne physics
            let prev_y = self.y;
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
                let max_glide_vy = 46.0 * px;
                if self.vy > max_glide_vy {
                    self.vy = max_glide_vy;
                }
                self.x += (self.parachute_timer * 4.5).sin() * 18.0 * px * dt;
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

            if self.vy >= 0.0 {
                if let Some(landed) = self.find_landing_bubble(bubbles, self.x, prev_y, self.y, top_y, floor_y, px) {
                    self.y = landed.top;
                    self.standing_left = landed.left;
                    self.standing_right = landed.right;
                    self.standing_y = landed.top;
                    self.grounded = true;
                    self.vx = 0.0;
                    self.vy = 0.0;
                    self.fall_distance = 0.0;
                    self.state = if self.state_timer > 0.0 && self.state == PetAnimationState::Dance {
                        PetAnimationState::Dance
                    } else {
                        PetAnimationState::Idle
                    };
                    self.patrol_timer = 1.0 + self.rand_f32() * 1.4;
                } else if self.y >= floor_y {
                    self.y = floor_y;
                    self.standing_left = 10.0 * px;
                    self.standing_right = (vw - 10.0 * px).max(20.0 * px);
                    self.standing_y = floor_y;
                    self.grounded = true;
                    self.vx = 0.0;
                    self.vy = 0.0;
                    self.fall_distance = 0.0;
                    self.state = PetAnimationState::Idle;
                    self.patrol_timer = 1.2 + self.rand_f32() * 1.4;
                }
            }
        }

        // Compute dynamic palette (applying Rust Orange or Theme Accent cleanly)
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

        // Choose main body frame
        let body_idx = match self.state {
            PetAnimationState::Walk => WALK_SEQUENCE[self.anim_index % WALK_SEQUENCE.len()],
            PetAnimationState::Jump | PetAnimationState::Fall | PetAnimationState::Parachute => {
                if self.vy < -20.0 * px {
                    JUMP_SEQUENCE[(self.anim_index % 4) + 3]
                } else {
                    JUMP_SEQUENCE[5]
                }
            }
            PetAnimationState::Dance => DANCE_SEQUENCE[self.anim_index % DANCE_SEQUENCE.len()],
            PetAnimationState::Wave => WAVE_SEQUENCE[self.anim_index % WAVE_SEQUENCE.len()],
            PetAnimationState::Sleep => FRAME_SLEEP,
            PetAnimationState::Idle => {
                if self.is_blinking {
                    FRAME_BLINK
                } else {
                    FRAME_IDLE
                }
            }
        };

        let body_frame = FRAMES[body_idx];
        let body_w_px = body_frame.width as f32 * px;
        let origin_x = (self.x - body_w_px * 0.5).round();
        let origin_y = (self.y - body_frame.feet_y as f32 * px).round();

        let mut written = 0usize;
        let cap = (out_rects.len() / 4).min(out_colors.len());

        // Parachute / Umbrella drawn above Clawd during glide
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

        // Main Clawd sprite
        emit_frame(body_frame, origin_x, origin_y, px, self.facing_left, &palette, out_rects, out_colors, &mut written, cap);

        // Sleep Nightcap sits neatly atop Clawd's head
        if self.state == PetAnimationState::Sleep {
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

        // Particles (hearts & sleep Zzz)
        for p in &self.particles {
            if !p.active {
                continue;
            }
            let pf_idx = match p.kind {
                0 => FRAME_PARTICLE_HEART,
                1 => FRAME_PARTICLE_Z_BIG,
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

        // Ground shadow projection on nearest surface below Clawd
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
            cy: shadow_y + 1.0 * px,
            rx: 9.0 * px * (0.65 + 0.35 * shadow_fade),
            ry: 2.2 * px * (0.65 + 0.35 * shadow_fade),
            alpha: (72.0 * shadow_fade) as i32,
        };

        PetStepOutput {
            rect_count: written,
            hit_left: origin_x,
            hit_top: origin_y,
            hit_right: origin_x + body_w_px,
            hit_bottom: self.y,
            state: self.state as i32,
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
        let mut rects = [0.0f32; 512 * 4];
        let mut colors = [0i32; 512];
        let out = world.step(0.016, 0.0, &[], 360.0, 640.0, 48.0, 64.0, 2.0, &mut rects, &mut colors, PetPaletteMode::Classic, 0);
        assert!(out.rect_count > 10);
        assert!(out.hit_right > out.hit_left);
        assert!(out.hit_bottom > out.hit_top);
    }

    #[test]
    fn bubble_landing_and_scroll_tracking_work() {
        let mut world = PetWorldState::new(7);
        let mut rects = [0.0f32; 512 * 4];
        let mut colors = [0i32; 512];
        let bubbles = [PlatformBubble {
            left: 40.0,
            top: 300.0,
            right: 260.0,
            bottom: 380.0,
        }];
        world.step(0.016, 0.0, &bubbles, 360.0, 640.0, 48.0, 64.0, 2.0, &mut rects, &mut colors, PetPaletteMode::RustOrange, 0);
        assert!(world.grounded);
        assert!((world.y - 300.0).abs() < 0.01);

        // Scroll chat down by 20px -> bubble top shifts to 320px
        let shifted = [PlatformBubble {
            left: 40.0,
            top: 320.0,
            right: 260.0,
            bottom: 400.0,
        }];
        world.step(0.016, 20.0, &shifted, 360.0, 640.0, 48.0, 64.0, 2.0, &mut rects, &mut colors, PetPaletteMode::RustOrange, 0);
        assert!((world.y - 320.0).abs() < 0.01);
    }

    #[test]
    fn long_fall_deploys_parachute_and_lands() {
        let mut world = PetWorldState::new(99);
        let mut rects = [0.0f32; 512 * 4];
        let mut colors = [0i32; 512];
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
        let mut rects = [0.0f32; 512 * 4];
        let mut colors = [0i32; 512];
        world.step(0.016, 0.0, &[], 360.0, 640.0, 40.0, 40.0, 2.0, &mut rects, &mut colors, PetPaletteMode::Classic, 0);
        // Advance > 10s without user interaction (forcing idle instead of patrol jumps for deterministic test)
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
}
