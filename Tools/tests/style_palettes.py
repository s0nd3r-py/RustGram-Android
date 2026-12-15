#!/usr/bin/env python3
"""Compile the production catalog and check its public roles on a host JDK."""
from pathlib import Path
import subprocess
import tempfile

SOURCE = (Path(__file__).resolve().parents[2] / 'TMessagesProj/src/main/java'
          / 'me/s0nd3r/rustgram/design/StylePalettes.java')
HARNESS = '''
import me.s0nd3r.rustgram.design.StylePalettes;
import me.s0nd3r.rustgram.design.StylePalettes.Roles;
import java.util.*;

class CheckPalettes {
    static final String[] ids = {
        "blue ocean midnight graphite titanium violet lavender sakura rose coral sunset amber jade emerald",
        "blue graphite midnight ocean lavender violet rose coral peach amber emerald mint teal ruby",
        "blue violet lavender rose coral peach amber sand sage mint jade teal ocean monochrome"
    };
    static final String[] prefixes = {"miuix_", "ios_", "material_"};
    static final Set<String> seen = new HashSet<>();
    static final Set<List<Integer>> schemes = new HashSet<>();
    static double minText = 21, minOutline = 21;

    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    static double linear(int value) {
        double c = (value & 255) / 255.0;
        return c <= .04045 ? c / 12.92 : Math.pow((c + .055) / 1.055, 2.4);
    }

    static double luminance(int rgb) {
        return .2126 * linear(rgb >> 16) + .7152 * linear(rgb >> 8) + .0722 * linear(rgb);
    }

    static void contrast(Map<String,Integer> colors, String label, String fg, String bg) {
        double a = luminance(colors.get(fg)), b = luminance(colors.get(bg));
        double ratio = (Math.max(a,b) + .05) / (Math.min(a,b) + .05);
        boolean outline = fg.equals("outline");
        if (outline) minOutline = Math.min(ratio, minOutline);
        else minText = Math.min(ratio, minText);
        check(ratio >= (outline ? 3 : 4.5), label + " " + fg + " on " + bg + " = " + ratio);
    }

    static void verify(Roles r, String label, boolean dark) throws Exception {
        var colors = new TreeMap<String,Integer>();
        for (var field : Roles.class.getFields()) {
            int color = field.getInt(r);
            check((color >>> 24) == 255, label + " transparent " + field.getName());
            colors.put(field.getName(), color);
        }
        check(schemes.add(List.of(r.primary, r.secondary, r.tertiary)), label + " duplicate accents");
        check((luminance(r.background) < luminance(r.onBackground)) == dark, label + " polarity");
        for (String base : List.of("primary", "secondary", "tertiary", "error", "primaryContainer",
                "secondaryContainer", "tertiaryContainer", "errorContainer", "background", "surface",
                "surfaceVariant", "selected", "unread", "incoming", "outgoing")) {
            contrast(colors, label, "on" + Character.toUpperCase(base.charAt(0)) + base.substring(1), base);
        }
        for (String bg : List.of("background", "surface", "container")) {
            for (String fg : List.of("primary", "secondary", "tertiary", "onSurface", "onSurfaceVariant",
                    "error", "outline")) contrast(colors, label, fg, bg);
        }
        check(colors.containsKey("outlineVariant"), label + " missing divider");
    }

    public static void main(String[] args) throws Exception {
        for (int style = 1; style <= 3; style++) {
            var list = StylePalettes.forStyle(style);
            check(list.size() == 14, "style " + style);
            check(StylePalettes.find(style, null) == null && StylePalettes.find(style, "unknown") == null,
                    "invalid id");
            for (String key : ids[style - 1].split(" ")) {
                String id = prefixes[style - 1] + key;
                var preset = StylePalettes.find(style, id);
                check(list.contains(preset) && preset.style == style && preset.id.equals(id) && seen.add(id), id);
                check(!preset.name.isBlank() && !preset.ruName.isBlank(), id + " missing label");
                check(StylePalettes.find(style % 3 + 1, id) == null, id + " wrong style");
                verify(preset.colors(false), id + " light", false);
                verify(preset.colors(true), id + " dark", true);
            }
        }
        for (int style : new int[]{-1, 0, 4}) {
            check(StylePalettes.forStyle(style) == null && StylePalettes.find(style, "ios_blue") == null,
                    "unknown style " + style);
        }
        System.out.printf(Locale.ROOT, "%d presets, %d schemes. Minimum contrast: text %.3f, outline %.3f%n",
                seen.size(), schemes.size(), minText, minOutline);
    }
}
'''

with tempfile.TemporaryDirectory() as temp:
    harness = Path(temp) / 'CheckPalettes.java'
    harness.write_text(HARNESS, encoding='utf-8')
    subprocess.run(['javac', '--release', '17', '-encoding', 'UTF-8', '-d', temp, SOURCE, harness], check=True)
    subprocess.run(['java', '-cp', temp, 'CheckPalettes'], check=True)
