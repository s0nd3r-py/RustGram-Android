#!/usr/bin/env python3
"""Byte-exact Rust/Java golden checks for stage 8 format helpers."""

from __future__ import annotations

import pathlib
import shutil
import subprocess
import tempfile
from stage_jni import build_jni


ROOT = pathlib.Path(__file__).resolve().parents[2]
RUST_SOURCE = ROOT / "rustgram-core/src/formats_stage.rs"
JAVA_SOURCE = ROOT / "TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustFormatsStage8.java"


def put_u32(output: bytearray, value: int) -> None:
    output.extend(value.to_bytes(4, "little", signed=False))


def expected_protocol(records: list[tuple[int, bytes, bytes, bytes]]) -> bytes:
    output = bytearray()
    put_u32(output, len(records))
    for offset, raw, key, value in records:
        put_u32(output, offset)
        put_u32(output, len(raw))
        put_u32(output, len(key))
        put_u32(output, len(value))
        output.extend(raw)
        output.extend(key)
        output.extend(value)
    return bytes(output)


def records_for(lines: list[bytes]) -> list[tuple[int, bytes, bytes, bytes]]:
    records = []
    offset = 0
    for raw in lines:
        if raw.startswith(b"WPS"):
            key = value = b""
        elif b"=" in raw:
            key, value = raw.split(b"=", 1)
        else:
            key = value = b""
        records.append((offset, raw, key, value))
        offset += len(raw) + 1
        if raw.startswith(b"WPS"):
            break
    return records


def records_for_input(input_bytes: bytes) -> list[tuple[int, bytes, bytes, bytes]]:
    records = []
    position = 0
    while position < len(input_bytes):
        previous_position = position
        window_end = min(len(input_bytes), position + 1024)
        for index in range(position, window_end):
            if input_bytes[index] != 10:
                continue
            raw = input_bytes[position:index]
            if raw.startswith(b"WPS"):
                key = value = b""
            elif b"=" in raw:
                key, value = raw.split(b"=", 1)
            else:
                key = value = b""
            records.append((position, raw, key, value))
            position = index + 1
            if raw.startswith(b"WPS"):
                return records
        if position == previous_position:
            break
    return records


def make_java_stubs(base: pathlib.Path) -> list[pathlib.Path]:
    theme = (ROOT / "TMessagesProj/src/main/java/org/telegram/ui/ActionBar/Theme.java").read_text(encoding="utf-8")
    parse_link = theme[theme.index("public String setWallpaperLink("):theme.index("public boolean createBackground(File file,")]
    parse_color = theme[theme.index("public static int parseThemeColor("):theme.index("public static SparseIntArray getThemeFileValues(File file, String assetName, String[] wallpaperLink, boolean")]
    sources = {
        "android/util/SparseIntArray.java": """package android.util; public final class SparseIntArray {
            private final java.util.Map<Integer,Integer> values = new java.util.HashMap<>();
            public SparseIntArray(int size) {}
            public void put(int key, int value) { values.put(key, value); }
            public int get(int key) { return get(key, 0); }
            public int get(int key, int fallback) { return values.getOrDefault(key, fallback); }
        }""",
        "android/graphics/Color.java": """package android.graphics; public final class Color {
            public static int parseColor(String s) {
                long value = Long.parseLong(s.substring(1), 16);
                return (int)(s.length() == 7 ? value | 0xff000000L : value);
            }
        }""",
        "android/net/Uri.java": """package android.net; public final class Uri {
            private final java.net.URI uri;
            private Uri(String url) { uri = java.net.URI.create(url); }
            public static Uri parse(String s) { return new Uri(s); }
            public boolean isHierarchical() { return !uri.isOpaque(); }
            public java.util.List<String> getPathSegments() {
                return java.util.Arrays.stream(uri.getPath().split("/")).filter(s -> !s.isEmpty()).collect(java.util.stream.Collectors.toList());
            }
            public String getLastPathSegment() { return getPathSegments().get(getPathSegments().size() - 1); }
            public String getQueryParameter(String key) {
                if (uri.getRawQuery() == null) return null;
                for (String pair : uri.getRawQuery().split("&")) {
                    if (pair.startsWith(key + "=")) return java.net.URLDecoder.decode(
                        pair.substring(key.length() + 1), java.nio.charset.StandardCharsets.UTF_8);
                }
                return null;
            }
        }""",
        "android/text/TextUtils.java": """package android.text; public final class TextUtils {
            public static boolean isEmpty(CharSequence s) { return s == null || s.length() == 0; }
        }""",
        "org/telegram/messenger/Utilities.java": """package org.telegram.messenger; public final class Utilities {
            public static int parseInt(String s) { try { return Integer.parseInt(s.trim()); } catch (Throwable t) { return 0; } }
        }""",
        "org/telegram/ui/ActionBar/ThemeColors.java": """package org.telegram.ui.ActionBar; public final class ThemeColors {
            public static int stringKeyToInt(String s) {
                return java.util.Arrays.asList("", "chat_inBubble", "chat_outBubble", "chat_wallpaper",
                    "chat_wallpaper_gradient_to", "key_chat_wallpaper_gradient_to2", "key_chat_wallpaper_gradient_to3",
                    "chat_wallpaper_gradient_rotation").indexOf(s);
            }
        }""",
        "org/telegram/ui/ActionBar/Theme.java": """package org.telegram.ui.ActionBar;
            import android.net.Uri;
            import android.graphics.Color;
            import org.telegram.messenger.Utilities;
            import android.text.TextUtils;
            import java.util.Locale;
            public final class Theme {
            static class Build { static class VERSION { static int SDK_INT = 36; } static class VERSION_CODES { static int S = 31; } }
            static class MonetHelper { static int getColor(String param, boolean amoled) {
                if (amoled || !"a1_300".equals(param)) throw new AssertionError("Monet reference");
                return 0xff001122;
            } }
            PARSE_COLOR
            static class WallpaperFiles { static java.io.File themePicture(String url) { return new java.io.File("wallpaper.jpg"); } }
            public static int getDefaultColor(int key) { return -key; }
            public static final int key_chat_inBubble=1, key_chat_outBubble=2, key_chat_wallpaper=3,
                key_chat_wallpaper_gradient_to1=4, key_chat_wallpaper_gradient_to2=5, key_chat_wallpaper_gradient_to3=6,
                key_chat_wallpaper_gradient_rotation=7, key_wallpaperFileOffset=8,
                key_chat_inBubbleGradient1=9, key_chat_inBubbleGradient2=10, key_chat_inBubbleGradient3=11,
                key_chat_outBubbleGradient1=12, key_chat_outBubbleGradient2=13, key_chat_outBubbleGradient3=14;
            public static final class ThemeInfo {
                public int previewWallpaperOffset, patternBgColor, patternBgGradientColor1, patternBgGradientColor2,
                    patternBgGradientColor3, patternBgGradientRotation, patternIntensity,
                    previewBackgroundGradientColor1, previewBackgroundGradientColor2, previewBackgroundGradientColor3;
                public String slug, pathToWallpaper;
                public boolean isBlured, isMotion, badWallpaper, previewParsed, themeLoaded;
                public int previewBackgroundGradientRotation, background, incoming, outgoing;
                PARSE_LINK
                public void setPreviewInColor(int c) { incoming = c; }
                public void setPreviewOutColor(int c) { outgoing = c; }
                public void setPreviewBackgroundColor(int c) { background = c; }
            }
        }""".replace("PARSE_LINK", parse_link).replace("PARSE_COLOR", parse_color),
        "Stage8JavaHarness.java": """import java.nio.file.*;
            import java.util.Arrays;
            import me.s0nd3r.rustgram.core.RustFormatsStage8;
            import org.telegram.ui.ActionBar.Theme;
            public final class Stage8JavaHarness {
                private static void checkWallpaperPreview() {
                    Theme.ThemeInfo preview = new Theme.ThemeInfo();
                    String wls = "WLS=https://attheme.org?slug=pattern_1&mode=motion%20blur&intensity=-64" +
                        "&bg_color=112233~445566~778899~aabbcc&rotation=270\\nchat_inBubble=#80443322\\n";
                    if (!RustFormatsStage8.applyPreviewTheme(preview, RustFormatsStage8.parse(wls.getBytes())) ||
                        !preview.themeLoaded || !preview.previewParsed) throw new AssertionError("loaded preview");
                    if (!"pattern_1".equals(preview.slug) || !preview.isMotion || !preview.isBlured ||
                        preview.patternIntensity != -64 || preview.previewBackgroundGradientRotation != 270 ||
                        preview.background != 0xff112233 || preview.previewBackgroundGradientColor1 != 0xff445566 ||
                        preview.previewBackgroundGradientColor2 != 0xff778899 || preview.previewBackgroundGradientColor3 != 0xffaabbcc ||
                        preview.incoming != 0x80443322 || preview.pathToWallpaper != null) throw new AssertionError("pattern WLS");
                    String plain = "chat_wallpaper=#112233\\nchat_wallpaper_gradient_to=#123456\\nchat_wallpaper_gradient_rotation=0\\n";
                    RustFormatsStage8.applyPreviewTheme(preview, RustFormatsStage8.parse(plain.getBytes()));
                    if (preview.slug != null || preview.isMotion || preview.isBlured || preview.patternIntensity != 0 ||
                        preview.previewBackgroundGradientRotation != 0 || preview.previewBackgroundGradientColor1 != 0xff123456 ||
                        preview.previewBackgroundGradientColor2 != 0 || preview.previewBackgroundGradientColor3 != 0 ||
                        preview.incoming != -1 || preview.outgoing != -2) throw new AssertionError("reused theme preview");
                    String monet = "chat_outBubble=a1_300\\nWPS\\n";
                    if (!RustFormatsStage8.applyPreviewTheme(preview, RustFormatsStage8.parse(monet.getBytes())) ||
                        preview.outgoing != 0xff001122 || preview.previewWallpaperOffset != monet.length())
                        throw new AssertionError("Monet and wallpaper offset");
                    if (RustFormatsStage8.applyPreviewTheme(new Theme.ThemeInfo(), RustFormatsStage8.parse("junk=1\\n".getBytes())))
                        throw new AssertionError("accepted unknown theme");
                    if (preview.setWallpaperLink("https://t.me/bg/photo_a?mode=blur") == null || preview.pathToWallpaper == null ||
                        !preview.isBlured || !"photo_a".equals(preview.slug)) throw new AssertionError("photo WLS");
                    if (preview.setWallpaperLink("https://attheme.org?slug=..%2Fphoto") != null || preview.slug != null ||
                        preview.pathToWallpaper != null) throw new AssertionError("invalid wallpaper slug");
                }
                public static void main(String[] args) throws Exception {
                    checkWallpaperPreview();
                    byte[] input = Files.readAllBytes(Paths.get(args[0]));
                    System.out.println(hex(RustFormatsStage8.parseAtthemeJavaProtocol(input)));
                    RustFormatsStage8.AtthemeFile parsed = RustFormatsStage8.parse(Paths.get(args[0]).toFile());
                    System.out.println(parsed.getWallpaperFileOffset());
                    for (RustFormatsStage8.AtthemeLine line : parsed.getLines()) {
                        System.out.println(line.getByteOffset() + "|" + line.getRaw());
                    }
                    byte[] svgInput = new byte[]{0,64,127,(byte)128,(byte)191,(byte)192,(byte)255};
                    System.out.println(hex(RustFormatsStage8.decompressSvgPathJava(svgInput)));
                    if (args.length > 1) {
                        byte[] expected = RustFormatsStage8.parseAtthemeJavaProtocol(input);
                        byte[] nativeProtocol = nativeCall("nativeParseAttheme", input);
                        if (!Arrays.equals(expected, nativeProtocol)) throw new AssertionError("attheme JNI bytes differ");
                        RustFormatsStage8.AtthemeFile nativeParsed = RustFormatsStage8.parse(input);
                        if (nativeParsed.getLines().size() != parsed.getLines().size()) throw new AssertionError("native parse decode differs");
                        if (nativeParsed.getWallpaperFileOffset() != parsed.getWallpaperFileOffset()) throw new AssertionError("wallpaper offset differs");
                        byte[] nativeSvg = RustFormatsStage8.decompressSvgPath(svgInput);
                        if (!Arrays.equals(nativeSvg, RustFormatsStage8.decompressSvgPathJava(svgInput))) throw new AssertionError("SVG JNI bytes differ");
                    } else {
                        if (RustFormatsStage8.decompressSvgPath(svgInput) != null) throw new AssertionError("SVG fallback unavailable");
                    }
                }
                private static byte[] nativeCall(String methodName, byte[] input) throws Exception {
                    java.lang.reflect.Method method = RustFormatsStage8.class.getDeclaredMethod(methodName, byte[].class);
                    method.setAccessible(true);
                    return (byte[]) method.invoke(null, (Object) input);
                }
                private static String hex(byte[] b) {
                    StringBuilder s = new StringBuilder();
                    for (byte x : b) s.append(String.format("%02x", x & 255));
                    return s.toString();
                }
            }""",
    }
    paths = []
    for relative, contents in sources.items():
        path = base / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(contents)
        paths.append(path)
    return paths


def main() -> None:
    rustc = shutil.which("rustc")
    javac = shutil.which("javac")
    java = shutil.which("java")
    if not (rustc and javac and java):
        raise SystemExit("stage8 formats test requires rustc, javac and java")

    full = b"key=1\nWLS=https://example.test/a\nWPS=ignored\nremaining=3\n"
    boundary_lines = [b"padding=" + b"x" * 1015, b"WLS=https://x.test/wp", b"WPS trailing bytes"]
    boundary = b"\n".join(boundary_lines) + b"\nignored=99\n"
    oversized = b"before=1\nWPS" + b"x" * 1030 + b"\nignored=99\n"
    malformed = b"=empty-key\nlonely\ncolor=#GGGGGG\nnumber=not-a-number\nbad=\xff\xfe\nWPS trailing bytes\nignored=99\n"
    cases = {
        "full-theme": (full, records_for_input(full)),
        "boundary-theme": (boundary, records_for_input(boundary)),
        "oversized-marker": (oversized, records_for_input(oversized)),
        "malformed-theme": (malformed, records_for_input(malformed)),
    }

    with tempfile.TemporaryDirectory(prefix="stage8-formats-") as temporary:
        tmp = pathlib.Path(temporary)
        rust_module = tmp / "formats_stage.rs"
        rust_module_contents = RUST_SOURCE.read_text()
        jni_start = rust_module_contents.index('#[cfg(target_os = "android")]')
        tests_start = rust_module_contents.index("#[cfg(test)]", jni_start)
        rust_module.write_text(rust_module_contents[:jni_start] + rust_module_contents[tests_start:])
        rust_wrapper = tmp / "stage8_rust.rs"
        rust_wrapper.write_text(
            f'''#[path = r"{rust_module}"] mod formats_stage;
                fn hex(bytes: &[u8]) -> String {{ bytes.iter().map(|b| format!("{{:02x}}", b)).collect() }}
                fn main() {{
                    let args: Vec<String> = std::env::args().collect();
                    if args[1] == "svg" {{
                        let input: Vec<u8> = args[2].as_bytes().chunks_exact(2)
                            .map(|pair| u8::from_str_radix(std::str::from_utf8(pair).unwrap(), 16).unwrap()).collect();
                        print!("{{}}", hex(&formats_stage::decompress_svg_path(&input).unwrap()));
                    }} else {{
                        let input = std::fs::read(&args[1]).unwrap();
                        print!("{{}}", hex(&formats_stage::parse_attheme(&input).unwrap()));
                    }}
                }}'''
        )
        rust_binary = tmp / "stage8_rust"
        subprocess.run([rustc, "--edition=2021", str(rust_wrapper), "-o", str(rust_binary)], check=True)
        rust_test_wrapper = tmp / "stage8_rust_unit.rs"
        rust_test_wrapper.write_text(f'#[path = r"{rust_module}"] mod formats_stage;\n')
        rust_test_binary = tmp / "stage8_rust_unit"
        subprocess.run([rustc, "--edition=2021", "--test", str(rust_test_wrapper), "-o", str(rust_test_binary)], check=True)
        subprocess.run([str(rust_test_binary)], check=True, stdout=subprocess.DEVNULL)

        jni_source = tmp / "formats_stage_jni.rs"
        jni_source.write_text(
            RUST_SOURCE.read_text().replace(
                '#[cfg(target_os = "android")]\nmod jni_bridge {', "mod jni_bridge {", 1
            )
        )
        build_jni(tmp, jni_source)

        stubs = make_java_stubs(tmp / "java")
        java_classes = tmp / "classes"
        java_classes.mkdir()
        subprocess.run([javac, "-d", str(java_classes), *(str(path) for path in stubs), str(JAVA_SOURCE)], check=True)

        for name, (input_bytes, records) in cases.items():
            input_file = tmp / f"{name}.attheme"
            input_file.write_bytes(input_bytes)
            expected = expected_protocol(records)
            rust_hex = subprocess.check_output([str(rust_binary), str(input_file)], text=True).strip()
            java_lines = subprocess.check_output(
                [java, f"-Djava.library.path={java_classes}", "-cp", str(java_classes), "Stage8JavaHarness", str(input_file)], text=True
            ).splitlines()
            native_lines = subprocess.check_output(
                [java, "-Xcheck:jni", f"-Djava.library.path={tmp}", "-cp", str(java_classes),
                 "Stage8JavaHarness", str(input_file), "--native"],
                text=True,
            ).splitlines()
            assert native_lines == java_lines, f"native file parsing differs: {name}"
            java_protocol = bytes.fromhex(java_lines[0])
            assert bytes.fromhex(rust_hex) == expected, f"Rust protocol golden mismatch: {name}"
            assert java_protocol == expected, f"Java protocol golden mismatch: {name}"

            marker = next((offset + len(raw) + 1 for offset, raw, _, _ in records if raw.startswith(b"WPS")), -1)
            assert int(java_lines[1]) == marker, f"wallpaper marker offset mismatch: {name}"
            line_output = java_lines[2 : 2 + len(records)]
            expected_lines = [f"{offset}|{raw.decode('utf-8', errors='replace')}" for offset, raw, _, _ in records]
            assert line_output == expected_lines, f"Java parsed lines mismatch: {name}"

        svg_input = bytes([0, 64, 127, 128, 191, 192, 255])
        svg_expected = b"M0-0-63,0,63A,z"
        rust_svg = subprocess.check_output([str(rust_binary), "svg", svg_input.hex()], text=True).strip()
        java_svg = bytes.fromhex(java_lines[-1])
        assert bytes.fromhex(rust_svg) == svg_expected, "Rust SVG golden mismatch"
        assert java_svg == svg_expected, "Java SVG golden mismatch"

    print("stage8 formats: Rust unit tests, 4 Java/Rust goldens, real host-JVM JNI, and SVG goldens passed")


if __name__ == "__main__":
    main()
