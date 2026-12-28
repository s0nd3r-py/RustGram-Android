package me.s0nd3r.rustgram.core;

import android.graphics.Bitmap;

import java.nio.ByteBuffer;

public final class RustNativeBridge {

    private RustNativeBridge() {
    }

    public static native boolean nativeStackBlurBitmap(Bitmap bitmap, int radius);

    public static native int nativeAverageBitmapColor(Bitmap bitmap, int left, int top, int right, int bottom);

    public static native boolean nativeAesIgeDirect(ByteBuffer buffer, byte[] key, byte[] iv, boolean encrypt, boolean changeIv, int offset, int length);

    public static native boolean nativeAesCbcDirect(ByteBuffer buffer, byte[] key, byte[] iv, int offset, int length, boolean encrypt);

    public static native boolean nativeAesCtrDirect(ByteBuffer buffer, byte[] key, byte[] iv, int offset, int length);

    public static native byte[] nativeSha256Direct(byte[] prefix, int prefixOffset, int prefixLen, ByteBuffer buffer, int bufOffset, int bufLimit);

    public static native byte[] nativeEncodeWaveform(byte[] pcm);

    /** Buffers start at byte 0; state contains gainA, gainB, energyA, energyB. */
    public static native int nativeMixStereoPcm16Direct(
            ByteBuffer input, ByteBuffer output, int frames,
            float sampleRate, int profile, float[] state
    );

    public static native boolean nativeStepSpoilerParticles(
            ByteBuffer particlesBuf,
            int[] stateArr,
            int maxParticles,
            float dtMs,
            float[] rectParams,
            float bitmapSize,
            float[] halfStrokes,
            ByteBuffer outPointsBuf,
            int[] outCounts,
            int bucketCapFloats
    );

    public static native boolean nativeSolveBubbleMetrics(
            int maxBubbleWidth,
            int contentWidth,
            int lastLineWidth,
            int timeWidth,
            int minWidth,
            int hPad,
            boolean singleLineAllowed,
            int extraLineHeight,
            int[] outMetrics
    );

    public static native long nativePetCreate(int seed);

    public static native void nativePetDestroy(long handle);

    public static native void nativePetTap(long handle);

    public static native void nativePetReset(long handle);

    public static native void nativePetDragStart(long handle, float x, float y);

    public static native void nativePetDragStartTarget(long handle, boolean targetCompanion, float x, float y);

    public static native void nativePetDragMove(long handle, float x, float y);

    public static native void nativePetDragEnd(long handle, float vx, float vy);

    public static native void nativePetDragMoveTarget(long handle, boolean targetCompanion, float x, float y);

    public static native void nativePetDragEndTarget(long handle, boolean targetCompanion, float vx, float vy);

    public static native void nativePetNotifyEvent(long handle, int eventKind);

    public static native void nativePetTapCompanion(long handle);

    public static native void nativePetSetTyping(long handle, boolean typing);

    public static native void nativePetSetCompanion(
            long handle,
            boolean active,
            boolean companionTyping,
            long pairSeed,
            boolean isLowerId,
            double serverTimeSec
    );

    public static native void nativePetApplyRemotePacket(long handle, String packetJson);

    public static native void nativePetApplyRemoteBinary(long handle, byte[] frameBytes);

    public static native String nativePetBuildGrabJson(boolean targetPeer, float px, float py, float vw, float topInset, float floorY);

    public static native String nativePetBuildThrowJson(boolean targetPeer, float px, float py, float vx, float vy, float vw, float topInset, float floorY);

    public static native byte[] nativePetBuildGrabBinary(boolean targetPeer, float px, float py, float vw, float topInset, float floorY);

    public static native byte[] nativePetBuildThrowBinary(boolean targetPeer, float px, float py, float vx, float vy, float vw, float topInset, float floorY);

    public static native byte[] nativePetBuildTapBinary();

    public static native String nativePresenceBuildWsUrl(String baseUrl, long uidA, long uidB, String token);

    public static native String nativePresenceRegisterSession(String baseUrl, long userId, String cachedToken);

    public static native void nativePresenceInvalidateSession(String origin, long uid, String staleToken);

    public static native long nativePresenceHealthCheck(String baseUrl);

    public static native boolean nativeBannerSyncIfChanged(String baseUrl, long userId, String token, String bannerJson);

    public static native String nativeBannerUploadImage(String baseUrl, long userId, String token, String grad1, String grad2, byte[] imageBytes);

    public static native byte[] nativeBannerFetchImage(String baseUrl, long userId, String version);

    public static native boolean nativePresenceSyncDedup(String baseUrl, long userId, String token, String dedupKey, String presenceJson);

    public static native String nativeProfileFetchCached(String baseUrl, long userId, boolean forceRefresh);

    public static native String nativePresenceFetchBatch(String baseUrl, String userIdsJson);

    public static native String nativeExtractBannerGradient(Bitmap bitmap);

    public static native boolean nativeResizeBannerRgba(Bitmap srcBitmap, Bitmap dstBitmap);

    public static native int nativePetStep(
            long handle,
            float dtSec,
            float scrollDy,
            ByteBuffer bubblesBuf,
            ByteBuffer bubbleIdsBuf,
            int bubbleCount,
            float viewportW,
            float viewportH,
            float topInset,
            float bottomInset,
            float pixelSize,
            int paletteMode,
            int accentArgb,
            ByteBuffer outRectsBuf,
            ByteBuffer outColorsBuf,
            ByteBuffer outMetaBuf
    );

    public static native void nativePetSetRenderMask(long handle, boolean drawPrimary, boolean drawCompanion);
}
