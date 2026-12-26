"""Run production WebM conversion and native draining against deterministic, failing codecs."""
from pathlib import Path
from subprocess import run
from tempfile import TemporaryDirectory

PROJECT = Path(__file__).resolve().parents[2] / 'TMessagesProj'
MESSENGER = PROJECT / 'src/main/java/org/telegram/messenger'
ENCODER = (MESSENGER / 'video/WebmEncoder.java').read_text(encoding='utf-8')
NATIVE = (PROJECT / 'jni/webm_encoder.c').read_text(encoding='utf-8')

java = r'''
import java.nio.ByteBuffer;

class WebmTest {
    static int creates, writes, closes, commits, bitmaps, drawers, delivered, updates, bitrate;
    static boolean cancel;
    static String fault;
    static class FileLog { static void e(Exception e) { assert fault.equals("draw"); } }
    static class Cache {
        String getAbsolutePath() { return "sticker.webm"; }
        long length() {
            assert closes == creates;
            if (fault.equals("empty")) return 0;
            return fault.equals("retry") && creates == 1 ? 500000 : 12345;
        }
    }
    static class Listener {
        boolean checkConversionCanceled() { return cancel; }
        void didWriteData(long size, float progress) {
            if (size == 0) {
                assert progress > 0 && progress < 1;
                updates++;
                if (fault.equals("cancel")) cancel = true;
            } else {
                assert closes == creates && size == 12345 && progress == 1;
                delivered++;
            }
        }
    }
    static class MediaCodecVideoConvertor {
        static class ConvertVideoParams {
            int resultWidth = 4, resultHeight = 3, framerate = 3, bitrate = 500000;
            long duration = 1000;
            Cache cacheFile = new Cache();
            Listener callback = new Listener();
        }
    }
    static class Bitmap {
        enum Config { ARGB_8888 }
        static Bitmap createBitmap(int w, int h, Config c) { bitmaps++; return new Bitmap(); }
        int getRowBytes() { return 20; }
        int getByteCount() { return getRowBytes() * 3; }
        void copyPixelsToBuffer(ByteBuffer b) { b.put(new byte[getByteCount()]); }
        void recycle() { bitmaps--; }
    }
    static class Canvas { Canvas(Bitmap b) {} }
    static class FrameDrawer {
        FrameDrawer(MediaCodecVideoConvertor.ConvertVideoParams p) { drawers++; }
        void draw(Canvas canvas, int frame) {
            if (fault.equals("draw")) throw new IllegalStateException();
        }
        void release() { drawers--; }
    }
    static long createEncoder(String path, int w, int h, int fps, long rate) {
        if (fault.equals("create")) return 0;
        assert closes == creates;
        if (creates != 0) assert rate > 0 && rate < bitrate;
        bitrate = (int) rate;
        return ++creates;
    }
    static boolean writeFrame(long ptr, ByteBuffer pixels, int width, int height, int stride) {
        assert ptr == creates && pixels.isDirect() && pixels.remaining() == 60 && stride == 20;
        writes++;
        if (fault.equals("last") && writes == 3) cancel = true;
        return !fault.equals("write");
    }
    static boolean finishEncoder(long ptr, boolean commit) {
        assert ++closes == ptr;
        if (commit) commits++;
        if (fault.equals("close_cancel")) cancel = true;
        return !fault.equals("finish");
    }
    PRODUCTION
    static void exercise(String problem, int attempts, int frames, int expectedCommits, boolean success) {
        creates = writes = closes = commits = bitmaps = drawers = delivered = updates = 0;
        fault = problem;
        cancel = problem.equals("before");
        MediaCodecVideoConvertor.ConvertVideoParams p = new MediaCodecVideoConvertor.ConvertVideoParams();
        if (problem.equals("duration")) p.duration = 0;
        if (problem.equals("overflow")) p.duration = Long.MAX_VALUE;
        assert convert(p, 1) != success : problem;
        assert creates == attempts && commits == expectedCommits && writes == frames : problem;
        assert closes == creates && bitmaps == 0 && drawers == 0 : problem;
        assert delivered == (success ? 1 : 0) && p.bitrate == 500000 : problem;
        if (success) assert updates == attempts * 2;
    }
    public static void main(String[] args) {
        for (String s : new String[]{"before", "create", "duration", "overflow"}) exercise(s, 0, 0, 0, false);
        exercise("draw", 1, 0, 0, false);
        exercise("write", 1, 1, 0, false);
        exercise("cancel", 1, 1, 0, false);
        exercise("last", 1, 3, 0, false);
        for (String s : new String[]{"finish", "empty", "close_cancel"}) exercise(s, 1, 3, 1, false);
        exercise("ok", 1, 3, 1, true);
        exercise("retry", 2, 6, 2, true);
    }
}
'''

c = r'''
#include <assert.h>
#include <errno.h>
#include <limits.h>
#include <stdint.h>
#include <stdlib.h>

#define JNIEXPORT
#define JNICALL
#define JNI_TRUE 1
#define JNI_FALSE 0
#define LOGE(...)
#define AVERROR(e) (-(e))
#define AVERROR_EOF (-4000)
#define AVIO_FLAG_WRITE 1
#define AVFMT_NOFILE 2
#define AVFMT_GLOBALHEADER 4
#define AV_CODEC_FLAG_GLOBAL_HEADER 8
#define AV_CODEC_ID_VP9 1
#define AVMEDIA_TYPE_VIDEO 2
#define AV_PIX_FMT_YUVA420P 3
#define AV_PIX_FMT_RGBA 4
#define AVCOL_RANGE_MPEG 5
#define AVCOL_PRI_BT709 6
#define AVCOL_SPC_BT709 7

typedef void *jobject;
typedef const char *jstring;
typedef int64_t jlong;
typedef int jint, jboolean;
typedef struct FakeJNI *JNIEnv;
struct FakeJNI {
    const char *(*GetStringUTFChars)(JNIEnv *, jstring, void *);
    void (*ReleaseStringUTFChars)(JNIEnv *, jstring, const char *);
    jlong (*GetDirectBufferCapacity)(JNIEnv *, jobject);
    void *(*GetDirectBufferAddress)(JNIEnv *, jobject);
};
typedef struct { int num, den; } AVRational;
typedef struct { int stream_index; } AVPacket;
typedef struct { int format, width, height; int64_t pts; void *data, *linesize; } AVFrame;
typedef int AVCodec;
typedef struct {
    int width, height, codec_id, codec_type, format, pix_fmt, color_range, color_primaries, colorspace;
    int bit_rate, rc_min_rate, rc_max_rate, flags;
    AVRational time_base, framerate;
} AVCodecContext;
typedef struct { int index; AVRational time_base; AVCodecContext *codecpar; } AVStream;
typedef struct { AVCodecContext *oformat; void *pb; } AVFormatContext;
struct SwsContext { int stub; };

enum { OK, FORMAT, OPEN, FIND, CODEC, STREAM, INIT, SCALE, FRAME, BUFFER, PARAMS, HEADER,
       WRITABLE, SHORT, SEND, RECEIVE, WRITE, FLUSH, LATE, AGAIN, NONE, TRAILER, CLOSE, ABORT };
static int fault, live, paths, flush, packets, unrefs, trailers, capacity;
static AVCodecContext parameters;
static AVStream stream = { .codecpar = &parameters };
static AVCodec codec;
static void *acquire(size_t n) { live++; return calloc(1, n); }
static void drop(void *p) { if (p) { live--; free(p); } }
static const char *get(JNIEnv *env, jstring s, void *unused) { paths++; return s; }
static void release(JNIEnv *env, jstring s, const char *str) { assert(s == str); paths--; }
static jlong size(JNIEnv *env, jobject obj) { return capacity; }
static void *address(JNIEnv *env, jobject obj) { return obj; }
static int avformat_alloc_output_context2(AVFormatContext **p, void *unused, const char *f, const char *s) {
    *p = acquire(sizeof(**p)); (*p)->oformat = &parameters; return fault == FORMAT ? -1 : 0;
}
static int avio_open(void **p, const char *s, int mode) {
    if (fault == OPEN) return -1;
    *p = acquire(1); return 0;
}
static int avio_closep(void **p) { drop(*p); return fault == CLOSE ? -1 : 0; }
static void avformat_free_context(AVFormatContext *p) { drop(p); }
static AVCodec *avcodec_find_encoder(int id) { return fault == FIND ? NULL : &codec; }
static AVCodecContext *avcodec_alloc_context3(AVCodec *c) {
    return fault == CODEC ? NULL : acquire(sizeof(AVCodecContext));
}
static void avcodec_free_context(AVCodecContext **p) { drop(*p); }
static AVStream *avformat_new_stream(AVFormatContext *p, AVCodec *c) { return fault == STREAM ? NULL : &stream; }
static int avcodec_open2(AVCodecContext *ctx, AVCodec *c, void *opts) { return fault == INIT ? -1 : 0; }
#define sws_getContext(...) (fault == SCALE ? NULL : acquire(sizeof(struct SwsContext)))
static void sws_freeContext(struct SwsContext *p) { drop(p); }
static AVFrame *av_frame_alloc(void) { return fault == FRAME ? NULL : acquire(sizeof(AVFrame)); }
static int av_frame_get_buffer(AVFrame *p, int align) { return fault == BUFFER ? -1 : 0; }
static int av_frame_make_writable(AVFrame *p) { return fault == WRITABLE ? -1 : 0; }
static void av_frame_free(AVFrame **p) { drop(*p); }
#define avcodec_parameters_from_context(...) (fault == PARAMS ? -1 : 0)
#define avformat_write_header(...) (fault == HEADER ? -1 : 0)
#define av_init_packet(p) ((void)0)
#define av_packet_rescale_ts(...) ((void)0)
static int sws_scale(struct SwsContext *p, const uint8_t **src, int *stride, int y, int h, void *dst, void *lines) {
    assert(src[0] && !src[3] && stride[0] == 20 && stride[3] == 0);
    return fault == SHORT ? h - 1 : h;
}
static int avcodec_send_frame(AVCodecContext *ctx, AVFrame *frame) {
    flush = !frame;
    return fault == (flush ? FLUSH : SEND) ? -1 : 0;
}
static int avcodec_receive_packet(AVCodecContext *ctx, AVPacket *p) {
    if (fault == RECEIVE) return -1;
    if (fault == AGAIN || (!flush && fault != WRITE)) return AVERROR(EAGAIN);
    if (fault == NONE || packets == 2) return AVERROR_EOF;
    packets++; return 0;
}
static int av_interleaved_write_frame(AVFormatContext *ctx, AVPacket *p) {
    return fault == WRITE || fault == LATE ? -1 : 0;
}
static void av_packet_unref(AVPacket *p) { unrefs++; }
static int av_write_trailer(AVFormatContext *ctx) { trailers++; return fault == TRAILER ? -1 : 0; }

PRODUCTION

#define create Java_org_telegram_messenger_video_WebmEncoder_createEncoder
#define write_frame Java_org_telegram_messenger_video_WebmEncoder_writeFrame
#define finish Java_org_telegram_messenger_video_WebmEncoder_finishEncoder
int main(void) {
    struct FakeJNI methods = { get, release, size, address };
    JNIEnv env = &methods;
    uint8_t pixels[60];
    assert(!create(&env, NULL, "x", INT_MAX, INT_MAX, 1, 1));
    assert(!create(&env, NULL, "x", 4, 3, 0, 1));
    for (fault = OK; fault <= ABORT; fault++) {
        flush = packets = unrefs = trailers = 0;
        jlong handle = create(&env, NULL, "x", 4, 3, 30, 500000);
        assert(!paths);
        if (fault >= FORMAT && fault <= HEADER) {
            assert(!handle && !live);
            continue;
        }
        assert(handle);
        capacity = 59;
        assert(!write_frame(&env, NULL, handle, pixels, 4, 3, 20));
        capacity = sizeof(pixels);
        assert(!write_frame(&env, NULL, handle, pixels, 3, 3, 20));
        assert(!write_frame(&env, NULL, handle, pixels, 4, 3, 15));
        int wrote = write_frame(&env, NULL, handle, pixels, 4, 3, 20);
        assert(wrote == !(fault >= WRITABLE && fault <= WRITE));
        assert(finish(&env, NULL, handle, wrote && fault != ABORT) == (fault == OK));
        assert(!live && unrefs == packets);
        assert(trailers == (fault == OK || fault == TRAILER || fault == CLOSE));
        if (fault == OK) assert(packets == 2);
        if (fault == ABORT) assert(!flush);
    }
}
'''

with TemporaryDirectory() as tmp:
    code = ENCODER[ENCODER.index('public static boolean convert('):ENCODER.index('public static class FrameDrawer')]
    source = Path(tmp) / 'WebmTest.java'
    source.write_text(java.replace('PRODUCTION', code), encoding='utf-8')
    run(['javac', '-encoding', 'UTF-8', '-d', tmp, source], check=True, timeout=60)
    run(['java', '-ea', '-cp', tmp, 'WebmTest'], check=True, timeout=20)
    source = Path(tmp) / 'webm.c'
    source.write_text(c.replace('PRODUCTION', NATIVE[NATIVE.index('typedef struct {'):]), encoding='utf-8')
    binary = Path(tmp) / 'webm'
    run(['cc', '-std=c11', '-Wall', '-Werror', source, '-o', binary], check=True, timeout=60)
    run([binary], check=True, timeout=20)
