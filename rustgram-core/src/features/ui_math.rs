pub const PARTICLE_STRIDE: usize = 8;
pub const SPOILER_BUCKETS: usize = 3;

#[inline]
fn xorshift_next_f32(state: &mut u32) -> f32 {
    let mut x = *state;
    if x == 0 {
        x = 0x6D2B_79F5;
    }
    x ^= x << 13;
    x ^= x >> 17;
    x ^= x << 5;
    *state = x;
    ((x >> 8) as f32) * (1.0 / 16_777_216.0)
}

#[allow(clippy::too_many_arguments)]
pub fn step_spoiler_particles(
    particles: &mut [f32],
    active_count: &mut usize,
    max_particles: usize,
    rng_state: &mut u32,
    dt_ms: f32,
    spawn_rect: [f32; 4],
    inset_rect: [f32; 4],
    visible_rect: [f32; 4],
    bitmap_size: f32,
    half_stroke_widths: &[f32; SPOILER_BUCKETS],
    out_points: &mut [f32],
    out_counts: &mut [i32; SPOILER_BUCKETS],
    bucket_cap_floats: usize,
) -> usize {
    let max_slots = (particles.len() / PARTICLE_STRIDE).min(max_particles);
    if max_slots == 0 || bucket_cap_floats < 2 || out_points.len() < bucket_cap_floats * SPOILER_BUCKETS {
        *out_counts = [0, 0, 0];
        return 0;
    }

    let [spawn_left, spawn_top, spawn_w, spawn_h] = spawn_rect;
    let [inset_l, inset_t, inset_r, inset_b] = inset_rect;
    let [vis_l, vis_t, vis_r, vis_b] = visible_rect;
    let hdt_mul = dt_ms / 500.0;

    let mut count = (*active_count).min(max_slots);
    let mut i = 0usize;
    while i < count {
        let base = i * PARTICLE_STRIDE;
        let x = particles[base];
        let y = particles[base + 1];
        let vx = particles[base + 2];
        let vy = particles[base + 3];
        let vel = particles[base + 4];
        let life = particles[base + 5];
        let cur = (particles[base + 6] + dt_ms).min(life);
        particles[base + 6] = cur;

        let out_of_bounds = x < inset_l || x > inset_r || y < inset_t || y > inset_b;
        if cur >= life || out_of_bounds {
            count -= 1;
            if i != count {
                let last_base = count * PARTICLE_STRIDE;
                for k in 0..PARTICLE_STRIDE {
                    particles[base + k] = particles[last_base + k];
                }
            }
            continue;
        }

        let hdt = vel * hdt_mul;
        particles[base] = x + vx * hdt;
        particles[base + 1] = y + vy * hdt;
        i += 1;
    }

    while count < max_slots {
        let base = count * PARTICLE_STRIDE;
        let mut px = spawn_left + xorshift_next_f32(rng_state) * spawn_w;
        let mut py = spawn_top + xorshift_next_f32(rng_state) * spawn_h;
        let mut attempts = 0;
        while (px < inset_l || px > inset_r || py < inset_t || py > inset_b) && attempts < 3 {
            px = spawn_left + xorshift_next_f32(rng_state) * spawn_w;
            py = spawn_top + xorshift_next_f32(rng_state) * spawn_h;
            attempts += 1;
        }
        let rf = xorshift_next_f32(rng_state);
        let angle = rf * std::f32::consts::TAU - std::f32::consts::PI;
        let (sin_a, cos_a) = angle.sin_cos();
        let life = 1000.0 + xorshift_next_f32(rng_state) * 2000.0;
        let velocity = 4.0 + rf * 6.0;
        let alpha_idx = ((xorshift_next_f32(rng_state) * (SPOILER_BUCKETS as f32)) as usize).min(SPOILER_BUCKETS - 1);

        particles[base] = px;
        particles[base + 1] = py;
        particles[base + 2] = cos_a;
        particles[base + 3] = sin_a;
        particles[base + 4] = velocity;
        particles[base + 5] = life;
        particles[base + 6] = 0.0;
        particles[base + 7] = alpha_idx as f32;
        count += 1;
    }

    *active_count = count;
    *out_counts = [0, 0, 0];

    for idx in 0..count {
        let base = idx * PARTICLE_STRIDE;
        let x = particles[base];
        let y = particles[base + 1];
        if x < vis_l || x > vis_r || y < vis_t || y > vis_b {
            continue;
        }
        let bucket = (particles[base + 7] as usize).min(SPOILER_BUCKETS - 1);
        let b_off = bucket * bucket_cap_floats;
        let mut c = out_counts[bucket] as usize;
        if c + 1 >= bucket_cap_floats {
            continue;
        }
        out_points[b_off + c] = x;
        out_points[b_off + c + 1] = y;
        c += 2;

        if bitmap_size > 0.0 {
            let paint_w = half_stroke_widths[bucket];
            if x < paint_w && c + 1 < bucket_cap_floats {
                out_points[b_off + c] = x + bitmap_size;
                out_points[b_off + c + 1] = y;
                c += 2;
            }
            if x > bitmap_size - paint_w && c + 1 < bucket_cap_floats {
                out_points[b_off + c] = x - bitmap_size;
                out_points[b_off + c + 1] = y;
                c += 2;
            }
            if y < paint_w && c + 1 < bucket_cap_floats {
                out_points[b_off + c] = x;
                out_points[b_off + c + 1] = y + bitmap_size;
                c += 2;
            }
            if y > bitmap_size - paint_w && c + 1 < bucket_cap_floats {
                out_points[b_off + c] = x;
                out_points[b_off + c + 1] = y - bitmap_size;
                c += 2;
            }
        }
        out_counts[bucket] = c as i32;
    }

    count
}

#[inline]
pub fn solve_bubble_metrics(
    max_bubble_width: i32,
    content_width: i32,
    last_line_width: i32,
    time_width: i32,
    min_width: i32,
    h_pad: i32,
    single_line_allowed: bool,
    extra_line_height: i32,
) -> [i32; 3] {
    let inner_max = (max_bubble_width - h_pad).max(min_width.max(1));
    let safe_content = content_width.clamp(0, inner_max);
    let safe_last = last_line_width.clamp(0, inner_max);
    let needed_inline = safe_last.saturating_add(time_width);
    if single_line_allowed && needed_inline <= inner_max {
        let width = safe_content.max(needed_inline).saturating_add(h_pad).clamp(min_width, max_bubble_width.max(min_width));
        [width, 1, 0]
    } else {
        let width = safe_content.max(time_width).saturating_add(h_pad).clamp(min_width, max_bubble_width.max(min_width));
        [width, 0, extra_line_height.max(0)]
    }
}
