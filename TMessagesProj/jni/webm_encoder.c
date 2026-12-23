#include <jni.h>
#include <limits.h>
#include <stdint.h>
#include <stdlib.h>
#include "libavformat/avio.h"
#include "libavcodec/codec.h"
#include "libavformat/avformat.h"
#include "libavcodec/avcodec.h"
#include "c_utils.h"
#include "libavutil/opt.h"
#include "libswscale/swscale.h"

typedef struct {
    AVCodecContext *codec_ctx;
    AVFormatContext *fmt_ctx;
    AVStream *video_stream;
    AVFrame *frame;
    int64_t frame_count;
    int wrote_packet;
    struct SwsContext *sws_ctx;
} EncoderContext;

static int release_encoder(EncoderContext *ctx) {
    if (!ctx) return 1;
    int ok = 1;
    av_frame_free(&ctx->frame);
    avcodec_free_context(&ctx->codec_ctx);
    if (ctx->sws_ctx) sws_freeContext(ctx->sws_ctx);
    if (ctx->fmt_ctx) {
        if (ctx->fmt_ctx->pb && avio_closep(&ctx->fmt_ctx->pb) < 0) ok = 0;
        avformat_free_context(ctx->fmt_ctx);
    }
    free(ctx);
    return ok;
}

JNIEXPORT jlong JNICALL Java_org_telegram_messenger_video_WebmEncoder_createEncoder(
    JNIEnv *env, jobject obj,
    jstring outputPath_,
    jint width, jint height,
    jint fps,
    jlong bitrate
) {

    if (!outputPath_ || width <= 0 || height <= 0 || fps <= 0 || width > INT_MAX / 4 ||
        (int64_t) width * 4 * height > INT_MAX) return 0;
    int ret;
    const char *outputPath = (*env)->GetStringUTFChars(env, outputPath_, NULL);
    if (!outputPath) return 0;
    EncoderContext *ctx = calloc(1, sizeof(*ctx));
    if (!ctx) goto fail;

    ret = avformat_alloc_output_context2(&ctx->fmt_ctx, NULL, "matroska", outputPath);
    if (ret < 0 || !ctx->fmt_ctx) {
        LOGE("vp9: no context created!");
        goto fail;
    }

    if (!(ctx->fmt_ctx->oformat->flags & AVFMT_NOFILE)) {
        ret = avio_open(&ctx->fmt_ctx->pb, outputPath, AVIO_FLAG_WRITE);
        if (ret < 0) {
            LOGE("vp9: failed to write open file %d", ret);
            goto fail;
        }
    }

    AVCodec* codec = avcodec_find_encoder(AV_CODEC_ID_VP9);
    if (!codec) {
        LOGE("vp9: no encoder found!");
        goto fail;
    }

    ctx->codec_ctx = avcodec_alloc_context3(codec);
    if (!ctx->codec_ctx) {
        LOGE("vp9: failed to create codec ctx");
        goto fail;
    }

    ctx->codec_ctx->codec_id = AV_CODEC_ID_VP9;
    ctx->codec_ctx->codec_type = AVMEDIA_TYPE_VIDEO;
    ctx->codec_ctx->width = width;
    ctx->codec_ctx->height = height;
    ctx->codec_ctx->pix_fmt = AV_PIX_FMT_YUVA420P;
    ctx->codec_ctx->color_range = AVCOL_RANGE_MPEG;
    ctx->codec_ctx->color_primaries = AVCOL_PRI_BT709;
    ctx->codec_ctx->colorspace = AVCOL_SPC_BT709;
    ctx->codec_ctx->time_base = (AVRational){ 1, fps };
    ctx->codec_ctx->framerate = (AVRational){ fps, 1 };
    ctx->codec_ctx->bit_rate = bitrate;
    ctx->codec_ctx->rc_min_rate = bitrate / 8;
    ctx->codec_ctx->rc_max_rate = bitrate;
//    ctx->codec_ctx->rc_buffer_size = 2 * bitrate;

    if (ctx->fmt_ctx->oformat->flags & AVFMT_GLOBALHEADER) {
        ctx->codec_ctx->flags |= AV_CODEC_FLAG_GLOBAL_HEADER;
    }

    ctx->video_stream = avformat_new_stream(ctx->fmt_ctx, codec);
    if (!ctx->video_stream) {
        LOGE("vp9: failed to create stream");
        goto fail;
    }

    ctx->video_stream->codecpar->codec_id = ctx->codec_ctx->codec_id;
    ctx->video_stream->codecpar->codec_type = ctx->codec_ctx->codec_type;
    ctx->video_stream->codecpar->width = ctx->codec_ctx->width;
    ctx->video_stream->codecpar->height = ctx->codec_ctx->height;
    ctx->video_stream->codecpar->format = ctx->codec_ctx->pix_fmt;
    ctx->video_stream->time_base = ctx->codec_ctx->time_base;

    ret = avcodec_open2(ctx->codec_ctx, codec, NULL);
    if (ret < 0) {
        LOGE("vp9: failed to open codec %s", av_err2str(ret));
        goto fail;
    }

    ctx->sws_ctx = sws_getContext(width, height, AV_PIX_FMT_RGBA, width, height, AV_PIX_FMT_YUVA420P, 0, 0, 0, 0);
    if (!ctx->sws_ctx) {
        LOGE("vp9: failed to sws_ctx");
        goto fail;
    }

    ctx->frame = av_frame_alloc();
    if (!ctx->frame) {
        LOGE("vp9: failed to alloc frame");
        goto fail;
    }

    ctx->frame->format = ctx->codec_ctx->pix_fmt;
    ctx->frame->width = ctx->codec_ctx->width;
    ctx->frame->height = ctx->codec_ctx->height;
    ret = av_frame_get_buffer(ctx->frame, 0);
    if (ret < 0) {
        LOGE("vp9: failed to get frame buffer %d", ret);
        goto fail;
    }

    if (avcodec_parameters_from_context(ctx->video_stream->codecpar, ctx->codec_ctx) < 0) {
        LOGE("vp9: failed to copy codec parameters to stream");
        goto fail;
    }

    ret = avformat_write_header(ctx->fmt_ctx, NULL);
    if (ret < 0) {
        LOGE("vp9: failed to write header %d", ret);
        goto fail;
    }

    (*env)->ReleaseStringUTFChars(env, outputPath_, outputPath);

    return (jlong) (intptr_t) ctx;

fail:
    (*env)->ReleaseStringUTFChars(env, outputPath_, outputPath);
    release_encoder(ctx);
    return 0;
}

// Once a flush has been accepted, the only successful terminator is AVERROR_EOF.
static int drain_packets(EncoderContext *ctx, int flushing) {
    AVPacket packet = {0};
    av_init_packet(&packet);
    for (;;) {
        int ret = avcodec_receive_packet(ctx->codec_ctx, &packet);
        if (ret == AVERROR(EAGAIN)) return !flushing;
        if (ret == AVERROR_EOF) return flushing;
        if (ret < 0) return 0;

        av_packet_rescale_ts(&packet, ctx->codec_ctx->time_base, ctx->video_stream->time_base);
        packet.stream_index = ctx->video_stream->index;
        ret = av_interleaved_write_frame(ctx->fmt_ctx, &packet);
        av_packet_unref(&packet);
        if (ret < 0) return 0;
        ctx->wrote_packet = 1;
    }
}

JNIEXPORT jboolean JNICALL Java_org_telegram_messenger_video_WebmEncoder_writeFrame(
    JNIEnv *env, jobject obj, jlong ptr, jobject argbPixels, jint width, jint height, jint stride
) {
    EncoderContext *ctx = (EncoderContext *) (intptr_t) ptr;
    if (!ctx || !argbPixels || width != ctx->codec_ctx->width || height != ctx->codec_ctx->height ||
            stride < width * 4 || (*env)->GetDirectBufferCapacity(env, argbPixels) < (jlong) stride * height) {
        return JNI_FALSE;
    }
    const uint8_t *pixels = (*env)->GetDirectBufferAddress(env, argbPixels);
    if (!pixels || av_frame_make_writable(ctx->frame) < 0) return JNI_FALSE;

    const uint8_t *srcSlice[4] = { pixels };
    int srcStride[4] = { stride };
    int rows = sws_scale(ctx->sws_ctx, srcSlice, srcStride, 0, height, ctx->frame->data, ctx->frame->linesize);
    if (rows != height) return JNI_FALSE;

    ctx->frame->pts = ctx->frame_count++;
    if (avcodec_send_frame(ctx->codec_ctx, ctx->frame) < 0) return JNI_FALSE;
    return drain_packets(ctx, 0) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_org_telegram_messenger_video_WebmEncoder_finishEncoder(
    JNIEnv *env, jobject obj, jlong ptr, jboolean commit
) {
    EncoderContext *ctx = (EncoderContext *) (intptr_t) ptr;
    if (!ctx) return JNI_FALSE;
    int ok = commit && avcodec_send_frame(ctx->codec_ctx, NULL) >= 0 &&
        drain_packets(ctx, 1) && ctx->wrote_packet && av_write_trailer(ctx->fmt_ctx) >= 0;
    if (!release_encoder(ctx)) ok = 0;
    return ok ? JNI_TRUE : JNI_FALSE;
}
