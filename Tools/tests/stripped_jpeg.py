#!/usr/bin/env python3
"""CI regression: python -m pip install Pillow && python Tools/tests/stripped_jpeg.py.

Requires rustc and a JDK. Compiles the production reconstruction function and
ImageLoader method verbatim in isolated host harnesses. Pillow/libjpeg performs
real decoding; Android drawing/blur are stubbed, so device rendering remains an
APK/device check. No additional production dependencies or tracked fixtures.
"""
from io import BytesIO
from pathlib import Path
import re
import subprocess
import tempfile

from PIL import Image, ImageChops, ImageStat

ROOT = Path(__file__).resolve().parents[2]
MEDIA = ROOT / "rustgram-core/src/media.rs"
MESSENGER = ROOT / "TMessagesProj/src/main/java/org/telegram/messenger"


def function(source, signature):
    start = source.index(signature)
    body = source.index("{", start)
    depth = 1
    end = body + 1
    while depth:
        depth += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[start:end]


def java_bytes(name):
    source = (MESSENGER / "Bitmaps.java").read_text()
    array = source.split(f"{name} = new byte[]{{", 1)[1].split("};", 1)[0]
    return bytes(int(value, 16) for value in re.findall(r"0x([0-9a-fA-F]{2})", array))


def decode(data):
    with Image.open(BytesIO(data)) as image:
        image.load()  # Reading dimensions alone misses SOS-before-SOF regressions.
        return image.convert("RGB")


def fixture(width, height):
    # Convert the canonical DQT's zigzag order into Pillow's natural order.
    zigzag = [
        0, 1, 8, 16, 9, 2, 3, 10, 17, 24, 32, 25, 18, 11, 4, 5,
        12, 19, 26, 33, 40, 48, 41, 34, 27, 20, 13, 6, 7, 14, 21, 28,
        35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51,
        58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63,
    ]
    header = bytearray(java_bytes("header"))
    tables = []
    for offset in (25, 94):
        table = [0] * 64
        for natural, value in zip(zigzag, header[offset:offset + 64]):
            table[natural] = value
        tables.append(table)
    image = Image.new("RGB", (width, height))
    image.putdata([
        (40 + x * 190 // max(1, width - 1), 35 + y * 180 // max(1, height - 1),
         60 + ((x // 4 + y // 4) % 2) * 130)
        for y in range(height) for x in range(width)
    ])
    output = BytesIO()
    image.save(output, "JPEG", qtables=tables, subsampling=2, optimize=False, progressive=False)
    jpeg = output.getvalue()
    header[164], header[166] = height, width
    assert jpeg[:len(header)] == header, "Pillow fixture must use the Telegram JPEG header"
    assert jpeg[-2:] == java_bytes("footer")
    return bytes([1, height, width]) + jpeg[len(header):-2], jpeg


JAVA = r"""
import java.nio.file.*;
import java.util.*;
public class StrippedJpegTest {
    static ThreadLocal<byte[]> bytesLocal = new ThreadLocal<>();
    __METHOD__
    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        for (byte[] bad : new byte[][] {null, {}, {1}, {1, 30}, {1, 30, 40},
                {0, 30, 40, 1}, {2, 30, 40, 1}, {1, 0, 40, 1}, {1, 30, 0, 1}}) {
            check(getStrippedPhotoBitmap(bad, null) == null, "invalid data became a bitmap");
        }
        check(me.s0nd3r.rustgram.core.RustEventDispatcher.calls == 0, "invalid data reached JNI");
        // Check decode length independently of the reused buffer's capacity.
        bytesLocal.set(new byte[65536]);
        for (String id : new String[] {"255x1", "40x30", "30x40", "17x31", "1x255"}) {
            byte[] stripped = Files.readAllBytes(root.resolve(id + ".stripped"));
            byte[] expected = Files.readAllBytes(root.resolve(id + ".jpg"));
            me.s0nd3r.rustgram.core.RustEventDispatcher.jpeg = null;
            check(getStrippedPhotoBitmap(stripped, null) == BitmapFactory.result, "fallback failed");
            check(Arrays.equals(BitmapFactory.data, expected), "fallback JPEG mismatch: " + id);
            Files.write(root.resolve(id + ".java.jpg"), BitmapFactory.data);
            me.s0nd3r.rustgram.core.RustEventDispatcher.jpeg = expected;
            SharedConfig.high = false;
            check(getStrippedPhotoBitmap(stripped, "b") == BitmapFactory.result, "Rust path failed");
            check(Arrays.equals(BitmapFactory.data, expected), "Rust bytes changed");
            check(BitmapFactory.config == Bitmap.Config.RGB_565, "low-device config changed");
            SharedConfig.high = true;
            getStrippedPhotoBitmap(stripped, null);
            check(BitmapFactory.config == Bitmap.Config.ARGB_8888, "high-device config changed");
            BitmapFactory.fail = true;
            check(getStrippedPhotoBitmap(stripped, null) == null, "decode failure became a bitmap");
            BitmapFactory.fail = false;
            BitmapFactory.throwError = true;
            check(getStrippedPhotoBitmap(stripped, null) == null, "decode exception became a bitmap");
            BitmapFactory.throwError = false;
        }
    }
}
class Bitmaps {
    static byte[] header = new byte[] {__HEADER__};
    static byte[] footer = {(byte) 0xff, (byte) 0xd9};
}
class Bitmap {
    enum Config {ARGB_8888, RGB_565}
    int getWidth() {return 40;} int getHeight() {return 30;}
    Config getConfig() {return Config.ARGB_8888;} void recycle() {}
    static Bitmap createBitmap(int w, int h, Config c) {return new Bitmap();}
}
class BitmapFactory {
    static class Options {Bitmap.Config inPreferredConfig;}
    static byte[] data; static Bitmap.Config config;
    static boolean fail, throwError; static final Bitmap result = new Bitmap();
    static Bitmap decodeByteArray(byte[] bytes, int offset, int len, Options options) {
        if (throwError) throw new IllegalArgumentException("injected decoder exception");
        data = Arrays.copyOfRange(bytes, offset, offset + len);
        config = options.inPreferredConfig;
        return fail ? null : result;
    }
}
class SharedConfig {static boolean high; static boolean deviceIsHigh() {return high;}}
class TextUtils {static boolean isEmpty(String s) {return s == null || s.isEmpty();}}
class FileLog {static void e(Exception e) {}}
class Utilities {static void blurBitmap(Bitmap b, int r) {}}
class Canvas {
    Canvas(Bitmap b) {} void save() {} void restore() {}
    void scale(float a, float b, float x, float y) {}
    void drawBitmap(Bitmap b, int x, int y, Object paint) {}
    void clipPath(android.graphics.Path p) {}
}
"""


def main():
    source = MEDIA.read_text()
    start = source.index("const STRIPPED_JPEG_HEADER:")
    header = source[start:source.index("];", start) + 2]
    rust = """
use std::io::{Read, Write};
#[derive(Debug)]
enum RustGramError { InvalidArgument { reason: String } }
type RustResult<T> = Result<T, RustGramError>;
""" + header + "\n" + function(source, "pub fn decode_stripped_thumb_jpeg(") + """
fn main() {
    let mut input = Vec::new();
    std::io::stdin().read_to_end(&mut input).unwrap();
    match decode_stripped_thumb_jpeg(&input) {
        Ok(jpeg) => std::io::stdout().write_all(&jpeg).unwrap(),
        Err(_) => std::process::exit(2),
    }
}
"""
    with tempfile.TemporaryDirectory(prefix="rustgram-stripped-") as directory:
        root = Path(directory)
        (root / "main.rs").write_text(rust)
        binary = root / "stripped"
        subprocess.run(["rustc", "--edition=2021", str(root / "main.rs"), "-o", str(binary)], check=True)
        for width, height in [(255, 1), (40, 30), (30, 40), (17, 31), (1, 255)]:
            stripped, expected = fixture(width, height)
            result = subprocess.run([str(binary)], input=stripped, capture_output=True, check=True)
            assert result.stdout == expected, f"Rust JPEG differs at {width}x{height}"
            actual = decode(result.stdout)
            reference = decode(expected)
            assert actual.size == (width, height)
            assert ImageChops.difference(actual, reference).getbbox() is None
            assert max(ImageStat.Stat(actual).mean) > 40, "decoded image is black"
            name = f"{width}x{height}"
            (root / f"{name}.stripped").write_bytes(stripped)
            (root / f"{name}.jpg").write_bytes(expected)
        for bad in [b"", b"\x01", b"\x01\x1e", b"\x01\x1e\x28",
                    b"\x02\x1e\x28\x00", b"\x01\x00\x28\x00", b"\x01\x1e\x00\x00"]:
            result = subprocess.run([str(binary)], input=bad, capture_output=True)
            assert result.returncode == 2 and not result.stdout, "invalid Rust envelope accepted"
        method = function((MESSENGER / "ImageLoader.java").read_text(),
                          "public static Bitmap getStrippedPhotoBitmap(")
        java = JAVA.replace("__METHOD__", method).replace(
            "__HEADER__", ",".join(f"(byte)0x{x:02x}" for x in java_bytes("header")))
        files = {
            "StrippedJpegTest.java": java,
            "android/graphics/Path.java": """package android.graphics;
public class Path {public enum Direction {CW}
public void addCircle(float x,float y,float r,Direction d) {}}""",
            "me/s0nd3r/rustgram/core/RustEventDispatcher.java": """package me.s0nd3r.rustgram.core;
public class RustEventDispatcher {public static byte[] jpeg; public static int calls;
public static byte[] decodeStrippedThumbBytes(byte[] b) {calls++; return jpeg;}}""",
        }
        paths = []
        for name, content in files.items():
            path = root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content)
            paths.append(str(path))
        subprocess.run(["javac", "-d", str(root), *paths], check=True)
        subprocess.run(["java", "-cp", str(root), "StrippedJpegTest", str(root)], check=True)
        for path in root.glob("*.java.jpg"):
            actual = decode(path.read_bytes())
            expected = decode(path.with_name(path.name.replace(".java.jpg", ".jpg")).read_bytes())
            assert actual.size == expected.size
            assert ImageChops.difference(actual, expected).getbbox() is None
    print("Stripped JPEG passed: Rust/Java parity, five real libjpeg decodes, dimensions, invalid data and no black fallback")


if __name__ == "__main__":
    main()
