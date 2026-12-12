package me.s0nd3r.rustgram.presence;

/** Banner positioning without exposing the header background above the media. */
public final class RustBannerLayout {
    private RustBannerLayout() {}

    public static float clampTop(float top, float containerHeight, float mediaHeight) {
        // Tall media must also cover the bottom; wide media keeps its bottom fade.
        return Math.max(Math.min(0f, containerHeight - mediaHeight), Math.min(0f, top));
    }
}
