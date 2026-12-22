package me.s0nd3r.rustgram.core;

import android.graphics.Color;
import android.net.Uri;
import android.text.TextUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.Utilities;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.ThemeColors;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.RandomAccessFile;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Stage 8 byte-oriented format bridge. Java is the compatibility fallback;
 * Rust receives one complete attheme header per call when its JNI symbol is
 * available. Android-specific key/color and Monet resolution stays in Java.
 */
public final class RustFormatsStage8 {
    private static final int READ_WINDOW = 1024;
    private static final boolean NATIVE_AVAILABLE = loadNative();

    private RustFormatsStage8() {
    }

    private static boolean loadNative() {
        try {
            System.loadLibrary("rustgram_core");
            return true;
        } catch (LinkageError | SecurityException unavailable) {
            return false;
        }
    }

    public static final class AtthemeLine {
        private final int byteOffset;
        private final int rawByteLength;
        private final String raw;
        private final String key;
        private final String value;

        private AtthemeLine(int byteOffset, int rawByteLength, byte[] raw, byte[] key, byte[] value) {
            this.byteOffset = byteOffset;
            this.rawByteLength = rawByteLength;
            this.raw = new String(raw, StandardCharsets.UTF_8);
            this.key = new String(key, StandardCharsets.UTF_8);
            this.value = new String(value, StandardCharsets.UTF_8);
        }

        public int getByteOffset() {
            return byteOffset;
        }

        public String getRaw() {
            return raw;
        }

        public String getKey() {
            return key;
        }

        public String getValue() {
            return value;
        }

        public boolean hasAssignment() {
            return !key.isEmpty() || raw.indexOf('=') >= 0;
        }

        public boolean isWallpaperLink() {
            return raw.startsWith("WLS=");
        }

        public boolean isWallpaperMarker() {
            return raw.startsWith("WPS");
        }

        private int wallpaperOffset() {
            return byteOffset + rawByteLength + 1;
        }
    }

    public static final class AtthemeFile {
        private final List<AtthemeLine> lines;
        private final int wallpaperFileOffset;

        private AtthemeFile(List<AtthemeLine> lines) {
            this.lines = Collections.unmodifiableList(lines);
            int offset = -1;
            for (AtthemeLine line : lines) {
                if (line.isWallpaperMarker()) {
                    offset = line.wallpaperOffset();
                    break;
                }
            }
            wallpaperFileOffset = offset;
        }

        public List<AtthemeLine> getLines() {
            return lines;
        }

        public int getWallpaperFileOffset() {
            return wallpaperFileOffset;
        }
    }

    public static AtthemeFile parse(File file) throws IOException {
        return parse(readAtthemeHeader(file));
    }

    public static AtthemeFile parse(byte[] input) {
        if (input == null) {
            input = new byte[0];
        }
        if (NATIVE_AVAILABLE) {
            try {
                byte[] nativeResult = nativeParseAttheme(input);
                AtthemeFile decoded = decodeAtthemeProtocol(nativeResult);
                if (decoded != null) {
                    return decoded;
                }
            } catch (LinkageError ignored) {
                // Native code is optional until its stage module is wired in.
            }
        }
        return decodeAtthemeProtocol(parseAtthemeJavaProtocol(input));
    }

    /** Apply the Android-owned wallpaper URI and preview-color semantics. */
    public static void applyPreviewTheme(Theme.ThemeInfo themeInfo, AtthemeFile parsed) {
        if (themeInfo == null || parsed == null) {
            return;
        }
        if (parsed.getWallpaperFileOffset() >= 0) {
            themeInfo.previewWallpaperOffset = parsed.getWallpaperFileOffset();
        }
        for (AtthemeLine line : parsed.getLines()) {
            if (line.isWallpaperLink()) {
                String wallpaperLink = line.getValue();
                Uri uri = Uri.parse(wallpaperLink);
                themeInfo.slug = uri.getQueryParameter("slug");
                themeInfo.pathToWallpaper = new File(ApplicationLoader.getFilesDirFixed(), Utilities.MD5(wallpaperLink) + ".wp").getAbsolutePath();

                String mode = uri.getQueryParameter("mode");
                if (mode != null) {
                    String[] modes = mode.toLowerCase().split(" ");
                    for (String item : modes) {
                        if ("blur".equals(item)) {
                            themeInfo.isBlured = true;
                        } else if ("motion".equals(item)) {
                            themeInfo.isMotion = true;
                        }
                    }
                }
                String intensity = uri.getQueryParameter("intensity");
                String pattern = uri.getQueryParameter("pattern");
                if (!TextUtils.isEmpty(intensity) || !TextUtils.isEmpty(pattern)) {
                    try {
                        String bgColor = uri.getQueryParameter("bg_color");
                        if (!TextUtils.isEmpty(bgColor)) {
                            themeInfo.patternBgColor = Integer.parseInt(bgColor.substring(0, 6), 16) | 0xff000000;
                            if (bgColor.length() >= 13 && AndroidUtilities.isValidWallChar(bgColor.charAt(6))) {
                                themeInfo.patternBgGradientColor1 = Integer.parseInt(bgColor.substring(7, 13), 16) | 0xff000000;
                            }
                            if (bgColor.length() >= 20 && AndroidUtilities.isValidWallChar(bgColor.charAt(13))) {
                                themeInfo.patternBgGradientColor2 = Integer.parseInt(bgColor.substring(14, 20), 16) | 0xff000000;
                            }
                            if (bgColor.length() == 27 && AndroidUtilities.isValidWallChar(bgColor.charAt(20))) {
                                themeInfo.patternBgGradientColor3 = Integer.parseInt(bgColor.substring(21), 16) | 0xff000000;
                            }
                        }
                    } catch (Exception ignored) {
                    }
                    try {
                        String rotation = uri.getQueryParameter("rotation");
                        if (!TextUtils.isEmpty(rotation)) {
                            themeInfo.patternBgGradientRotation = Utilities.parseInt(rotation);
                        }
                    } catch (Exception ignored) {
                    }
                    if (!TextUtils.isEmpty(intensity)) {
                        themeInfo.patternIntensity = Utilities.parseInt(intensity);
                    }
                    if (themeInfo.patternIntensity == 0) {
                        themeInfo.patternIntensity = 50;
                    }
                }
            } else if (!line.isWallpaperMarker() && line.hasAssignment()) {
                int key = ThemeColors.stringKeyToInt(line.getKey());
                if (key == Theme.key_chat_inBubble || key == Theme.key_chat_outBubble || key == Theme.key_chat_wallpaper
                        || key == Theme.key_chat_wallpaper_gradient_to1 || key == Theme.key_chat_wallpaper_gradient_to2
                        || key == Theme.key_chat_wallpaper_gradient_to3) {
                    String param = line.getValue();
                    int value;
                    if (param.length() > 0 && param.charAt(0) == '#') {
                        try {
                            value = Color.parseColor(param);
                        } catch (Exception ignored) {
                            value = Utilities.parseInt(param);
                        }
                    } else {
                        value = Utilities.parseInt(param);
                    }
                    if (key == Theme.key_chat_inBubble) {
                        themeInfo.setPreviewInColor(value);
                    } else if (key == Theme.key_chat_outBubble) {
                        themeInfo.setPreviewOutColor(value);
                    } else if (key == Theme.key_chat_wallpaper) {
                        themeInfo.setPreviewBackgroundColor(value);
                    } else if (key == Theme.key_chat_wallpaper_gradient_to1) {
                        themeInfo.previewBackgroundGradientColor1 = value;
                    } else if (key == Theme.key_chat_wallpaper_gradient_to2) {
                        themeInfo.previewBackgroundGradientColor2 = value;
                    } else if (key == Theme.key_chat_wallpaper_gradient_to3) {
                        themeInfo.previewBackgroundGradientColor3 = value;
                    }
                }
            }
        }
    }

    /** Exact Java reference implementation used by fallback and differential tests. */
    public static byte[] parseAtthemeJavaProtocol(byte[] input) {
        if (input == null) {
            input = new byte[0];
        }
        List<byte[][]> records = new ArrayList<>();
        List<Integer> offsets = new ArrayList<>();
        int windowStart = 0;
        while (windowStart < input.length) {
            int windowEnd = Math.min(input.length, windowStart + READ_WINDOW);
            int currentPosition = windowStart;
            boolean finished = false;
            for (int i = windowStart; i < windowEnd; i++) {
                if (input[i] != '\n') {
                    continue;
                }
                byte[] raw = copyOfRange(input, currentPosition, i);
                byte[] key = new byte[0];
                byte[] value = new byte[0];
                if (!startsWith(raw, "WPS")) {
                    int equals = indexOf(raw, (byte) '=');
                    if (equals >= 0) {
                        key = copyOfRange(raw, 0, equals);
                        value = copyOfRange(raw, equals + 1, raw.length);
                    }
                }
                offsets.add(currentPosition);
                records.add(new byte[][]{raw, key, value});
                currentPosition = i + 1;
                if (startsWith(raw, "WPS")) {
                    finished = true;
                    break;
                }
            }
            if (currentPosition == windowStart) {
                break;
            }
            windowStart = currentPosition;
            if (finished) {
                break;
            }
        }

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        writeInt(output, records.size());
        for (int i = 0; i < records.size(); i++) {
            byte[][] record = records.get(i);
            writeInt(output, offsets.get(i));
            writeInt(output, record[0].length);
            writeInt(output, record[1].length);
            writeInt(output, record[2].length);
            output.write(record[0], 0, record[0].length);
            output.write(record[1], 0, record[1].length);
            output.write(record[2], 0, record[2].length);
        }
        return output.toByteArray();
    }

    /** Optional Rust SVG byte decoder. Null signals unavailable/invalid native output. */
    public static byte[] decompressSvgPath(byte[] input) {
        if (input == null) {
            return null;
        }
        if (NATIVE_AVAILABLE) {
            try {
                byte[] output = nativeDecompressSvgPath(input);
                if (isValidSvgPathBytes(output)) {
                    return output;
                }
            } catch (LinkageError ignored) {
                // Leave path construction and the compatibility decoder on Android.
            }
        }
        return null;
    }

    public static byte[] decompressSvgPathJava(byte[] input) {
        if (input == null) {
            return new byte[0];
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream(input.length * 2 + 2);
        output.write('M');
        byte[] decode = "AACAAAAHAAALMAAAQASTAVAAAZaacaaaahaaalmaaaqastava.az0123456789-,".getBytes(StandardCharsets.US_ASCII);
        for (byte item : input) {
            int num = item & 0xff;
            if (num >= 192) {
                int index = num - 192;
                if (index >= decode.length) {
                    return new byte[0];
                }
                output.write(decode[index]);
            } else {
                if (num >= 128) {
                    output.write(',');
                } else if (num >= 64) {
                    output.write('-');
                }
                byte[] digits = Integer.toString(num & 63).getBytes(StandardCharsets.US_ASCII);
                output.write(digits, 0, digits.length);
            }
        }
        output.write('z');
        return output.toByteArray();
    }

    private static byte[] readAtthemeHeader(File file) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] chunk = new byte[READ_WINDOW];
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            while (true) {
                long previousPosition = input.getFilePointer();
                int read = input.read(chunk);
                if (read <= 0) {
                    break;
                }
                long currentPosition = previousPosition;
                int start = 0;
                boolean finished = false;
                for (int i = 0; i < read; i++) {
                    if (chunk[i] == '\n') {
                        int lineLength = i - start;
                        output.write(chunk, start, i - start + 1);
                        currentPosition += i - start + 1;
                        boolean wallpaperMarker = lineLength >= 3
                                && chunk[start] == 'W'
                                && chunk[start + 1] == 'P'
                                && chunk[start + 2] == 'S';
                        start += i - start + 1;
                        if (wallpaperMarker) {
                            finished = true;
                            break;
                        }
                    }
                }
                if (finished || previousPosition == currentPosition) {
                    break;
                }
                input.seek(currentPosition);
            }
        }
        return output.toByteArray();
    }

    private static AtthemeFile decodeAtthemeProtocol(byte[] encoded) {
        if (encoded == null || encoded.length < 4) {
            return null;
        }
        int count = readInt(encoded, 0);
        if (count < 0 || count > (encoded.length - 4) / 16) {
            return null;
        }
        ArrayList<AtthemeLine> lines = new ArrayList<>(count);
        int cursor = 4;
        for (int i = 0; i < count; i++) {
            if (cursor > encoded.length - 16) {
                return null;
            }
            int offset = readInt(encoded, cursor);
            int rawLength = readInt(encoded, cursor + 4);
            int keyLength = readInt(encoded, cursor + 8);
            int valueLength = readInt(encoded, cursor + 12);
            cursor += 16;
            if (offset < 0 || rawLength < 0 || keyLength < 0 || valueLength < 0
                    || keyLength > rawLength || valueLength > rawLength
                    || rawLength > encoded.length - cursor
                    || keyLength > encoded.length - cursor - rawLength
                    || valueLength > encoded.length - cursor - rawLength - keyLength) {
                return null;
            }
            byte[] raw = copyOfRange(encoded, cursor, cursor + rawLength);
            cursor += rawLength;
            byte[] key = copyOfRange(encoded, cursor, cursor + keyLength);
            cursor += keyLength;
            byte[] value = copyOfRange(encoded, cursor, cursor + valueLength);
            cursor += valueLength;
            lines.add(new AtthemeLine(offset, rawLength, raw, key, value));
        }
        return cursor == encoded.length ? new AtthemeFile(lines) : null;
    }

    private static boolean isValidSvgPathBytes(byte[] bytes) {
        if (bytes == null || bytes.length < 2 || bytes[0] != 'M' || bytes[bytes.length - 1] != 'z') {
            return false;
        }
        for (byte item : bytes) {
            if ((item & 0xff) > 0x7f) {
                return false;
            }
        }
        return true;
    }

    private static byte[] copyOfRange(byte[] bytes, int start, int end) {
        byte[] copy = new byte[end - start];
        System.arraycopy(bytes, start, copy, 0, copy.length);
        return copy;
    }

    private static int indexOf(byte[] bytes, byte sought) {
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] == sought) {
                return i;
            }
        }
        return -1;
    }

    private static boolean startsWith(byte[] bytes, String prefix) {
        if (bytes.length < prefix.length()) {
            return false;
        }
        for (int i = 0; i < prefix.length(); i++) {
            if (bytes[i] != (byte) prefix.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static void writeInt(ByteArrayOutputStream output, int value) {
        output.write(value & 0xff);
        output.write((value >>> 8) & 0xff);
        output.write((value >>> 16) & 0xff);
        output.write((value >>> 24) & 0xff);
    }

    private static int readInt(byte[] bytes, int offset) {
        return (bytes[offset] & 0xff)
                | ((bytes[offset + 1] & 0xff) << 8)
                | ((bytes[offset + 2] & 0xff) << 16)
                | ((bytes[offset + 3] & 0xff) << 24);
    }

    private static native byte[] nativeParseAttheme(byte[] input);

    private static native byte[] nativeDecompressSvgPath(byte[] input);
}
