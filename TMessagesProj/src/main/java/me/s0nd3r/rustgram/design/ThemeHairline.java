package me.s0nd3r.rustgram.design;

/** One physical pixel only when a surface and its actual backdrop are close in luminance. */
public final class ThemeHairline {
    private static final float[] LINEAR = new float[256];
    static {
        for (int i = 0; i < LINEAR.length; i++) {
            double value = i / 255.0;
            LINEAR[i] = (float) (value <= .04045 ? value / 12.92 : Math.pow((value + .055) / 1.055, 2.4));
        }
    }

    private ThemeHairline() {}

    private static float luminance(int color) {
        return .2126f * LINEAR[color >>> 16 & 255] + .7152f * LINEAR[color >>> 8 & 255] + .0722f * LINEAR[color & 255];
    }

    private static int compositeChannel(int source, int background, int alpha) {
        return ((source & 255) * alpha + (background & 255) * (255 - alpha) + 127) / 255;
    }

    public static int between(int surface, int background) {
        int alpha = surface >>> 24;
        if (alpha < 48 || (background >>> 24) < 48) return 0;
        if (alpha < 255) {
            surface = compositeChannel(surface >> 16, background >> 16, alpha) << 16
                    | compositeChannel(surface >> 8, background >> 8, alpha) << 8
                    | compositeChannel(surface, background, alpha);
        }
        float fg = luminance(surface) + .05f;
        float bg = luminance(background) + .05f;
        if (Math.max(fg, bg) >= Math.min(fg, bg) * 1.25f) return 0;
        return bg < .42f ? 0x1effffff : 0x15000000;
    }

    /** A bubble may touch any stop of a motion wallpaper. Zero is an absent stop. */
    public static int onWallpaper(int surface, int base, int first, int second, int third) {
        int color = between(surface, base);
        if (color == 0 && first != 0) color = between(surface, first);
        if (color == 0 && second != 0) color = between(surface, second);
        if (color == 0 && third != 0) color = between(surface, third);
        return color;
    }
}
