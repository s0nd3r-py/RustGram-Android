#!/usr/bin/env python3
"""Offline palette regression. Requires only Python 3 and a JDK."""

import subprocess
import tempfile
from pathlib import Path


DESIGN = Path(__file__).resolve().parents[2] / 'TMessagesProj/src/main/java/me/s0nd3r/rustgram/design'

PROBE = r'''
import java.io.*;
import java.lang.reflect.Field;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import me.s0nd3r.rustgram.design.StylePalettes;
import me.s0nd3r.rustgram.design.StylePalettes.Preset;
import me.s0nd3r.rustgram.design.StylePalettes.Roles;
import static me.s0nd3r.rustgram.design.MaterialTones.color;

public class ToneProbe {
    static String digest(ByteArrayOutputStream bytes) throws Exception {
        StringBuilder hex = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())) {
            hex.append(String.format("%02x", b & 255));
        }
        return hex.toString();
    }

    // Frozen from c38561ec in catalog order, light before dark. Sort by field
    // name because reflection order can differ between JDKs.
    static void baseline() throws Exception {
        Field[] fields = Roles.class.getFields();
        Arrays.sort(fields, Comparator.comparing(Field::getName));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        int count = 0;
        for (int style : new int[]{1, 2}) {
            for (Preset p : StylePalettes.forStyle(style)) {
                out.writeInt(p.style);
                out.writeUTF(p.id);
                out.writeUTF(p.name);
                out.writeUTF(p.ruName);
                for (boolean dark : new boolean[]{false, true}) {
                    Roles roles = p.colors(dark);
                    for (Field field : fields) {
                        out.writeUTF(field.getName());
                        out.writeInt(field.getInt(roles));
                    }
                    count++;
                }
            }
        }
        String hash = digest(bytes);
        assert count == 56 : count;
        assert hash.equals("1ab8fef49be9a7a807be8dc0d0575b6bdc1e2e01ee34ff39867aa87496809a1c") : hash;
        System.out.println(count + " non-Material schemes match polished baseline, SHA-256 " + hash);
    }

    static double linear(int channel) {
        double c = (channel & 255) / 255.0;
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    static double luminance(int argb) {
        return 0.2126 * linear(argb >> 16) + 0.7152 * linear(argb >> 8) + 0.0722 * linear(argb);
    }

    static double minContrast = Double.POSITIVE_INFINITY;

    static void contrast(String label, int ink, int fill) {
        double a = luminance(ink), b = luminance(fill);
        double ratio = (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
        assert ratio >= 4.5 : label + " contrast " + ratio;
        minContrast = Math.min(minContrast, ratio);
    }

    static void checkRoles(Preset p, boolean dark) {
        String id = p.id;
        Roles r = p.colors(dark);
        String label = id + (dark ? " dark" : " light");
        int[] actual = {
            r.primary, r.onPrimary, r.primaryContainer, r.onPrimaryContainer,
            r.secondary, r.onSecondary, r.secondaryContainer, r.onSecondaryContainer,
            r.tertiary, r.onTertiary, r.tertiaryContainer, r.onTertiaryContainer,
            r.error, r.onError, r.errorContainer, r.onErrorContainer
        };
        int[] stops = dark ? new int[]{80,20,30,90} : new int[]{40,100,90,10};
        int[] mono = dark ? new int[]{100,10,85,0, 80,10,30,90, 90,10,60,0}
                          : new int[]{0,90,25,100, 40,100,88,10, 25,90,49,100};
        for (int i = 0; i < actual.length; i++) {
            int tone = id.equals("material_monochrome") && i < 12 ? mono[i] : stops[i % 4];
            assert actual[i] == color(id, i < 12 ? i / 4 : 5, tone) : label + " accent " + i;
        }
        assert r.surface == color(id, 3, dark ? 6 : 98) && r.background == r.surface : label;
        assert r.onSurface == color(id, 3, dark ? 90 : 10) && r.onBackground == r.onSurface : label;
        assert r.container == color(id, 3, dark ? 12 : 94) : label;
        assert r.surfaceVariant == color(id, 4, dark ? 30 : 90) : label;
        assert r.onSurfaceVariant == color(id, 4, dark ? 80 : 30) : label;
        assert r.outline == color(id, 4, dark ? 60 : 50) : label;
        assert r.outlineVariant == color(id, 4, dark ? 30 : 80) : label;
        assert r.incoming == color(id, 3, dark ? 17 : 100) && r.onIncoming == r.onSurface : label;
        assert r.outgoing == r.primaryContainer && r.onOutgoing == r.onPrimaryContainer : label;
        assert r.selected == r.secondaryContainer && r.onSelected == r.onSecondaryContainer : label;
        assert r.unread == r.primary && r.onUnread == r.onPrimary : label;

        int inverse = color(id, 3, dark ? 90 : 20);
        contrast(label + " inverseOnSurface", color(id, 3, dark ? 20 : 95), inverse);
        contrast(label + " inversePrimary", color(id, 0, dark ? 40 : 80), inverse);
    }

    static void invalid(String id, int group, int tone) {
        try {
            color(id, group, tone);
            throw new AssertionError("Accepted " + id + "/" + group + "/" + tone);
        } catch (IllegalArgumentException expected) {}
    }

    public static void main(String[] args) throws Exception {
        baseline();
        String[] names = "blue violet lavender rose coral peach amber sand sage mint jade teal ocean monochrome".split(" ");
        assert StylePalettes.forStyle(3).size() == names.length;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        for (String name : names) {
            String id = "material_" + name;
            Preset p = StylePalettes.find(3, id);
            assert p != null && p.style == 3 && p.id.equals(id) : id;
            for (int g = 0; g < 6; g++) {
                String label = id + " group " + g;
                assert color(id, g, 0) == 0xff000000 && color(id, g, 100) == 0xffffffff : label;
                double previous = -1;
                for (int tone = 0; tone <= 100; tone++) {
                    int c = color(id, g, tone);
                    out.writeInt(c);
                    double y = luminance(c);
                    double lstar = y <= 216.0 / 24389 ? y * 24389 / 27 : 116 * Math.cbrt(y) - 16;
                    assert (c >>> 24) == 255 && y > previous : label + " tone " + tone;
                    assert Math.abs(lstar - tone) < 0.5 : label + " tone " + tone + " L* " + lstar;
                    previous = y;
                }
                if (g < 3) {
                    for (int fill : new int[]{90, 80}) {
                        for (int ink : new int[]{10, 30}) {
                            contrast(label + " fixed " + ink + "/" + fill, color(id,g,ink), color(id,g,fill));
                        }
                    }
                }
            }
            checkRoles(p, false);
            checkRoles(p, true);
        }
        // MCU 0.3.0 TonalPalette.fromHueAndChroma with Tools/material_tones.mjs
        // seeds, big-endian ARGB in name/group/tone order including shared error.
        String hash = digest(bytes);
        assert hash.equals("5764a0dcd85464b7a4f1dde783ec99c008123bb274fd55eba65463ac13e5f9fd") : hash;
        invalid(null, 0, 40);
        invalid("unknown", 5, 40);
        invalid("material_blue", -1, 40);
        invalid("material_blue", 6, 40);
        invalid("material_blue", 0, -1);
        invalid("material_blue", 0, 101);
        System.out.println(bytes.size()/4 + " HCT colors match MCU 0.3.0, SHA-256 " + hash);
        System.out.println("Minimum fixed/inverse contrast " + minContrast);
    }
}
'''


def main():
    with tempfile.TemporaryDirectory() as tmp:
        probe = Path(tmp) / 'ToneProbe.java'
        probe.write_text(PROBE, encoding='utf-8')
        subprocess.run(['javac', '-encoding', 'UTF-8', '-d', tmp, DESIGN / 'StylePalettes.java',
                        DESIGN / 'MaterialTones.java', probe], check=True)
        subprocess.run(['java', '-ea', '-cp', tmp, 'ToneProbe'], check=True)


if __name__ == '__main__':
    main()
