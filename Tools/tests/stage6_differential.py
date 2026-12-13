#!/usr/bin/env python3
"""Stage 6 host differential tests for the Rust kernels and Java fallbacks."""

from pathlib import Path
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[2]
RUST_MODULE = ROOT / "rustgram-core/src/media_algorithms_stage.rs"
JAVA_GATEWAY = ROOT / "TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustMediaAlgorithmsJni.java"
JAVA_OUTLINE = ROOT / "TMessagesProj/src/main/java/org/telegram/ui/Wallet/WalletStickerOutline.java"
TMP_BASE = Path("/data/data/com.termux/files/usr/tmp/opencode")

ANDROID_STUBS = {
    "android/graphics/Bitmap.java": r"""
package android.graphics;
public class Bitmap {
    public enum Config { ARGB_8888, ALPHA_8 }
    public static Bitmap createBitmap(int[] pixels, int width, int height, Config config) { return new Bitmap(); }
    public static Bitmap createBitmap(int width, int height, Config config) { return new Bitmap(); }
    public static Bitmap createScaledBitmap(Bitmap bitmap, int width, int height, boolean filter) { return new Bitmap(); }
    public Bitmap extractAlpha() { return new Bitmap(); }
    public void recycle() { }
}
""",
    "android/graphics/BlurMaskFilter.java": r"""
package android.graphics;
public class BlurMaskFilter {
    public enum Blur { NORMAL }
    public BlurMaskFilter(float radius, Blur blur) { }
}
""",
    "android/graphics/Canvas.java": r"""
package android.graphics;
public class Canvas {
    public Canvas(Bitmap bitmap) { }
    public void drawBitmap(Bitmap bitmap, float left, float top, Paint paint) { }
}
""",
    "android/graphics/Paint.java": r"""
package android.graphics;
public class Paint {
    public static final int ANTI_ALIAS_FLAG = 1;
    public Paint(int flags) { }
    public void setMaskFilter(BlurMaskFilter filter) { }
}
""",
    "org/telegram/messenger/DispatchQueue.java": r"""
package org.telegram.messenger;
public class DispatchQueue {
    public DispatchQueue(String name) { }
    public void postRunnable(Runnable runnable) { }
}
""",
}

RUST_RUNNER = r"""
#[path = "media_algorithms_stage.rs"]
mod media_algorithms_stage;

use media_algorithms_stage::{compose_wallet_sticker_outline, prepare_track_timing};

fn feed_bytes(mut hash: u64, bytes: impl IntoIterator<Item = u8>) -> u64 {
    for byte in bytes { hash = (hash ^ byte as u64).wrapping_mul(1_099_511_628_211); }
    hash
}
fn feed_i32(hash: u64, values: &[i32]) -> u64 {
    feed_bytes(hash, values.iter().flat_map(|value| value.to_le_bytes()))
}
fn feed_i64(hash: u64, values: &[i64]) -> u64 {
    feed_bytes(hash, values.iter().flat_map(|value| value.to_le_bytes()))
}
fn outline(label: &str, src: Vec<i32>) {
    let mut out = vec![0; 288 * 288];
    let mut alpha = vec![0; 288 * 288];
    let mut line = vec![0; 288];
    assert!(compose_wallet_sticker_outline(&src, &mut out, &mut alpha, &mut line));
    let hash = feed_i32(feed_i32(feed_i32(0xcbf2_9ce4_8422_2325, &out), &alpha), &line);
    println!("OUTLINE {label} {hash:016x}");
}
fn timing(label: &str, times: &[i64], indices: &[i32], dts: &[i64]) {
    let count = times.len();
    let mut durations = vec![0; count];
    let mut compositions = vec![0; count];
    let mut order = vec![0; count];
    let mut updated = vec![0; count];
    let mut duration = [0];
    let status = prepare_track_timing(times, indices, dts, &mut durations, &mut compositions,
        &mut order, &mut updated, &mut duration).unwrap();
    let hash = feed_i32(
        feed_i64(feed_i32(feed_i64(feed_i32(feed_i64(0xcbf2_9ce4_8422_2325, &durations),
            &compositions), &updated), &order), &duration), &[status as i32]);
    println!("TIMING {label} {hash:016x}");
}
fn main() {
    let alpha = [0u32, 1, 126, 127, 128, 129, 254, 255];
    let boundary = (0..288 * 288).map(|i| (alpha[i % alpha.len()] << 24
        | (i.wrapping_mul(0x45d9_f3b) as u32 & 0x00ff_ffff)) as i32).collect();
    outline("boundary", boundary);
    outline("empty", vec![0; 288 * 288]);
    outline("opaque", vec![0xff12_3456u32 as i32; 288 * 288]);
    timing("empty", &[], &[], &[]);
    timing("duplicate", &[0, 0, 0, 4], &[0, 1, 2, 3], &[0, 0, 0, 0]);
    timing("reordered", &[300, 100, 100, 900], &[0, 1, 2, 3], &[0, 0, 0, 0]);
    timing("extreme", &[i64::MIN, i64::MAX, -1], &[0, 1, 2], &[11, 22, 33]);
}
"""

JAVA_HARNESS = r"""
package org.telegram.ui.Wallet;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import me.s0nd3r.rustgram.core.RustMediaAlgorithmsJni;

public final class Stage6JavaFallbackHarness {
    private static final int N = WalletStickerOutline.SIZE;
    private static final int CAP = WalletStickerOutline.RADIUS + 1;

    private static int over(int color, int alpha) {
        int sa = color >>> 24;
        if (sa == 255) return color;
        if (sa == 0) return alpha << 24 | 0xFFFFFF;
        int da = alpha * (255 - sa) / 255, ra = sa + da;
        int r = ((color >> 16 & 255) * sa + 255 * da) / ra;
        int g = ((color >> 8 & 255) * sa + 255 * da) / ra;
        int b = ((color & 255) * sa + 255 * da) / ra;
        return ra << 24 | r << 16 | g << 8 | b;
    }

    private static void reference(int[] src, int[] out, int[] alpha, int[] line) {
        int[] rim = new int[2 * CAP * CAP + 1];
        for (int d2 = 0; d2 < rim.length; d2++) {
            rim[d2] = (int) (255 * Math.max(0, Math.min(1, WalletStickerOutline.RADIUS + .5 - Math.sqrt(d2))));
        }
        for (int y = 0; y < N; y++) {
            int row = y * N, d = CAP;
            for (int x = 0; x < N; x++) {
                d = (src[row + x] >>> 24) >= 128 ? 0 : Math.min(d + 1, CAP);
                alpha[row + x] = d;
            }
            d = CAP;
            for (int x = N - 1; x >= 0; x--) {
                d = alpha[row + x] == 0 ? 0 : Math.min(d + 1, CAP);
                if (d < alpha[row + x]) alpha[row + x] = d;
            }
        }
        for (int x = 0; x < N; x++) {
            for (int y = 0; y < N; y++) line[y] = alpha[y * N + x];
            for (int y = 0; y < N; y++) {
                int best = rim.length - 1;
                for (int yy = Math.max(0, y - CAP); yy <= Math.min(N - 1, y + CAP); yy++) {
                    int dx = line[yy];
                    if (dx >= CAP) continue;
                    int dy = yy - y, d2 = dx * dx + dy * dy;
                    if (d2 < best) best = d2;
                }
                alpha[y * N + x] = rim[best];
            }
        }
        for (int i = 0; i < N * N; i++) out[i] = over(src[i], Math.max(alpha[i], src[i] >>> 24));
    }

    private static long feed(long hash, int value) {
        for (int shift = 0; shift < 32; shift += 8) {
            hash = (hash ^ ((value >>> shift) & 255L)) * 1099511628211L;
        }
        return hash;
    }

    private static long feed(long hash, long value) {
        for (int shift = 0; shift < 64; shift += 8) {
            hash = (hash ^ ((value >>> shift) & 255L)) * 1099511628211L;
        }
        return hash;
    }

    private static long outline(String label, int[] input) {
        int[] expected = new int[input.length], expectedAlpha = new int[input.length], expectedLine = new int[N];
        int[] actual = new int[input.length], actualAlpha = new int[input.length], actualLine = new int[N];
        reference(input, expected, expectedAlpha, expectedLine);
        WalletStickerOutline.compose(input, actual, actualAlpha, actualLine);
        if (!Arrays.equals(actual, expected) || !Arrays.equals(actualAlpha, expectedAlpha)
                || !Arrays.equals(actualLine, expectedLine)) {
            throw new AssertionError("Java fallback differential failed");
        }
        long hash = 0xcbf29ce484222325L;
        for (int value : actual) hash = feed(hash, value);
        for (int value : actualAlpha) hash = feed(hash, value);
        for (int value : actualLine) hash = feed(hash, value);
        System.out.println("OUTLINE " + label + " " + String.format(Locale.ROOT, "%016x", hash));
        return hash;
    }

    private static final class Timing {
        final long[] durations, updated;
        final int[] compositions, order;
        final long duration;
        final boolean outOfOrder;
        Timing(long[] durations, int[] compositions, int[] order, long[] updated,
                long duration, boolean outOfOrder) {
            this.durations = durations;
            this.compositions = compositions;
            this.order = order;
            this.updated = updated;
            this.duration = duration;
            this.outOfOrder = outOfOrder;
        }
    }

    private static Timing timingReference(long[] times, int[] indices, long[] currentDts) {
        int count = times.length;
        Integer[] sortedPositions = new Integer[count];
        for (int i = 0; i < count; i++) sortedPositions[i] = i;
        Arrays.sort(sortedPositions, Comparator.comparingLong(position -> times[position]));
        long[] durations = new long[count];
        long duration = 0, minDelta = Long.MAX_VALUE, last = 0;
        boolean outOfOrder = false;
        for (int sortedPosition = 0; sortedPosition < count; sortedPosition++) {
            int position = sortedPositions[sortedPosition];
            long delta = times[position] - last;
            last = times[position];
            durations[indices[position]] = delta;
            if (indices[position] != 0) duration += delta;
            if (delta > 0 && delta < Integer.MAX_VALUE) minDelta = Math.min(minDelta, delta);
            if (indices[position] != sortedPosition) outOfOrder = true;
        }
        if (count > 0) {
            durations[0] = minDelta;
            duration += minDelta;
        }
        long[] updated = currentDts.clone();
        for (int position = 1; position < count; position++) {
            updated[position] = durations[position] + updated[position - 1];
        }
        int[] compositions = new int[count];
        if (outOfOrder) {
            for (int sortedPosition = 0; sortedPosition < count; sortedPosition++) {
                int position = sortedPositions[sortedPosition], originalPosition = 0;
                while (indices[originalPosition] != indices[position]) originalPosition++;
                compositions[indices[position]] = (int) (times[position] - updated[originalPosition]);
            }
        }
        int[] order = new int[count];
        for (int i = 0; i < count; i++) order[i] = indices[sortedPositions[i]];
        return new Timing(durations, compositions, order, updated, duration, outOfOrder);
    }

    private static long timing(String label, long[] times, int[] indices, long[] dts) {
        Timing value = timingReference(times, indices, dts);
        long hash = 0xcbf29ce484222325L;
        for (long item : value.durations) hash = feed(hash, item);
        for (int item : value.compositions) hash = feed(hash, item);
        for (long item : value.updated) hash = feed(hash, item);
        for (int item : value.order) hash = feed(hash, item);
        hash = feed(hash, value.duration);
        hash = feed(hash, value.outOfOrder ? 1 : 0);
        System.out.println("TIMING " + label + " " + String.format(Locale.ROOT, "%016x", hash));
        return hash;
    }

    public static void main(String[] args) {
        int[] boundaryAlpha = {0, 1, 126, 127, 128, 129, 254, 255};
        int[] pixels = new int[N * N];
        for (int i = 0; i < pixels.length; i++) {
            int alpha = boundaryAlpha[i % boundaryAlpha.length];
            pixels[i] = alpha << 24 | (i * 0x45d9f3b & 0xFFFFFF);
        }
        outline("boundary", pixels);
        outline("empty", new int[N * N]);
        Arrays.fill(pixels, 0xFF123456);
        outline("opaque", pixels);
        timing("empty", new long[0], new int[0], new long[0]);
        timing("duplicate", new long[]{0, 0, 0, 4}, new int[]{0, 1, 2, 3}, new long[]{0, 0, 0, 0});
        timing("reordered", new long[]{300, 100, 100, 900}, new int[]{0, 1, 2, 3}, new long[]{0, 0, 0, 0});
        timing("extreme", new long[]{Long.MIN_VALUE, Long.MAX_VALUE, -1},
                new int[]{0, 1, 2}, new long[]{11, 22, 33});

        long[] times = {1L};
        int[] indices = {0};
        long[] dts = {0L}, durations = {41L}, updated = {42L}, total = {43L};
        int[] compositions = {44}, order = {45};
        int status = RustMediaAlgorithmsJni.prepareTrackTiming(
                times, indices, dts, durations, compositions, order, updated, total);
        if (status != -1 || durations[0] != 41 || compositions[0] != 44 || order[0] != 45
                || updated[0] != 42 || total[0] != 43) {
            throw new AssertionError("missing-native timing fallback did not preserve outputs");
        }
        System.out.println("Stage 6 Java outline/fallback parity: OK");
    }
}
"""

with tempfile.TemporaryDirectory(prefix="stage6-", dir=TMP_BASE if TMP_BASE.is_dir() else None) as temp:
    temp_path = Path(temp)
    rust_test = temp_path / "media_algorithms_stage_tests"
    subprocess.run(
        ["rustc", "--edition=2021", "--test", str(RUST_MODULE), "-o", str(rust_test)],
        cwd=ROOT,
        check=True,
    )
    subprocess.run([str(rust_test)], cwd=ROOT, check=True, timeout=120)

    runner_source = temp_path / "stage6_runner.rs"
    runner_module = temp_path / "media_algorithms_stage.rs"
    runner_source.write_text(RUST_RUNNER, encoding="utf-8")
    runner_module.write_text(
        RUST_MODULE.read_text(encoding="utf-8").replace(
            '#[cfg(all(target_os = "android", not(test)))]', "#[cfg(any())]"
        ),
        encoding="utf-8",
    )
    rust_runner = temp_path / "stage6_runner"
    subprocess.run(
        ["rustc", "--edition=2021", str(runner_source), "-o", str(rust_runner)],
        cwd=ROOT,
        check=True,
    )
    rust_output = subprocess.run(
        [str(rust_runner)], cwd=ROOT, check=True, capture_output=True, text=True, timeout=120
    ).stdout.splitlines()

    java_files = []
    for relative, contents in ANDROID_STUBS.items():
        source = temp_path / relative
        source.parent.mkdir(parents=True, exist_ok=True)
        source.write_text(contents, encoding="utf-8")
        java_files.append(str(source))
    harness = temp_path / "org/telegram/ui/Wallet/Stage6JavaFallbackHarness.java"
    harness.parent.mkdir(parents=True, exist_ok=True)
    harness.write_text(JAVA_HARNESS, encoding="utf-8")
    java_files.extend([str(JAVA_GATEWAY), str(JAVA_OUTLINE), str(harness)])
    classes = temp_path / "classes"
    classes.mkdir()
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", str(classes), *java_files], cwd=ROOT, check=True)
    java_output = subprocess.run(
        ["java", "-cp", str(classes), "org.telegram.ui.Wallet.Stage6JavaFallbackHarness"],
        cwd=ROOT,
        check=True,
        capture_output=True,
        text=True,
        timeout=120,
    ).stdout.splitlines()
    rust_digests = [line for line in rust_output if line.startswith(("OUTLINE ", "TIMING "))]
    java_digests = [line for line in java_output if line.startswith(("OUTLINE ", "TIMING "))]
    if rust_digests != java_digests:
        raise AssertionError(
            "Rust/Java digest mismatch:\n"
            + "Rust: " + repr(rust_digests)
            + "\nJava: " + repr(java_digests)
        )
    print("Stage 6 Rust/Java digest differential: OK")
