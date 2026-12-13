//! Batched, allocation-local layout and chart numeric kernels for stage 7.

use jni::objects::{JClass, JFloatArray, JIntArray, JLongArray};
use jni::sys::{jboolean, jfloat, jint, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

const FLEX: f32 = 1.22;
const AREA_RATIO_LIMIT: f32 = 1.5;
const AREA_LIMIT_WEIGHT: f32 = 8.0;
const AREA_WEIGHT: f32 = 0.3;
const UNKNOWN_WEIGHT: f32 = 0.3;
const ORDER_WEIGHT: f32 = 0.05;
const ASPECT_CHANGE_WEIGHT: f32 = 0.08;
const COMPACT_WEIGHT: f32 = 0.4;
const CROP_SQUARE_WEIGHT: f32 = 1.5;
const BLEND_STEPS: usize = 8;
const MAX_FULL_ENUMERATION: usize = 8;

#[derive(Clone, Debug)]
pub(crate) struct MosaicResult {
    pub aspect: f32,
    pub rects: Vec<f32>,
    pub order: Vec<i32>,
    pub columns: bool,
    pub counts: Vec<i32>,
    pub cost: f32,
}

#[derive(Clone, Debug)]
struct LayoutBest {
    result: MosaicResult,
}

fn clamp(value: f32, min: f32, max: f32) -> f32 {
    min.max(max.min(value))
}

fn stable_order(previous_rank: Option<&[i32]>, n: usize) -> Vec<usize> {
    let mut items: Vec<usize> = (0..n).collect();
    if let Some(ranks) = previous_rank {
        items.sort_by(|&a, &b| {
            let ra = if ranks[a] < 0 { i32::MAX } else { ranks[a] };
            let rb = if ranks[b] < 0 { i32::MAX } else { ranks[b] };
            ra.cmp(&rb).then_with(|| a.cmp(&b))
        });
    }
    items
}

// Java rounds the input expression to float before Math.log, then casts the double result.
fn java_log(value: f32) -> f32 {
    (value as f64).ln() as f32
}

fn log_aspect(aspect: f32) -> f32 {
    if aspect > 0.0 {
        java_log(aspect)
    } else {
        0.0
    }
}

fn candidate_orders(aspects: &[f32], stable: &[usize]) -> Vec<Vec<usize>> {
    let n = stable.len();
    if n <= 1 {
        return vec![stable.to_vec()];
    }
    let mut items = stable.to_vec();
    items.sort_by(|&a, &b| log_aspect(aspects[a]).total_cmp(&log_aspect(aspects[b])));
    let ascending = items;
    let descending: Vec<usize> = ascending.iter().rev().copied().collect();
    if ascending == stable {
        vec![stable.to_vec(), descending]
    } else if descending == stable {
        vec![stable.to_vec(), ascending]
    } else {
        vec![stable.to_vec(), ascending, descending]
    }
}

fn compositions(n: usize) -> Vec<Vec<usize>> {
    if n <= MAX_FULL_ENUMERATION {
        let total = 1usize << (n - 1);
        let mut result = Vec::with_capacity(total);
        for mask in 0..total {
            let mut counts = Vec::with_capacity(mask.count_ones() as usize + 1);
            let mut count = 1usize;
            for bit in 0..n - 1 {
                if mask & (1usize << bit) != 0 {
                    counts.push(count);
                    count = 1;
                } else {
                    count += 1;
                }
            }
            counts.push(count);
            result.push(counts);
        }
        return result;
    }
    let mut result = Vec::new();
    for rows in 1..=n {
        let base = n / rows;
        let rest = n % rows;
        let first: Vec<usize> = (0..rows)
            .map(|r| base + if r < rest { 1 } else { 0 })
            .collect();
        let last: Vec<usize> = (0..rows)
            .map(|r| base + if r >= rows - rest { 1 } else { 0 })
            .collect();
        result.push(first);
        if rest != 0 {
            result.push(last);
        }
    }
    result
}

fn moved_count(order: &[usize], stable: &[usize]) -> usize {
    order.iter().zip(stable).filter(|(a, b)| a != b).count()
}

struct Evaluator<'a> {
    aspects: &'a [f32],
    weights: &'a [f32],
    min_aspect: f32,
    max_aspect: f32,
    previous_aspect: f32,
    free: bool,
    share: Vec<f32>,
    row_natural: Vec<f32>,
    row_height: Vec<f32>,
}

impl<'a> Evaluator<'a> {
    fn new(
        aspects: &'a [f32],
        weights: &'a [f32],
        min_aspect: f32,
        max_aspect: f32,
        previous_aspect: f32,
    ) -> Self {
        Self {
            aspects,
            weights,
            min_aspect,
            max_aspect,
            previous_aspect,
            free: max_aspect > min_aspect,
            share: vec![0.0; aspects.len()],
            row_natural: vec![0.0; aspects.len()],
            row_height: vec![0.0; aspects.len()],
        }
    }

    fn evaluate(
        &mut self,
        order: &[usize],
        counts: &[usize],
        base_cost: f32,
        best: &mut LayoutBest,
        transposed: bool,
    ) {
        let n = order.len();
        let rows = counts.len();
        let mut natural_sum = 0.0f32;
        let mut index = 0;
        for (r, &count) in counts.iter().enumerate() {
            let row_aspect = self.row_shares(order, index, count);
            self.row_natural[r] = 1.0 / row_aspect;
            natural_sum += self.row_natural[r];
            index += count;
        }

        for step in 0..=BLEND_STEPS {
            let t = step as f32 / BLEND_STEPS as f32;
            let mut sum = 0.0f32;
            for (r, &count) in counts.iter().enumerate() {
                let natural = self.row_natural[r] / natural_sum;
                let equal = count as f32 / n as f32;
                self.row_height[r] = ((natural as f64).powf((1.0 - t) as f64)
                    * (equal as f64).powf(t as f64)) as f32;
                sum += self.row_height[r];
            }
            for r in 0..rows {
                self.row_height[r] /= sum;
            }

            let mut candidates = [0.0f32; 2];
            let mut candidate_count = 0;
            if self.free {
                candidates[candidate_count] = clamp(
                    self.best_container_aspect(order, counts),
                    self.min_aspect,
                    self.max_aspect,
                );
                candidate_count += 1;
                if self.previous_aspect >= self.min_aspect
                    && self.previous_aspect <= self.max_aspect
                {
                    candidates[candidate_count] = self.previous_aspect;
                    candidate_count += 1;
                }
            } else {
                candidates[candidate_count] = self.min_aspect;
                candidate_count += 1;
            }
            for &container_aspect in &candidates[..candidate_count] {
                let cost = base_cost
                    + self.container_cost(container_aspect)
                    + self.tiles_cost(order, counts, container_aspect);
                if cost < best.result.cost - 1e-5f32 {
                    self.save(best, cost, order, counts, container_aspect, transposed);
                }
            }
        }
    }

    fn row_shares(&mut self, order: &[usize], from: usize, count: usize) -> f32 {
        let mut log_sum = 0.0f64;
        let mut known = 0usize;
        for j in 0..count {
            let aspect = self.aspects[order[from + j]];
            if aspect > 0.0 {
                log_sum += (aspect as f64).ln();
                known += 1;
            }
        }
        let mean = if known > 0 {
            (log_sum / known as f64).exp() as f32
        } else {
            1.0
        };
        let mut sum = 0.0f32;
        for j in 0..count {
            let aspect = self.aspects[order[from + j]];
            let weight = if aspect > 0.0 {
                clamp(aspect / mean, 1.0 / FLEX, FLEX)
            } else {
                1.0
            };
            self.share[from + j] = weight;
            sum += weight;
        }
        for j in 0..count {
            self.share[from + j] /= sum;
        }
        mean * sum
    }

    fn best_container_aspect(&self, order: &[usize], counts: &[usize]) -> f32 {
        let mut log_sum = 0.0f64;
        let mut weight_sum = 0.0f64;
        let mut index = 0;
        for (r, &count) in counts.iter().enumerate() {
            for _ in 0..count {
                let aspect = self.aspects[order[index]];
                let weight = if aspect > 0.0 {
                    self.weights[order[index]]
                } else {
                    UNKNOWN_WEIGHT
                };
                log_sum += (weight as f64)
                    * (((if aspect > 0.0 { aspect } else { 1.0 }) * self.row_height[r]
                        / self.share[index]) as f64)
                        .ln();
                weight_sum += weight as f64;
                index += 1;
            }
        }
        (log_sum / weight_sum).exp() as f32
    }

    fn container_cost(&self, container_aspect: f32) -> f32 {
        let mut cost = 0.0f32;
        let log_aspect = java_log(container_aspect);
        if self.previous_aspect > 0.0 {
            cost += ASPECT_CHANGE_WEIGHT * (log_aspect - java_log(self.previous_aspect)).abs();
        }
        if self.free {
            cost += COMPACT_WEIGHT * log_aspect * log_aspect;
        }
        cost
    }

    fn tiles_cost(&self, order: &[usize], counts: &[usize], container_aspect: f32) -> f32 {
        let n = order.len();
        let mut cost = 0.0f32;
        let mut min_area = f32::MAX;
        let mut max_area = 0.0f32;
        let mut index = 0;
        for (r, &count) in counts.iter().enumerate() {
            let height = self.row_height[r];
            for _ in 0..count {
                let area = self.share[index] * height;
                min_area = min_area.min(area);
                max_area = max_area.max(area);
                let aspect = self.aspects[order[index]];
                let tile_aspect = container_aspect * self.share[index] / height;
                if aspect > 0.0 {
                    let crop = 1.0 - aspect.min(tile_aspect) / aspect.max(tile_aspect);
                    cost += self.weights[order[index]] * (crop + CROP_SQUARE_WEIGHT * crop * crop);
                } else {
                    cost +=
                        UNKNOWN_WEIGHT * (1.0 - 1.0f32.min(tile_aspect) / 1.0f32.max(tile_aspect));
                }
                let deviation = java_log(area * n as f32);
                cost += AREA_WEIGHT * deviation * deviation;
                index += 1;
            }
        }
        let excess = java_log(max_area / min_area / AREA_RATIO_LIMIT);
        if excess > 0.0 {
            cost += AREA_LIMIT_WEIGHT * excess;
        }
        cost
    }

    fn save(
        &self,
        best: &mut LayoutBest,
        cost: f32,
        order: &[usize],
        counts: &[usize],
        container_aspect: f32,
        transposed: bool,
    ) {
        let n = order.len();
        best.result.cost = cost;
        best.result.columns = transposed;
        best.result.order = order.iter().map(|&v| v as i32).collect();
        best.result.counts = counts.iter().map(|&v| v as i32).collect();
        best.result.aspect = if transposed {
            1.0 / container_aspect
        } else {
            container_aspect
        };
        best.result.rects = vec![0.0; n * 4];
        let mut index = 0;
        let mut top = 0.0f32;
        for (r, &count) in counts.iter().enumerate() {
            let bottom = if r == counts.len() - 1 {
                1.0
            } else {
                top + self.row_height[r]
            };
            let mut left = 0.0f32;
            for j in 0..count {
                let right = if j == count - 1 {
                    1.0
                } else {
                    left + self.share[index]
                };
                let item = order[index];
                let base = item * 4;
                if transposed {
                    best.result.rects[base] = top;
                    best.result.rects[base + 1] = left;
                    best.result.rects[base + 2] = bottom;
                    best.result.rects[base + 3] = right;
                } else {
                    best.result.rects[base] = left;
                    best.result.rects[base + 1] = top;
                    best.result.rects[base + 2] = right;
                    best.result.rects[base + 3] = bottom;
                }
                left = right;
                index += 1;
            }
            top = bottom;
        }
    }
}

pub(crate) fn mosaic_layout(
    aspects: &[f32],
    crop_weights: Option<&[f32]>,
    min_aspect: f32,
    max_aspect: f32,
    previous_rank: Option<&[i32]>,
    previous_aspect: f32,
) -> MosaicResult {
    let n = aspects.len();
    if n == 0 {
        return MosaicResult {
            aspect: clamp(
                if previous_aspect > 0.0 {
                    previous_aspect
                } else {
                    1.0
                },
                min_aspect,
                max_aspect,
            ),
            rects: Vec::new(),
            order: Vec::new(),
            columns: false,
            counts: Vec::new(),
            cost: 0.0,
        };
    }

    let stable = stable_order(previous_rank, n);
    let orders = candidate_orders(aspects, &stable);
    let all_compositions = compositions(n);
    let inverted: Vec<f32> = aspects
        .iter()
        .map(|&a| if a > 0.0 { 1.0 / a } else { 0.0 })
        .collect();
    let weights = crop_weights.map_or_else(|| vec![1.0; n], |values| values.to_vec());
    let mut rows = Evaluator::new(aspects, &weights, min_aspect, max_aspect, previous_aspect);
    let mut columns = Evaluator::new(
        &inverted,
        &weights,
        1.0 / max_aspect,
        1.0 / min_aspect,
        if previous_aspect > 0.0 {
            1.0 / previous_aspect
        } else {
            0.0
        },
    );
    let mut best = LayoutBest {
        result: MosaicResult {
            aspect: 0.0,
            rects: Vec::new(),
            order: Vec::new(),
            columns: false,
            counts: Vec::new(),
            cost: f32::MAX,
        },
    };
    for order in &orders {
        let order_cost = ORDER_WEIGHT * moved_count(order, &stable) as f32;
        for counts in &all_compositions {
            rows.evaluate(order, counts, order_cost, &mut best, false);
            if counts.len() > 1 {
                columns.evaluate(order, counts, order_cost, &mut best, true);
            }
        }
    }
    best.result
}

type ChartMeasurements = (Vec<f32>, Vec<i64>, Vec<i64>, usize);

/// Numeric part of ChartData.measure and StackLinearChartData.measure.
/// Date labels, JSON parsing and Java segment-tree objects remain on the Java side.
pub(crate) fn measure_chart_numeric(
    x: &[i64],
    values: &[i64],
    line_count: usize,
    point_count: usize,
) -> Option<ChartMeasurements> {
    if point_count == 0 || x.len() != point_count {
        return None;
    }
    let cells = line_count.checked_mul(point_count)?;
    if values.len() != cells {
        return None;
    }

    let mut x_percentage = vec![0.0f32; point_count];
    if point_count == 1 {
        x_percentage[0] = 1.0;
    } else {
        let start = x[0];
        let end = x[point_count - 1];
        let span = end.wrapping_sub(start) as f32;
        for (index, value) in x.iter().enumerate() {
            // Java performs the long subtraction before both float conversions.
            x_percentage[index] = value.wrapping_sub(start) as f32 / span;
        }
    }

    let mut y_sum = vec![0i64; point_count];
    for point in 0..point_count {
        let mut sum = 0i64;
        for line in 0..line_count {
            sum = sum.wrapping_add(values[line * point_count + point]);
        }
        y_sum[point] = sum;
    }

    let step = ((point_count as f32 / 140.0).round() as usize).max(1);
    let max_size = point_count / step;
    let mut simplified = vec![0i64; line_count * max_size];
    let mut max = vec![0i64; line_count];
    let mut simplified_size = 0usize;
    for point in 0..point_count {
        for line in 0..line_count {
            let value = values[line * point_count + point];
            if value > max[line] {
                max[line] = value;
            }
        }
        if point % step == 0 {
            for line in 0..line_count {
                simplified[line * max_size + simplified_size] = max[line];
                max[line] = 0;
            }
            simplified_size += 1;
            if simplified_size >= max_size {
                break;
            }
        }
    }
    Some((x_percentage, y_sum, simplified, simplified_size))
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustLayoutChartsBridge_nativeMosaicLayout(
    env: JNIEnv,
    _class: JClass,
    aspects_array: JFloatArray,
    weights_array: JFloatArray,
    min_aspect: jfloat,
    max_aspect: jfloat,
    ranks_array: JIntArray,
    previous_aspect: jfloat,
    out_summary: JFloatArray,
    out_order: JIntArray,
    out_counts: JIntArray,
    out_rects: JFloatArray,
) -> jboolean {
    if aspects_array.is_null()
        || out_summary.is_null()
        || out_order.is_null()
        || out_counts.is_null()
        || out_rects.is_null()
    {
        return JNI_FALSE;
    }
    let Ok(n) = env.get_array_length(&aspects_array) else {
        return JNI_FALSE;
    };
    if !(0..=64).contains(&n)
        || env.get_array_length(&out_summary).unwrap_or(0) < 4
        || env.get_array_length(&out_order).unwrap_or(0) < n
        || env.get_array_length(&out_counts).unwrap_or(0) < n
        || env.get_array_length(&out_rects).unwrap_or(0) < n.saturating_mul(4)
    {
        return JNI_FALSE;
    }
    let mut aspects = vec![0.0f32; n as usize];
    if env
        .get_float_array_region(&aspects_array, 0, &mut aspects)
        .is_err()
    {
        return JNI_FALSE;
    }
    let weights = if weights_array.is_null() {
        None
    } else {
        if env.get_array_length(&weights_array).unwrap_or(-1) != n {
            return JNI_FALSE;
        }
        let mut values = vec![0.0f32; n as usize];
        if env
            .get_float_array_region(&weights_array, 0, &mut values)
            .is_err()
        {
            return JNI_FALSE;
        }
        Some(values)
    };
    let ranks = if ranks_array.is_null() {
        None
    } else {
        if env.get_array_length(&ranks_array).unwrap_or(-1) != n {
            return JNI_FALSE;
        }
        let mut values = vec![0i32; n as usize];
        if env
            .get_int_array_region(&ranks_array, 0, &mut values)
            .is_err()
        {
            return JNI_FALSE;
        }
        Some(values)
    };
    let result = mosaic_layout(
        &aspects,
        weights.as_deref(),
        min_aspect,
        max_aspect,
        ranks.as_deref(),
        previous_aspect,
    );
    let summary = [
        result.aspect,
        result.cost,
        if result.columns { 1.0 } else { 0.0 },
        result.counts.len() as f32,
    ];
    if env
        .set_float_array_region(&out_summary, 0, &summary)
        .is_err()
    {
        return JNI_FALSE;
    }
    if !result.order.is_empty()
        && env
            .set_int_array_region(&out_order, 0, &result.order)
            .is_err()
    {
        return JNI_FALSE;
    }
    if !result.counts.is_empty()
        && env
            .set_int_array_region(&out_counts, 0, &result.counts)
            .is_err()
    {
        return JNI_FALSE;
    }
    if !result.rects.is_empty()
        && env
            .set_float_array_region(&out_rects, 0, &result.rects)
            .is_err()
    {
        return JNI_FALSE;
    }
    JNI_TRUE
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustLayoutChartsBridge_nativeMeasureChartNumeric(
    env: JNIEnv,
    _class: JClass,
    x_array: JLongArray,
    values_array: JLongArray,
    line_count: jint,
    point_count: jint,
    out_x_percentage: JFloatArray,
    out_y_sum: JLongArray,
    out_simplified_y: JLongArray,
    out_meta: JIntArray,
) -> jboolean {
    if x_array.is_null()
        || values_array.is_null()
        || out_x_percentage.is_null()
        || out_y_sum.is_null()
        || out_simplified_y.is_null()
        || out_meta.is_null()
        || line_count < 0
        || point_count <= 0
    {
        return JNI_FALSE;
    }
    let Ok(x_len) = env.get_array_length(&x_array) else {
        return JNI_FALSE;
    };
    let Ok(values_len) = env.get_array_length(&values_array) else {
        return JNI_FALSE;
    };
    let Ok(line_count) = usize::try_from(line_count) else {
        return JNI_FALSE;
    };
    let Ok(point_count) = usize::try_from(point_count) else {
        return JNI_FALSE;
    };
    let Some(cells) = line_count.checked_mul(point_count) else {
        return JNI_FALSE;
    };
    if x_len as usize != point_count
        || values_len as usize != cells
        || env.get_array_length(&out_x_percentage).unwrap_or(-1) as usize != point_count
        || env.get_array_length(&out_y_sum).unwrap_or(-1) as usize != point_count
        || env.get_array_length(&out_meta).unwrap_or(0) < 2
    {
        return JNI_FALSE;
    }
    let step = ((point_count as f32 / 140.0).round() as usize).max(1);
    let max_size = point_count / step;
    let Some(simplified_len) = line_count.checked_mul(max_size) else {
        return JNI_FALSE;
    };
    if env.get_array_length(&out_simplified_y).unwrap_or(-1) as usize != simplified_len {
        return JNI_FALSE;
    }
    let mut x = vec![0i64; point_count];
    let mut values = vec![0i64; cells];
    if env.get_long_array_region(&x_array, 0, &mut x).is_err()
        || env
            .get_long_array_region(&values_array, 0, &mut values)
            .is_err()
    {
        return JNI_FALSE;
    }
    let Some((x_percentage, y_sum, simplified, simplified_size)) =
        measure_chart_numeric(&x, &values, line_count, point_count)
    else {
        return JNI_FALSE;
    };
    let meta = [simplified_size as jint, max_size as jint];
    if env
        .set_float_array_region(&out_x_percentage, 0, &x_percentage)
        .is_err()
        || env.set_long_array_region(&out_y_sum, 0, &y_sum).is_err()
        || env.set_int_array_region(&out_meta, 0, &meta).is_err()
    {
        return JNI_FALSE;
    }
    if !simplified.is_empty()
        && env
            .set_long_array_region(&out_simplified_y, 0, &simplified)
            .is_err()
    {
        return JNI_FALSE;
    }
    JNI_TRUE
}

#[cfg(test)]
mod tests {
    use super::mosaic_layout;

    fn parse_floats(text: &str) -> Vec<f32> {
        if text.is_empty() {
            Vec::new()
        } else {
            text.split(',').map(|v| v.parse().unwrap()).collect()
        }
    }

    fn parse_ints(text: &str) -> Option<Vec<i32>> {
        if text == "-" {
            None
        } else {
            Some(text.split(',').map(|v| v.parse().unwrap()).collect())
        }
    }

    fn expected_floats(text: &str) -> Vec<f32> {
        if text == "-" {
            Vec::new()
        } else {
            text.split(',')
                .map(|v| f32::from_bits(u32::from_str_radix(v, 16).unwrap()))
                .collect()
        }
    }

    #[test]
    fn matches_java_golden_corpus() {
        let corpus = include_str!("../../Tools/tests/stage7_mosaic_golden.tsv");
        let mut cases = 0;
        for line in corpus.lines() {
            let f: Vec<&str> = line.split('\t').collect();
            assert_eq!(f.len(), 13, "bad corpus row: {line}");
            let aspects = parse_floats(f[1]);
            let weights = if f[2] == "-" {
                None
            } else {
                Some(parse_floats(f[2]))
            };
            let min = f[3].parse().unwrap();
            let max = f[4].parse().unwrap();
            let ranks = parse_ints(f[5]);
            let previous = f[6].parse().unwrap();
            let result = mosaic_layout(
                &aspects,
                weights.as_deref(),
                min,
                max,
                ranks.as_deref(),
                previous,
            );
            let expected_aspect = expected_floats(f[7])[0];
            let expected_columns = f[8] == "1";
            let expected_cost = expected_floats(f[9])[0];
            let expected_order = parse_ints(f[10]).unwrap_or_default();
            let expected_counts = parse_ints(f[11]).unwrap_or_default();
            let expected_rects = expected_floats(f[12]);
            assert_eq!(result.columns, expected_columns, "{}: orientation", f[0]);
            assert_eq!(result.order, expected_order, "{}: order", f[0]);
            assert_eq!(result.counts, expected_counts, "{}: row counts", f[0]);
            assert_eq!(
                result.aspect.to_bits(),
                expected_aspect.to_bits(),
                "{}: aspect",
                f[0]
            );
            assert_eq!(
                result.cost.to_bits(),
                expected_cost.to_bits(),
                "{}: cost",
                f[0]
            );
            assert_eq!(
                result.rects.len(),
                expected_rects.len(),
                "{}: rect length",
                f[0]
            );
            for (index, (actual, expected)) in result.rects.iter().zip(&expected_rects).enumerate()
            {
                assert_eq!(
                    actual.to_bits(),
                    expected.to_bits(),
                    "{}: rect[{index}]",
                    f[0]
                );
            }
            cases += 1;
        }
        assert_eq!(cases, 778);
    }
}
