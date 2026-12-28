package org.telegram.messenger.video;

import android.annotation.TargetApi;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.Build;
import android.util.Log;

import androidx.annotation.NonNull;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MediaController;
import org.telegram.messenger.R;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.VideoEditedInfo;
import org.telegram.messenger.video.audio_input.AudioInput;
import org.telegram.messenger.video.audio_input.BlankAudioInput;
import org.telegram.messenger.video.audio_input.GeneralAudioInput;
import org.telegram.ui.Stories.recorder.CollageLayout;
import org.telegram.ui.Stories.recorder.StoryEntry;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;

public class MediaCodecVideoConvertor {

    private long endPresentationTime;

    private MediaController.VideoConvertorListener callback;

    private final static int PROCESSOR_TYPE_OTHER = 0;
    private final static int PROCESSOR_TYPE_QCOM = 1;
    private final static int PROCESSOR_TYPE_INTEL = 2;
    private final static int PROCESSOR_TYPE_MTK = 3;
    private final static int PROCESSOR_TYPE_SEC = 4;
    private final static int PROCESSOR_TYPE_TI = 5;

    private static final int MEDIACODEC_TIMEOUT_DEFAULT = 2500;
    private static final int MEDIACODEC_TIMEOUT_INCREASED = 22000;
    private static final int MAX_DECODER_INPUTS_PER_LOOP = 8;
    private String outputMimeType;
    private static final int MAX_SAMPLE_SIZE = 32 * 1024 * 1024;

    public boolean convertVideo(ConvertVideoParams convertVideoParams) {
        endPresentationTime = 0;
        if (convertVideoParams.isSticker) {
            return WebmEncoder.convert(convertVideoParams, 0);
        }
        this.callback = convertVideoParams.callback;
        return convertVideoInternal(convertVideoParams, false, 0);
    }

    public long getLastFrameTimestamp() {
        return endPresentationTime;
    }

    @TargetApi(18)
    private boolean convertVideoInternal(
        ConvertVideoParams convertVideoParams,
        boolean increaseTimeout,
        int triesCount
    ) {
        String videoPath = convertVideoParams.videoPath;
        File cacheFile = convertVideoParams.cacheFile;
        int rotationValue = convertVideoParams.rotationValue;
        boolean isSecret = convertVideoParams.isSecret;
        int originalWidth = convertVideoParams.originalWidth;
        int originalHeight = convertVideoParams.originalHeight;
        int resultWidth = convertVideoParams.resultWidth;
        int resultHeight = convertVideoParams.resultHeight;
        int framerate = convertVideoParams.framerate;
        int bitrate = convertVideoParams.bitrate;
        int originalBitrate = convertVideoParams.originalBitrate;
        long startTime = convertVideoParams.startTime;
        long endTime = convertVideoParams.endTime;
        long avatarStartTime = convertVideoParams.avatarStartTime;
        boolean needCompress = convertVideoParams.needCompress;
        long duration = convertVideoParams.duration;
        MediaController.SavedFilterState savedFilterState = convertVideoParams.savedFilterState;
        String paintPath = convertVideoParams.paintPath;
        String blurPath = convertVideoParams.blurPath;
        ArrayList<VideoEditedInfo.MediaEntity> mediaEntities = convertVideoParams.mediaEntities;
        boolean isPhoto = convertVideoParams.isPhoto;
        MediaController.CropState cropState = convertVideoParams.cropState;
        boolean isRound = convertVideoParams.isRound;
        Integer gradientTopColor = convertVideoParams.gradientTopColor;
        Integer gradientBottomColor = convertVideoParams.gradientBottomColor;
        boolean muted = convertVideoParams.muted;
        float volume = convertVideoParams.volume;
        boolean isStory = convertVideoParams.isStory;
        StoryEntry.HDRInfo hdrInfo = convertVideoParams.hdrInfo;

        FileLog.d("convertVideoInternal original=" + originalWidth + "x" + originalHeight + "  result=" + resultWidth + "x" + resultHeight + " " + avatarStartTime);
        long time = System.currentTimeMillis();
        boolean error = false;
        boolean repeatWithIncreasedTimeout = false;
        boolean isAvatar = avatarStartTime >= 0;
        int videoTrackIndex = -5;
        String selectedEncoderName = null;

        final boolean isWebm = convertVideoParams.isSticker;
        boolean shouldUseHevc = isStory;
        outputMimeType = isWebm ? "video/x-vnd.on2.vp9" : shouldUseHevc ? "video/hevc" : "video/avc";

        boolean canBeBrokenEncoder = false;
        boolean finalizationFailed = false;
        boolean legacyCodecSetup = triesCount != 0;
        // Each attempt owns its extractor, muxer and feeder, including setup failures.
        MediaExtractor extractor = null;
        Muxer muxer = null;
        DecoderFeeder feeder = null;
        AudioRecoder audioRecoder = null;
        MediaCodec encoder = null;
        MediaCodec decoder = null;
        InputSurface inputSurface = null;
        OutputSurface outputSurface = null;
        MediaCodec.BufferInfo info = null;
        try {
            info = new MediaCodec.BufferInfo();

            float durationS = duration / 1000f;
            int prependHeaderSize = 0;
            endPresentationTime = duration * 1000;
            checkConversionCanceled();

            if (isPhoto) {
                try {
                    boolean outputDone = false;
                    boolean decoderDone = false;
                    int framesCount = 0;

                    if (isAvatar) {
                        if (durationS <= 2000) {
                            bitrate = 2600000;
                        } else if (durationS <= 5000) {
                            bitrate = 2200000;
                        } else {
                            bitrate = 1560000;
                        }
                    } else if (bitrate <= 0) {
                        bitrate = 921600;
                    }

                    if (cropState == null || cropState.useMatrix == null) {
                        if (resultWidth % 16 != 0) {
                            if (BuildVars.LOGS_ENABLED) {
                                FileLog.d("changing width from " + resultWidth + " to " + Math.round(resultWidth / 16.0f) * 16);
                            }
                            resultWidth = Math.round(resultWidth / 16.0f) * 16;
                        }
                        if (resultHeight % 16 != 0) {
                            if (BuildVars.LOGS_ENABLED) {
                                FileLog.d("changing height from " + resultHeight + " to " + Math.round(resultHeight / 16.0f) * 16);
                            }
                            resultHeight = Math.round(resultHeight / 16.0f) * 16;
                        }
                    }

                    if (BuildVars.LOGS_ENABLED) {
                        FileLog.d("create photo encoder " + resultWidth + " " + resultHeight + " duration = " + duration);
                    }

                    if (encoder == null) {
                        encoder = createEncoderForMimeType();
                    }

                    MediaFormat outputFormat = MediaFormat.createVideoFormat(outputMimeType, resultWidth, resultHeight);
                    outputFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
                    outputFormat.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
                    outputFormat.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
                    outputFormat.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);

                    selectedEncoderName = encoder.getName();
                    canBeBrokenEncoder = "c2.qti.avc.encoder".equalsIgnoreCase(selectedEncoderName);
                    FileLog.d("selected encoder " + selectedEncoderName);

                    encoder.configure(outputFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                    inputSurface = new InputSurface(encoder.createInputSurface());
                    inputSurface.makeCurrent();
                    encoder.start();

                    outputSurface = new OutputSurface(savedFilterState, videoPath, paintPath, blurPath, mediaEntities, cropState != null && cropState.useMatrix != null ? cropState : null, resultWidth, resultHeight, originalWidth, originalHeight, rotationValue, framerate, true, gradientTopColor, gradientBottomColor, null, convertVideoParams);

                    ByteBuffer[] encoderOutputBuffers = null;
                    ByteBuffer[] encoderInputBuffers = null;

                    boolean firstEncode = true;

                    checkConversionCanceled();

                    if (isWebm) {
                        muxer = new Muxer(new MediaMuxer(cacheFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM));
                    } else {
                        Mp4Movie movie = new Mp4Movie();
                        movie.setCacheFile(cacheFile);
                        movie.setRotation(0);
                        movie.setSize(resultWidth, resultHeight);
                        muxer = new Muxer(new MP4Builder().createMovie(movie, isSecret, outputMimeType.equals("video/hevc")));
                    }

                    int audioTrackIndex = -1;
                    boolean audioEncoderDone = true;
                    if (!convertVideoParams.soundInfos.isEmpty()) {
                        audioEncoderDone = false;
                        ArrayList<AudioInput> audioInputs = new ArrayList<>();
                        long totalDuration = duration * 1000;
                        BlankAudioInput mainInput = new BlankAudioInput(totalDuration);
                        audioInputs.add(mainInput);
                        applyAudioInputs(convertVideoParams.soundInfos, audioInputs);

                        audioRecoder = new AudioRecoder(audioInputs, totalDuration);
                        audioTrackIndex = muxer.addTrack(audioRecoder.format, true);
                    }
                    while (!outputDone || !audioEncoderDone) {
                        checkConversionCanceled();

                        if (audioRecoder != null) {
                            audioEncoderDone = audioRecoder.step(muxer, audioTrackIndex);
                        }

                        boolean decoderOutputAvailable = !decoderDone;
                        boolean encoderOutputAvailable = !outputDone;
                        while (decoderOutputAvailable || encoderOutputAvailable) {
                            checkConversionCanceled();
                            int encoderStatus = encoder.dequeueOutputBuffer(info, increaseTimeout ? MEDIACODEC_TIMEOUT_INCREASED : MEDIACODEC_TIMEOUT_DEFAULT);
                            if (encoderStatus == MediaCodec.INFO_TRY_AGAIN_LATER) {
                                encoderOutputAvailable = false;
                            } else if (encoderStatus == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) {
                            } else if (encoderStatus == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                                MediaFormat newFormat = encoder.getOutputFormat();
                                if (BuildVars.LOGS_ENABLED) {
                                    FileLog.d("photo encoder new format " + newFormat);
                                }
                                if (videoTrackIndex == -5 && newFormat != null) {
                                    videoTrackIndex = muxer.addTrack(newFormat, false);
                                    if (newFormat.containsKey(MediaFormat.KEY_PREPEND_HEADER_TO_SYNC_FRAMES) && newFormat.getInteger(MediaFormat.KEY_PREPEND_HEADER_TO_SYNC_FRAMES) == 1) {
                                        ByteBuffer spsBuff = newFormat.getByteBuffer("csd-0");
                                        ByteBuffer ppsBuff = newFormat.getByteBuffer("csd-1");
                                        prependHeaderSize = (spsBuff == null ? 0 : spsBuff.limit()) + (ppsBuff == null ? 0 : ppsBuff.limit());
                                    }
                                }
                            } else if (encoderStatus < 0) {
                                throw new RuntimeException("unexpected result from encoder.dequeueOutputBuffer: " + encoderStatus);
                            } else {
                                ByteBuffer encodedData;
                                encodedData = encoder.getOutputBuffer(encoderStatus);
                                if (encodedData == null) {
                                    throw new RuntimeException("encoderOutputBuffer " + encoderStatus + " was null");
                                }
                                if (info.size > 1) {
                                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                                        if (prependHeaderSize != 0 && (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0) {
                                            info.offset += prependHeaderSize;
                                            info.size -= prependHeaderSize;
                                        }
                                        if (firstEncode && (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0) {
                                            cutOfNalData(outputMimeType, encodedData, info);
                                            firstEncode = false;
                                        }
                                        muxer.writeAndNotify(videoTrackIndex, encodedData, info, true, callback, 0, duration * 1000f);
                                    } else if (videoTrackIndex == -5) {
                                        if (outputMimeType.equals("video/hevc")) {
                                            throw new RuntimeException("unsupported!!");
                                        }
                                        byte[] csd = new byte[info.size];
                                        encodedData.limit(info.offset + info.size);
                                        encodedData.position(info.offset);
                                        encodedData.get(csd);
                                        ByteBuffer sps = null;
                                        ByteBuffer pps = null;
                                        for (int a = info.size - 1; a >= 0; a--) {
                                            if (a > 3) {
                                                if (csd[a] == 1 && csd[a - 1] == 0 && csd[a - 2] == 0 && csd[a - 3] == 0) {
                                                    sps = ByteBuffer.allocate(a - 3);
                                                    pps = ByteBuffer.allocate(info.size - (a - 3));
                                                    sps.put(csd, 0, a - 3).position(0);
                                                    pps.put(csd, a - 3, info.size - (a - 3)).position(0);
                                                    break;
                                                }
                                            } else {
                                                break;
                                            }
                                        }

                                        MediaFormat newFormat = MediaFormat.createVideoFormat(outputMimeType, resultWidth, resultHeight);
                                        if (sps != null && pps != null) {
                                            newFormat.setByteBuffer("csd-0", sps);
                                            newFormat.setByteBuffer("csd-1", pps);
                                        }
                                        videoTrackIndex = muxer.addTrack(newFormat, false);
                                    }
                                }
                                outputDone = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                                if (outputDone) encoderOutputAvailable = false;
                                encoder.releaseOutputBuffer(encoderStatus, false);
                            }
                            if (encoderStatus != MediaCodec.INFO_TRY_AGAIN_LATER) {
                                continue;
                            }

                            if (!decoderDone) {
                                long presentationTime = (long) (framesCount / 30.0f * 1000L * 1000L * 1000L);
                                outputSurface.drawImage(presentationTime);
                                inputSurface.setPresentationTime(presentationTime);
                                if (!inputSurface.swapBuffers()) throw new IllegalStateException("Cannot submit photo frame");
                                framesCount++;

                                if (framesCount >= duration / 1000.0f * 30) {
                                    decoderDone = true;
                                    decoderOutputAvailable = false;
                                    encoder.signalEndOfInputStream();
                                }
                            }
                        }
                    }
                } catch (Exception e) {
                    // in some case encoder.dequeueOutputBuffer return IllegalStateException
                    // stable reproduced on xiaomi
                    // fix it by increasing timeout
                    if (e instanceof IllegalStateException && !increaseTimeout) {
                        repeatWithIncreasedTimeout = true;
                    }
                    FileLog.e("bitrate: " + bitrate + " framerate: " + framerate + " size: " + resultHeight + "x" + resultWidth);
                    FileLog.e(e);
                    error = true;
                }

                checkConversionCanceled();
            } else {
                extractor = new MediaExtractor();
                if (convertVideoParams.videoOffset > 0) {
                    java.io.FileInputStream fis = new java.io.FileInputStream(videoPath);
                    try {
                        extractor.setDataSource(fis.getFD(), convertVideoParams.videoOffset, Long.MAX_VALUE);
                    } finally {
                        fis.close();
                    }
                } else {
                    extractor.setDataSource(videoPath);
                }

                int videoIndex = MediaController.findTrack(extractor, false);
                if (videoIndex < 0) throw new IOException("Missing video track");
                int audioIndex = bitrate != -1 && !muted && volume > 0 ? MediaController.findTrack(extractor, true) : -1;
                boolean needConvertVideo = false;
                if (videoIndex >= 0 && !extractor.getTrackFormat(videoIndex).getString(MediaFormat.KEY_MIME).equals(MediaController.VIDEO_MIME_TYPE)) {
                    needConvertVideo = true;
                }

                if (needCompress || needConvertVideo) {
                    ByteBuffer audioBuffer = null;
                    boolean copyAudioBuffer = true;
                    long lastFramePts = -1;

                    if (videoIndex >= 0) {
                        try {
                            long videoTime = -1;
                            boolean outputDone = false;
                            boolean decoderDone = false;
                            int swapUV = 0;
                            int audioTrackIndex = -5;
                            long additionalPresentationTime = 0;
                            long minPresentationTime = Integer.MIN_VALUE;
                            long frameDelta = 1000 / framerate * 1000;
                            long frameDeltaFroSkipFrames;
                            if (framerate < 30) {
                                frameDeltaFroSkipFrames = 1000 / (framerate + 5) * 1000;
                            } else {
                                frameDeltaFroSkipFrames = 1000 / (framerate + 1) * 1000;
                            }

                            extractor.selectTrack(videoIndex);
                            MediaFormat videoFormat = extractor.getTrackFormat(videoIndex);
                            String encoderName = null;
                            if (isAvatar) {
                                if (durationS <= 2000) {
                                    bitrate = 2600000;
                                } else if (durationS <= 5000) {
                                    bitrate = 2200000;
                                } else {
                                    bitrate = 1560000;
                                }
                                avatarStartTime = 0;
                                //this encoder work with bitrate better, prevent case when result video max 2MB
                                if (originalBitrate >= 15_000_000) {
                                    encoderName = "OMX.google.h264.encoder";
                                }
                            } else if (bitrate <= 0) {
                                bitrate = 921600;
                            }
                            if (originalBitrate > 0) {
                                bitrate = Math.min(originalBitrate, bitrate);
                            }

                            long trueStartTime;// = startTime < 0 ? 0 : startTime;
                            if (avatarStartTime >= 0/* && trueStartTime == avatarStartTime*/) {
                                avatarStartTime = -1;
                            }

                            if (avatarStartTime >= 0) {
                                extractor.seekTo(avatarStartTime, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                            } else if (startTime > 0) {
                                extractor.seekTo(startTime, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                            } else {
                                extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                            }

                            int w;
                            int h;
                            if (cropState != null && cropState.useMatrix == null) {
                                if (rotationValue == 90 || rotationValue == 270) {
                                    w = cropState.transformHeight;
                                    h = cropState.transformWidth;
                                } else {
                                    w = cropState.transformWidth;
                                    h = cropState.transformHeight;
                                }
                            } else {
                                w = resultWidth;
                                h = resultHeight;
                            }

                            if (encoderName != null) {
                                try {
                                    encoder = MediaCodec.createByCodecName(encoderName);
                                } catch (Exception e) {

                                }
                            }

                            if (encoder == null) {
                                encoder = createEncoderForMimeType();
                            }

                            if (BuildVars.LOGS_ENABLED) {
                                FileLog.d("create encoder with w = " + w + " h = " + h + " bitrate = " + bitrate);
                            }
                            MediaFormat outputFormat = MediaFormat.createVideoFormat(outputMimeType, w, h);
                            outputFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
                            outputFormat.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
                            if (isAvatar) {
                                // prevent case when result video max 2MB
                                outputFormat.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
                            }
                            outputFormat.setInteger("max-bitrate", bitrate);
                            outputFormat.setInteger(MediaFormat.KEY_FRAME_RATE, framerate);
                            outputFormat.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);

                            boolean hasHDR = false;
                            int colorTransfer = 0, colorStandard = 0, colorRange = 0;
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                                if (videoFormat.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                                    colorTransfer = videoFormat.getInteger(MediaFormat.KEY_COLOR_TRANSFER);
                                }
                                if (videoFormat.containsKey(MediaFormat.KEY_COLOR_STANDARD)) {
                                    colorStandard = videoFormat.getInteger(MediaFormat.KEY_COLOR_STANDARD);
                                }
                                if (videoFormat.containsKey(MediaFormat.KEY_COLOR_RANGE)) {
                                    colorRange = videoFormat.getInteger(MediaFormat.KEY_COLOR_RANGE);
                                }
                                if ((colorTransfer == MediaFormat.COLOR_TRANSFER_ST2084 || colorTransfer == MediaFormat.COLOR_TRANSFER_HLG) && colorStandard == MediaFormat.COLOR_STANDARD_BT2020) {
                                    hasHDR = true;
                                }
                            }

                            if (Build.VERSION.SDK_INT < 23 && Math.min(h, w) <= 480 && !isAvatar) {
                                if (bitrate > 921600) {
                                    bitrate = 921600;
                                }
                                outputFormat.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
                            }

                            selectedEncoderName = encoder.getName();
                            canBeBrokenEncoder = "c2.qti.avc.encoder".equalsIgnoreCase(selectedEncoderName);
                            FileLog.d("selected encoder " + selectedEncoderName);
                            if (!legacyCodecSetup) {
                                setEncoderOperatingRate(outputFormat);
                            }
                            encoder.configure(outputFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                            inputSurface = new InputSurface(encoder.createInputSurface());
                            inputSurface.makeCurrent();
                            encoder.start();

                            if (hdrInfo == null && hasHDR) {
                                hdrInfo = new StoryEntry.HDRInfo();
                                hdrInfo.colorTransfer = colorTransfer;
                                hdrInfo.colorStandard = colorStandard;
                                hdrInfo.colorRange = colorRange;
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                                    outputFormat.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
                                }
                            }

                            outputSurface = new OutputSurface(savedFilterState, null, paintPath, blurPath, mediaEntities, cropState, resultWidth, resultHeight, originalWidth, originalHeight, rotationValue, framerate, false, gradientTopColor, gradientBottomColor, hdrInfo, convertVideoParams);
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && hdrInfo != null && hdrInfo.getHDRType() != 0) {
                                outputSurface.changeFragmentShader(
                                        hdrFragmentShader(originalWidth, originalHeight, resultWidth, resultHeight, true, hdrInfo, 8, rotationValue == 90 || rotationValue == 270),
                                        hdrFragmentShader(originalWidth, originalHeight, resultWidth, resultHeight, false, hdrInfo, 8, rotationValue == 90 || rotationValue == 270),
                                        false
                                );
                            } else if (!isRound && Math.max(resultWidth, resultHeight) / (float) Math.max(originalHeight, originalWidth) < 0.9f) {
                                outputSurface.changeFragmentShader(
                                        createFragmentShader(originalWidth, originalHeight, resultWidth, resultHeight, true, 8, rotationValue == 90 || rotationValue == 270),
                                        createFragmentShader(originalWidth, originalHeight, resultWidth, resultHeight, false, 8, rotationValue == 90 || rotationValue == 270),
                                        false
                                );
                            }
                            decoder = getDecoderByFormat(videoFormat);
                            if (!legacyCodecSetup) {
                                setDecoderOperatingRate(videoFormat);
                            }
                            decoder.configure(videoFormat, outputSurface.getSurface(), null, 0);
                            decoder.start();

                            ByteBuffer[] decoderInputBuffers = null;
                            ByteBuffer[] encoderOutputBuffers = null;
                            ByteBuffer[] encoderInputBuffers = null;


                            if (isWebm) {
                                muxer = new Muxer(new MediaMuxer(cacheFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM));
                            } else {
                                Mp4Movie movie = new Mp4Movie();
                                movie.setCacheFile(cacheFile);
                                movie.setRotation(0);
                                movie.setSize(resultWidth, resultHeight);
                                muxer = new Muxer(new MP4Builder().createMovie(movie, isSecret, outputMimeType.equals("video/hevc")));
                            }

                            if (audioIndex >= 0) {
                                MediaFormat audioFormat = extractor.getTrackFormat(audioIndex);
                                String audioMime = audioFormat.getString(MediaFormat.KEY_MIME);
                                copyAudioBuffer = Math.abs(volume - 1f) < 0.001f && convertVideoParams.soundInfos.isEmpty()
                                        && (MediaController.AUDIO_MIME_TYPE.equals(audioMime) || "audio/mpeg".equals(audioMime));

                                if ("audio/unknown".equals(audioMime)) {
                                    audioIndex = -1;
                                }

                                if (audioIndex >= 0) {
                                    if (copyAudioBuffer) {
                                        audioTrackIndex = muxer.addTrack(audioFormat, true);
                                        extractor.selectTrack(audioIndex);
                                        audioBuffer = allocateSampleBuffer(sampleSizeHint(audioFormat));

                                        if (startTime > 0) {
                                            extractor.seekTo(startTime, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                                        } else {
                                            extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                                        }
                                    } else {
                                        ArrayList<AudioInput> audioInputs = new ArrayList<>();
                                        GeneralAudioInput mainInput = new GeneralAudioInput(videoPath, audioIndex);
                                        if (endTime > 0) {
                                            mainInput.setEndTimeUs(endTime);
                                        }
                                        if (startTime > 0) {
                                            mainInput.setStartTimeUs(startTime);
                                        }
                                        mainInput.setVolume(volume);
                                        audioInputs.add(mainInput);
                                        applyAudioInputs(convertVideoParams.soundInfos, audioInputs);

                                        audioRecoder = new AudioRecoder(audioInputs, duration);
                                        audioTrackIndex = muxer.addTrack(audioRecoder.format, true);
                                    }
                                }
                            } else if (!convertVideoParams.soundInfos.isEmpty()) {
                                copyAudioBuffer = false;
                                ArrayList<AudioInput> audioInputs = new ArrayList<>();
                                BlankAudioInput mainInput = new BlankAudioInput(duration);
                                audioInputs.add(mainInput);
                                applyAudioInputs(convertVideoParams.soundInfos, audioInputs);

                                audioRecoder = new AudioRecoder(audioInputs, duration);
                                audioTrackIndex = muxer.addTrack(audioRecoder.format, true);
                            }

                            boolean audioEncoderDone = audioRecoder == null;

                            boolean firstEncode = true;

                            checkConversionCanceled();

                            boolean feedInBackground = avatarStartTime < 0 && !legacyCodecSetup;
                            feeder = new DecoderFeeder(extractor, decoder, videoIndex, copyAudioBuffer ? audioIndex : -1,
                                    muxer, audioTrackIndex, startTime, endTime, duration, audioBuffer);
                            if (feedInBackground) feeder.start();

                            while (!outputDone || (!copyAudioBuffer && !audioEncoderDone)) {
                                checkConversionCanceled();
                                feeder.checkError();

                                if (audioRecoder != null) {
                                    audioEncoderDone = audioRecoder.step(muxer, audioTrackIndex);
                                }

                                // The synchronous fallback must read identical samples and submit the same EOS.
                                if (!feedInBackground) {
                                    for (int i = 0; i < MAX_DECODER_INPUTS_PER_LOOP && feeder.feed(0); i++) {
                                        checkConversionCanceled();
                                    }
                                }

                                boolean decoderOutputAvailable = !decoderDone;
                                boolean encoderOutputAvailable = !outputDone;
                                while (decoderOutputAvailable || encoderOutputAvailable) {
                                    checkConversionCanceled();
                                    // While the decoder still produces frames, the encoder is only polled: waiting here
                                    // left the decoder idle, and the decoder wait below keeps the loop from spinning.
                                    int encoderStatus = encoder.dequeueOutputBuffer(info, increaseTimeout ? MEDIACODEC_TIMEOUT_INCREASED : decoderDone ? MEDIACODEC_TIMEOUT_DEFAULT : 0);
                                    if (encoderStatus == MediaCodec.INFO_TRY_AGAIN_LATER) {
                                        encoderOutputAvailable = false;
                                    } else if (encoderStatus == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) {
                                    } else if (encoderStatus == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                                        MediaFormat newFormat = encoder.getOutputFormat();
                                        if (videoTrackIndex == -5 && newFormat != null) {
                                            videoTrackIndex = muxer.addTrack(newFormat, false);
                                            if (newFormat.containsKey(MediaFormat.KEY_PREPEND_HEADER_TO_SYNC_FRAMES) && newFormat.getInteger(MediaFormat.KEY_PREPEND_HEADER_TO_SYNC_FRAMES) == 1) {
                                                ByteBuffer spsBuff = newFormat.getByteBuffer("csd-0");
                                                ByteBuffer ppsBuff = newFormat.getByteBuffer("csd-1");
                                                prependHeaderSize = (spsBuff == null ? 0 : spsBuff.limit()) + (ppsBuff == null ? 0 : ppsBuff.limit());
                                            }
                                        }
                                    } else if (encoderStatus < 0) {
                                        throw new RuntimeException("unexpected result from encoder.dequeueOutputBuffer: " + encoderStatus);
                                    } else {
                                        ByteBuffer encodedData;
                                        encodedData = encoder.getOutputBuffer(encoderStatus);
                                        if (encodedData == null) {
                                            throw new RuntimeException("encoderOutputBuffer " + encoderStatus + " was null");
                                        }
                                        if (info.size > 1) {
                                            if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                                                if (prependHeaderSize != 0 && (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0) {
                                                    info.offset += prependHeaderSize;
                                                    info.size -= prependHeaderSize;
                                                }
                                                if (firstEncode && (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0) {
                                                    cutOfNalData(outputMimeType, encodedData, info);
                                                    firstEncode = false;
                                                }
                                                muxer.writeAndNotify(videoTrackIndex, encodedData, info, true, callback, startTime, duration);
                                            } else if (videoTrackIndex == -5) {
                                                byte[] csd = new byte[info.size];
                                                encodedData.limit(info.offset + info.size);
                                                encodedData.position(info.offset);
                                                encodedData.get(csd);
                                                ByteBuffer sps = null;
                                                ByteBuffer pps = null;
                                                for (int a = info.size - 1; a >= 0; a--) {
                                                    if (a > 3) {
                                                        if (csd[a] == 1 && csd[a - 1] == 0 && csd[a - 2] == 0 && csd[a - 3] == 0) {
                                                            sps = ByteBuffer.allocate(a - 3);
                                                            pps = ByteBuffer.allocate(info.size - (a - 3));
                                                            sps.put(csd, 0, a - 3).position(0);
                                                            pps.put(csd, a - 3, info.size - (a - 3)).position(0);
                                                            break;
                                                        }
                                                    } else {
                                                        break;
                                                    }
                                                }

                                                MediaFormat newFormat = MediaFormat.createVideoFormat(outputMimeType, w, h);
                                                if (sps != null && pps != null) {
                                                    newFormat.setByteBuffer("csd-0", sps);
                                                    newFormat.setByteBuffer("csd-1", pps);
                                                }
                                                videoTrackIndex = muxer.addTrack(newFormat, false);
                                            }
                                        }
                                        outputDone = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                                        if (outputDone) encoderOutputAvailable = false;
                                        encoder.releaseOutputBuffer(encoderStatus, false);
                                    }
                                    if (encoderStatus != MediaCodec.INFO_TRY_AGAIN_LATER) {
                                        continue;
                                    }

                                    if (!decoderDone) {
                                        int decoderStatus = decoder.dequeueOutputBuffer(info, MEDIACODEC_TIMEOUT_DEFAULT);
                                        if (decoderStatus == MediaCodec.INFO_TRY_AGAIN_LATER) {
                                            decoderOutputAvailable = false;
                                        } else if (decoderStatus == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) {

                                        } else if (decoderStatus == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                                            MediaFormat newFormat = decoder.getOutputFormat();
                                            if (BuildVars.LOGS_ENABLED) {
                                                FileLog.d("newFormat = " + newFormat);
                                            }
                                            // TODO: apply hdr static info here
                                        } else if (decoderStatus < 0) {
                                            throw new RuntimeException("unexpected result from decoder.dequeueOutputBuffer: " + decoderStatus);
                                        } else {
                                            boolean doRender = info.size != 0;
                                            long originalPresentationTime = info.presentationTimeUs;
                                            if (endTime > 0 && originalPresentationTime >= endTime) {
                                                feeder.stopFeeding = true;
                                                decoderDone = true;
                                                doRender = false;
                                                info.flags |= MediaCodec.BUFFER_FLAG_END_OF_STREAM;
                                            }
                                            boolean flushed = false;
                                            if (avatarStartTime >= 0 && (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0 && Math.abs(avatarStartTime - startTime) > 1000000 / framerate) {
                                                if (startTime > 0) {
                                                    extractor.seekTo(startTime, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                                                } else {
                                                    extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                                                }
                                                additionalPresentationTime = minPresentationTime + frameDelta;
                                                endTime = avatarStartTime;
                                                avatarStartTime = -1;
                                                feeder.resetAfterSeek(endTime);
                                                decoderDone = false;
                                                doRender = false;
                                                info.flags &= ~MediaCodec.BUFFER_FLAG_END_OF_STREAM;
                                                decoder.flush();
                                                flushed = true;
                                            }
                                            if (lastFramePts > 0 && info.presentationTimeUs - lastFramePts < frameDeltaFroSkipFrames && (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) == 0) {
                                                doRender = false;
                                            }
                                            trueStartTime = avatarStartTime >= 0 ? avatarStartTime : startTime;
                                            if (trueStartTime > 0 && videoTime == -1) {
                                                if (originalPresentationTime < trueStartTime) {
                                                    doRender = false;
                                                    if (BuildVars.LOGS_ENABLED) {
                                                        FileLog.d("drop frame startTime = " + trueStartTime + " present time = " + info.presentationTimeUs);
                                                    }
                                                } else {
                                                    videoTime = info.presentationTimeUs;
                                                    if (minPresentationTime != Integer.MIN_VALUE) {
                                                        additionalPresentationTime -= videoTime;
                                                    }
                                                }
                                            }
                                            if (flushed) {
                                                videoTime = -1;
                                            } else {
                                                if (avatarStartTime == -1 && additionalPresentationTime != 0) {
                                                    info.presentationTimeUs += additionalPresentationTime;
                                                }
                                                decoder.releaseOutputBuffer(decoderStatus, doRender);
                                            }
                                            if (doRender) {
                                                lastFramePts = info.presentationTimeUs;
                                                if (avatarStartTime >= 0) {
                                                    minPresentationTime = Math.max(minPresentationTime, info.presentationTimeUs);
                                                }
                                                outputSurface.awaitNewImage();
                                                outputSurface.drawImage(info.presentationTimeUs * 1000);
                                                inputSurface.setPresentationTime(info.presentationTimeUs * 1000);
                                                if (!inputSurface.swapBuffers()) throw new IllegalStateException("Cannot submit video frame");
                                            }
                                            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                                decoderDone = true;
                                                decoderOutputAvailable = false;
                                                if (BuildVars.LOGS_ENABLED) {
                                                    FileLog.d("decoder stream end");
                                                }
                                                encoder.signalEndOfInputStream();
                                            }
                                        }
                                    }
                                }
                            }
                        } catch (Exception e) {
                            // in some case encoder.dequeueOutputBuffer return IllegalStateException
                            // stable reproduced on xiaomi
                            // fix it by increasing timeout
                            if (e instanceof IllegalStateException && !increaseTimeout) {
                                repeatWithIncreasedTimeout = true;
                            }
                            FileLog.e("bitrate: " + bitrate + " framerate: " + framerate + " size: " + resultHeight + "x" + resultWidth);
                            FileLog.e(e);
                            error = true;
                        }

                    }
                    checkConversionCanceled();
                } else {
                    Mp4Movie movie = new Mp4Movie();
                    movie.setCacheFile(cacheFile);
                    movie.setRotation(0);
                    movie.setSize(resultWidth, resultHeight);
                    muxer = new Muxer(new MP4Builder().createMovie(movie, isSecret, false));
                    readAndWriteTracks(extractor, muxer, info, startTime, endTime, duration, bitrate != -1 && !muted);
                }
            }
        } catch (Throwable e) {
            error = true;
            FileLog.e("bitrate: " + bitrate + " framerate: " + framerate + " size: " + resultHeight + "x" + resultWidth);
            FileLog.e(e);
        } finally {
            if (feeder != null) {
                feeder.finish();
                if (feeder.error != null) error = true;
            }
            if (extractor != null) {
                try {
                    extractor.release();
                } catch (Exception e) {
                    FileLog.e(e);
                }
            }
            if (audioRecoder != null) audioRecoder.release();
            if (muxer != null) {
                try {
                    endPresentationTime = muxer.finishMovie(!error, info);
                } catch (Throwable e) {
                    finalizationFailed = error = true;
                    FileLog.e(e);
                }
            } else {
                error = true;
            }
            if (encoder != null) {
                try {
                    encoder.release();
                } catch (Exception ignore) {
                }
                encoder = null;
            }
            if (decoder != null) {
                try {
                    decoder.release();
                } catch (Exception ignore) {
                }
                decoder = null;
            }
            if (outputSurface != null) {
                try {
                    outputSurface.release();
                } catch (Exception ignore) {
                }
                outputSurface = null;
            }
            if (inputSurface != null) {
                try {
                    inputSurface.release();
                } catch (Exception ignore) {
                }
                inputSurface = null;
            }
        }

        if (error && canRetryConversion(muxer, finalizationFailed, triesCount, callback)) {
            if (!legacyCodecSetup || repeatWithIncreasedTimeout || canBeBrokenEncoder) {
                return convertVideoInternal(convertVideoParams, increaseTimeout || repeatWithIncreasedTimeout, triesCount + 1);
            }
        }

        long timeLeft = System.currentTimeMillis() - time;
        if (BuildVars.LOGS_ENABLED) {
            FileLog.d("compression completed time=" + timeLeft + " needCompress=" + needCompress + " w=" + resultWidth + " h=" + resultHeight + " bitrate=" + bitrate + " file size=" + AndroidUtilities.formatFileSize(cacheFile.length()) + " encoder_name=" + selectedEncoderName);
        }
        return error || cacheFile.length() <= 0;
    }

    private static void applyAudioInputs(ArrayList<MixedSoundInfo> soundInfos, ArrayList<AudioInput> audioInputs) throws IOException {
        if (soundInfos == null) return;
        for (int i = 0; i < soundInfos.size(); i++) {
            MixedSoundInfo soundInfo = soundInfos.get(i);
            GeneralAudioInput secondAudio;
            try {
                secondAudio = new GeneralAudioInput(soundInfo.audioFile);
            } catch (Exception e) {
                FileLog.e(e);
                continue;
            }
            secondAudio.setVolume(soundInfo.volume);
            long startTimeLocal = 0;
            if (soundInfo.startTime > 0) {
                secondAudio.setStartOffsetUs(soundInfo.startTime);
            }
            if (soundInfo.audioOffset > 0) {
                secondAudio.setStartTimeUs(startTimeLocal = soundInfo.audioOffset);
            }
            if (soundInfo.duration > 0) {
                secondAudio.setEndTimeUs(startTimeLocal + soundInfo.duration);
            }
            audioInputs.add(secondAudio);
        }
    }

    private MediaCodec createEncoderForMimeType() throws IOException {
        MediaCodec encoder = null;//MediaCodec.createEncoderByType(outputMimeType);
        if (outputMimeType.equals("video/hevc") && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            String encoderName = SharedConfig.findGoodHevcEncoder();
            if (encoderName != null) {
                encoder = MediaCodec.createByCodecName(encoderName);
            }
        } else {
            if (outputMimeType.equals("video/hevc")) {
                outputMimeType = "video/avc";
            }
            encoder = MediaCodec.createEncoderByType(outputMimeType);
        }
//        if (encoder != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && "c2.qti.avc.encoder".equals(encoder.getName())) {
//            FileLog.d("searching another encoder to replace c2.qti.avc.encoder");
//            MediaCodecInfo[] infos = new MediaCodecList(MediaCodecList.ALL_CODECS).getCodecInfos();
//            for (MediaCodecInfo codecInfo : infos) {
//                if (codecInfo != null && codecInfo.isEncoder() && !"c2.qti.avc.encoder".equals(codecInfo.getName())) {
//                    String[] types = codecInfo.getSupportedTypes();
//                    boolean found = false;
//                    for (int i = 0; i < types.length; ++i) {
//                        if (types[i] != null && types[i].startsWith(outputMimeType)) {
//                            found = true;
//                            break;
//                        }
//                    }
//                    if (found) {
//                        FileLog.d("blacklisting c2.qti.avc.encoder, replacing it with " + codecInfo.getName());
//                        encoder.release();
//                        encoder = MediaCodec.createByCodecName(codecInfo.getName());
//                        break;
//                    }
//                }
//            }
//        }
        if (encoder == null && outputMimeType.equals("video/hevc")) {
            outputMimeType = "video/avc";
            encoder = MediaCodec.createEncoderByType(outputMimeType);
        }
        return encoder;
    }

    public static void cutOfNalData(String outputMimeType, ByteBuffer encodedData, MediaCodec.BufferInfo info) {
        int maxNalCount = 1;
        if (outputMimeType.equals("video/hevc")) {
            maxNalCount = 3;
        }
        if (info.size > 100) {
            encodedData.position(info.offset);
            byte[] temp = new byte[100];
            encodedData.get(temp);
            int nalCount = 0;
            for (int a = 0; a < temp.length - 4; a++) {
                if (temp[a] == 0 && temp[a + 1] == 0 && temp[a + 2] == 0 && temp[a + 3] == 1) {
                    nalCount++;
                    if (nalCount > maxNalCount) {
                        info.offset += a;
                        info.size -= a;
                        break;
                    }
                }
            }
        }
    }

    private boolean isMediatekAvcEncoder(MediaCodec encoder) {
        return encoder.getName().equals("c2.mtk.avc.encoder");
    }

    // Published bytes may already be in flight. A fallback must never truncate that file.
    private static boolean canRetryConversion(Muxer muxer, boolean finalizationFailed, int triesCount,
                                              MediaController.VideoConvertorListener callback) {
        return !finalizationFailed && triesCount < 3 && (muxer == null || !muxer.published)
                && (callback == null || !callback.checkConversionCanceled());
    }

    private static ByteBuffer allocateSampleBuffer(int hint) {
        // Container hints are untrusted. Grow on demand on devices with getSampleSize().
        int limit = Build.VERSION.SDK_INT >= 28 ? 1024 * 1024 : MAX_SAMPLE_SIZE;
        return ByteBuffer.allocateDirect(hint > 0 ? Math.min(hint, limit) : 64 * 1024);
    }

    private static ByteBuffer prepareSampleBuffer(MediaExtractor extractor, ByteBuffer buffer) throws IOException {
        if (Build.VERSION.SDK_INT >= 28) {
            long size = extractor.getSampleSize();
            if (size > MAX_SAMPLE_SIZE) throw new IOException("Oversized media sample");
            if (size > buffer.capacity()) {
                return ByteBuffer.allocateDirect(Math.min(MAX_SAMPLE_SIZE, Math.max((int) size, buffer.capacity() * 2)));
            }
        }
        buffer.clear();
        return buffer;
    }

    // The worker and synchronous fallback share one extractor state machine. Only the
    // worker touches its extractor until finish() returns. A seek uses the inline path.
    private class DecoderFeeder extends Thread {
        private final MediaExtractor extractor;
        private final MediaCodec decoder;
        private final int videoIndex;
        private final int audioIndex;
        private final Muxer muxer;
        private final int audioTrackIndex;
        private final long startTime;
        private long endTime;
        private final long duration;
        private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        private ByteBuffer audioBuffer;
        private boolean eof;
        volatile boolean stopFeeding;
        volatile Throwable error;

        DecoderFeeder(MediaExtractor extractor, MediaCodec decoder, int videoIndex, int audioIndex, Muxer muxer,
                      int audioTrackIndex, long startTime, long endTime, long duration, ByteBuffer audioBuffer) {
            super("DecoderFeeder");
            this.extractor = extractor;
            this.decoder = decoder;
            this.videoIndex = videoIndex;
            this.audioIndex = audioIndex;
            this.muxer = muxer;
            this.audioTrackIndex = audioTrackIndex;
            this.startTime = startTime;
            this.endTime = endTime;
            this.duration = duration;
            this.audioBuffer = audioBuffer;
        }

        boolean feed(long timeoutUs) throws Exception {
            if (stopFeeding) return false;
            int index = eof ? -1 : extractor.getSampleTrackIndex();
            if (index != -1 && index == audioIndex) {
                audioBuffer = prepareSampleBuffer(extractor, audioBuffer);
                int size = extractor.readSampleData(audioBuffer, 0);
                if (size >= 0) {
                    // Both flags and timestamp belong to the current sample, before advance().
                    info.set(0, size, extractor.getSampleTime(), extractor.getSampleFlags());
                    if (size > 0 && (endTime < 0 || info.presentationTimeUs < endTime)) {
                        muxer.writeAndNotify(audioTrackIndex, audioBuffer, info, false, callback, startTime, duration);
                    }
                    extractor.advance();
                    return true;
                }
                eof = true;
            } else if (index != -1 && index != videoIndex) {
                throw new IOException("Unexpected extractor track");
            }

            int slot = decoder.dequeueInputBuffer(timeoutUs);
            if (slot < 0) return false;
            if (!eof && index == videoIndex) {
                ByteBuffer input = decoder.getInputBuffer(slot);
                int size = extractor.readSampleData(input, 0);
                if (size >= 0) {
                    decoder.queueInputBuffer(slot, 0, size, extractor.getSampleTime(), 0);
                    extractor.advance();
                    return true;
                }
            }
            decoder.queueInputBuffer(slot, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            stopFeeding = true;
            return false;
        }

        void resetAfterSeek(long endTime) {
            this.endTime = endTime;
            eof = stopFeeding = false;
        }

        @Override
        public void run() {
            try {
                while (!stopFeeding && (callback == null || !callback.checkConversionCanceled())) {
                    feed(MEDIACODEC_TIMEOUT_DEFAULT);
                }
            } catch (Throwable e) {
                error = e;
            }
        }

        void checkError() {
            if (error != null) throw new RuntimeException(error);
        }

        void finish() {
            stopFeeding = true;
            boolean interrupted = false;
            while (isAlive()) {
                try {
                    join();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    public static class Muxer {

        public final MP4Builder mp4Builder;
        public final MediaMuxer mediaMuxer;

        private boolean started;
        private int videoTrack = -1;
        private boolean hasVideo;
        private boolean published;
        private float progress;

        public Muxer(MP4Builder mp4Builder) {
            this.mp4Builder = mp4Builder;
            this.mediaMuxer = null;
        }
        public Muxer(MediaMuxer mediaMuxer) {
            this.mp4Builder = null;
            this.mediaMuxer = mediaMuxer;
        }

        public synchronized int addTrack(MediaFormat format, boolean isAudio) {
            int index = mediaMuxer != null ? mediaMuxer.addTrack(format) : mp4Builder.addTrack(format, isAudio);
            if (!isAudio) videoTrack = index;
            return index;
        }

        // AudioRecoder also writes here. Track creation and reporting byte offsets must
        // use this same lock, so the uploader never observes out-of-order commits.
        public synchronized long writeSampleData(int trackIndex, ByteBuffer byteBuf, MediaCodec.BufferInfo info, boolean writeLength) throws Exception {
            if (trackIndex < 0) throw new IOException("Sample arrived before track format");
            long available = 0;
            if (mediaMuxer != null) {
                if (!started) {
                    mediaMuxer.start();
                    started = true;
                }
                mediaMuxer.writeSampleData(trackIndex, byteBuf, info);
            } else {
                available = mp4Builder.writeSampleData(trackIndex, byteBuf, info, writeLength);
            }
            if (trackIndex == videoTrack && info.size > 0) hasVideo = true;
            return available;
        }

        synchronized void writeAndNotify(int trackIndex, ByteBuffer data, MediaCodec.BufferInfo info, boolean writeLength,
                                         MediaController.VideoConvertorListener callback, long startUs, float durationUs) throws Exception {
            long available = writeSampleData(trackIndex, data, info, writeLength);
            if (available <= 0 || callback == null) return;
            if (durationUs > 0) {
                long elapsed = info.presentationTimeUs - Math.max(0, startUs);
                progress = Math.max(progress, Math.min(1f, elapsed / durationUs));
            }
            published = true;
            callback.didWriteData(available, progress);
        }

        synchronized long finishMovie(boolean success, MediaCodec.BufferInfo info) throws Exception {
            boolean commit = success && hasVideo;
            if (mediaMuxer != null) {
                try {
                    if (commit) mediaMuxer.stop();
                } finally {
                    mediaMuxer.release();
                }
            } else if (commit) {
                mp4Builder.finishMovie();
            } else {
                mp4Builder.close();
            }
            if (!success) return 0;
            if (!hasVideo) throw new IOException("No video frames written");
            return mp4Builder != null ? mp4Builder.getLastFrameTimestamp(videoTrack) : info.presentationTimeUs;
        }

    }

    // Extractor AVC samples use Annex B start codes. Direct buffers are not required
    // to have an accessible backing array, and bytes beyond size may be stale.
    private static void replaceNalStartCodes(ByteBuffer buffer, int size) throws IOException {
        if (size < 4 || buffer.getInt(0) != 1) return;
        int start = 0;
        for (int i = 4; i <= size - 4; i++) {
            if (buffer.getInt(i) != 1) continue;
            if (i == start + 4) throw new IOException("Empty AVC unit");
            buffer.putInt(start, i - start - 4);
            start = i;
            i += 3;
        }
        if (size == start + 4) throw new IOException("Missing AVC payload");
        buffer.putInt(start, size - start - 4);
    }

    private static int sampleSizeHint(MediaFormat format) {
        try {
            return format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE);
        } catch (Exception ignored) {
            return 0;
        }
    }

    private void readAndWriteTracks(MediaExtractor extractor, Muxer muxer, MediaCodec.BufferInfo info,
                                    long start, long end, long duration, boolean needAudio) throws Exception {
        int videoIndex = MediaController.findTrack(extractor, false);
        int audioIndex = needAudio ? MediaController.findTrack(extractor, true) : -1;
        if (videoIndex < 0) throw new IOException("Missing video track");
        extractor.selectTrack(videoIndex);
        MediaFormat format = extractor.getTrackFormat(videoIndex);
        int videoTrack = muxer.addTrack(format, false);
        int audioTrack = -1;
        int hint = sampleSizeHint(format);
        if (audioIndex >= 0) {
            format = extractor.getTrackFormat(audioIndex);
            if (!"audio/unknown".equals(format.getString(MediaFormat.KEY_MIME))) {
                extractor.selectTrack(audioIndex);
                audioTrack = muxer.addTrack(format, true);
                hint = Math.max(hint, sampleSizeHint(format));
            }
        }
        extractor.seekTo(Math.max(start, 0), MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        ByteBuffer buffer = allocateSampleBuffer(hint);
        while (true) {
            checkConversionCanceled();
            int index = extractor.getSampleTrackIndex();
            if (index == -1) break;
            long timestamp = extractor.getSampleTime();
            if (end >= 0 && timestamp >= end) break;
            buffer = prepareSampleBuffer(extractor, buffer);
            int size = extractor.readSampleData(buffer, 0);
            if (size < 0) break;
            if (size > 0) {
                info.set(0, size, timestamp, extractor.getSampleFlags());
                if (index == videoIndex) replaceNalStartCodes(buffer, size);
                muxer.writeAndNotify(index == videoIndex ? videoTrack : audioTrack, buffer, info, false, callback, start, duration);
            }
            extractor.advance();
        }
    }

    private void checkConversionCanceled() {
        if (callback != null && callback.checkConversionCanceled())
            throw new ConversionCanceledException();
    }

    private static String hdrFragmentShader(
            final int srcWidth,
            final int srcHeight,
            final int dstWidth,
            final int dstHeight,
            boolean external,
            StoryEntry.HDRInfo hdrInfo,
            int maxSamplesPerAxis,
            boolean isRotated
    ) {
        if (!external) {
            return createFragmentShader(
                    srcWidth,
                    srcHeight,
                    dstWidth,
                    dstHeight,
                    false,
                    maxSamplesPerAxis,
                    isRotated
            );
        }

        int sourceAlignedDstWidth = isRotated ? dstHeight : dstWidth;
        int sourceAlignedDstHeight = isRotated ? dstWidth : dstHeight;

        float ratioX = (float) srcWidth / (float) sourceAlignedDstWidth;
        float ratioY = (float) srcHeight / (float) sourceAlignedDstHeight;

        int samplesX = Math.max(1, Math.round(ratioX));
        int samplesY = Math.max(1, Math.round(ratioY));

        if (SharedConfig.deviceIsAverage()) {
            samplesX = 1;
            samplesY = 1;
        }

        samplesX = Math.min(maxSamplesPerAxis, samplesX);
        samplesY = Math.min(maxSamplesPerAxis, samplesY);

        float kernelScaleX = ratioX / samplesX;
        float kernelScaleY = ratioY / samplesY;

        float offsetX = -(samplesX - 1) / 2f;
        float offsetY = -(samplesY - 1) / 2f;

        if ((samplesX & 1) == 0) {
            offsetX += 0.01f;
        }
        if ((samplesY & 1) == 0) {
            offsetY += 0.01f;
        }

        float weightsum = samplesX * samplesY;

        FileLog.d(
                "HDR source size " + srcWidth + "x" + srcHeight
                        + "    dest size " + dstWidth + "x" + dstHeight
                        + "   rotated " + isRotated
                        + "   ratio " + ratioX + "x" + ratioY
                        + "   samples " + samplesX + "x" + samplesY
                        + "   kernel scale " + kernelScaleX + "x" + kernelScaleY
        );

        String offsetXStr = glslFloat(offsetX);
        String offsetYStr = glslFloat(offsetY);
        String kernelScaleXStr = glslFloat(kernelScaleX);
        String kernelScaleYStr = glslFloat(kernelScaleY);
        String weightsumStr = glslFloat(weightsum);
        String pixelSizeXStr = glslFloat(1f / srcWidth);
        String pixelSizeYStr = glslFloat(1f / srcHeight);

        String shaderCode;
        if (hdrInfo.getHDRType() == 1) {
            shaderCode = AndroidUtilities.readRes(R.raw.hdr2sdr_hlg);
        } else {
            shaderCode = AndroidUtilities.readRes(R.raw.hdr2sdr_pq);
        }

        // TODO(@dkaraush): use minlum/maxlum
        return shaderCode + "\n" +
                "varying vec2 vTextureCoord;\n" +
                "const float offsetX = " + offsetXStr + ";\n" +
                "const float offsetY = " + offsetYStr + ";\n" +
                "const float kernelScaleX = " + kernelScaleXStr + ";\n" +
                "const float kernelScaleY = " + kernelScaleYStr + ";\n" +
                "const float weightsum = " + weightsumStr + ";\n" +
                "const float pixelSizeX = " + pixelSizeXStr + ";\n" +
                "const float pixelSizeY = " + pixelSizeYStr + ";\n" +
                "void main() {\n" +
                "    vec3 accumulation = vec3(0.0);\n" +
                "    for (int i = 0; i < " + samplesX + "; ++i) {\n" +
                "        for (int j = 0; j < " + samplesY + "; ++j) {\n" +
                "            float x = (offsetX + float(i)) * kernelScaleX;\n" +
                "            float y = (offsetY + float(j)) * kernelScaleY;\n" +
                "            vec2 uv = vTextureCoord + vec2(\n" +
                "                    x * pixelSizeX,\n" +
                "                    y * pixelSizeY\n" +
                "            );\n" +
                "            accumulation += TEX(uv).rgb;\n" +
                "        }\n" +
                "    }\n" +
                "    gl_FragColor = vec4(accumulation / weightsum, 1.0);\n" +
                "}\n";
    }

    private static String glslFloat(float value) {
        // Avoid locale-dependent formatting (comma decimal separator) and scientific notation,
        // which some GLSL ES compilers reject.
        boolean negative = value < 0;
        if (negative) {
            value = -value;
        }
        long scaled = Math.round(value * 1000000f); // 6 decimal places
        long intPart = scaled / 1000000L;
        long fracPart = scaled % 1000000L;

        StringBuilder sb = new StringBuilder();
        if (negative) {
            sb.append('-');
        }
        sb.append(intPart);
        sb.append('.');
        String fracStr = String.valueOf(fracPart);
        for (int i = fracStr.length(); i < 6; i++) {
            sb.append('0');
        }
        sb.append(fracStr);
        return sb.toString();
    }

    private static String createFragmentShader(
            final int srcWidth,
            final int srcHeight,
            final int dstWidth,
            final int dstHeight,
            boolean external,
            int maxSamplesPerAxis,
            boolean isRotated
    ) {
        int sourceAlignedDstWidth = isRotated ? dstHeight : dstWidth;
        int sourceAlignedDstHeight = isRotated ? dstWidth : dstHeight;

        float ratioX = (float) srcWidth / (float) sourceAlignedDstWidth;
        float ratioY = (float) srcHeight / (float) sourceAlignedDstHeight;

        int samplesX = Math.max(1, Math.round(ratioX));
        int samplesY = Math.max(1, Math.round(ratioY));

        if (SharedConfig.deviceIsAverage()) {
            samplesX = 1;
            samplesY = 1;
        }
        samplesX = Math.min(maxSamplesPerAxis, samplesX);
        samplesY = Math.min(maxSamplesPerAxis, samplesY);

        float kernelScaleX = ratioX / samplesX;
        float kernelScaleY = ratioY / samplesY;

        float offsetX = -(samplesX - 1) / 2f;
        float offsetY = -(samplesY - 1) / 2f;

        if ((samplesX & 1) == 0) {
            offsetX += 0.01f;
        }
        if ((samplesY & 1) == 0) {
            offsetY += 0.01f;
        }

        float weightsum = samplesX * samplesY;

        FileLog.d(
                "source size " + srcWidth + "x" + srcHeight
                        + "    dest size " + dstWidth + "x" + dstHeight
                        + "   rotated " + isRotated
                        + "   ratio " + ratioX + "x" + ratioY
                        + "   samples " + samplesX + "x" + samplesY
                        + "   kernel scale " + kernelScaleX + "x" + kernelScaleY
        );

        String offsetXStr = glslFloat(offsetX);
        String offsetYStr = glslFloat(offsetY);
        String kernelScaleXStr = glslFloat(kernelScaleX);
        String kernelScaleYStr = glslFloat(kernelScaleY);
        String weightsumStr = glslFloat(weightsum);
        String pixelSizeXStr = glslFloat(1f / srcWidth);
        String pixelSizeYStr = glslFloat(1f / srcHeight);

        String textureHeader;
        String textureSampler;

        if (external) {
            textureHeader =
                    "#extension GL_OES_EGL_image_external : require\n" +
                            "uniform samplerExternalOES sTexture;\n";

            textureSampler =
                    "texture2D(sTexture, uv).rgb";
        } else {
            textureHeader =
                    "uniform sampler2D sTexture;\n";

            textureSampler =
                    "texture2D(sTexture, uv).rgb";
        }

        return textureHeader +
                "precision highp float;\n" +
                "varying vec2 vTextureCoord;\n" +
                "const float offsetX = " + offsetXStr + ";\n" +
                "const float offsetY = " + offsetYStr + ";\n" +
                "const float kernelScaleX = " + kernelScaleXStr + ";\n" +
                "const float kernelScaleY = " + kernelScaleYStr + ";\n" +
                "const float weightsum = " + weightsumStr + ";\n" +
                "const float pixelSizeX = " + pixelSizeXStr + ";\n" +
                "const float pixelSizeY = " + pixelSizeYStr + ";\n" +
                "void main() {\n" +
                "    vec3 accumulation = vec3(0.0);\n" +
                "    for (int i = 0; i < " + samplesX + "; ++i) {\n" +
                "        for (int j = 0; j < " + samplesY + "; ++j) {\n" +
                "            float x = (offsetX + float(i)) * kernelScaleX;\n" +
                "            float y = (offsetY + float(j)) * kernelScaleY;\n" +
                "            vec2 uv = vTextureCoord + vec2(\n" +
                "                    x * pixelSizeX,\n" +
                "                    y * pixelSizeY\n" +
                "            );\n" +
                "            accumulation += " + textureSampler + ";\n" +
                "        }\n" +
                "    }\n" +
                "    gl_FragColor = vec4(accumulation / weightsum, 1.0);\n" +
                "}\n";
    }


    public class ConversionCanceledException extends RuntimeException {

        public ConversionCanceledException() {
            super("canceled conversion");
        }
    }

    // Without these, codecs may run at real-time speed. Values follow Media3 Transformer's
    // DefaultEncoderFactory and DefaultDecoderFactory, including their device workarounds.
    private static void setEncoderOperatingRate(MediaFormat format) {
        if (Build.VERSION.SDK_INT < 25) {
            return;
        }
        format.setInteger(MediaFormat.KEY_PRIORITY, 1);
        if (Build.VERSION.SDK_INT == 26) {
            format.setInteger(MediaFormat.KEY_OPERATING_RATE, 30);
        } else if (Build.VERSION.SDK_INT >= 31 && Build.VERSION.SDK_INT <= 34 && isSocModel("SM8550", "SM7450", "SM6450", "SC9863A", "T612", "T606", "T603")) {
            // These encoders fail to configure with an operating rate close to Integer.MAX_VALUE.
            format.setInteger(MediaFormat.KEY_OPERATING_RATE, 1000);
        } else {
            format.setInteger(MediaFormat.KEY_OPERATING_RATE, Integer.MAX_VALUE);
        }
    }

    private static void setDecoderOperatingRate(MediaFormat format) {
        if (Build.VERSION.SDK_INT < 25) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 31 && isSocModel("s5e8835", "SA8155P")) {
            // These decoders fail to configure with an operating rate but no priority.
            format.setInteger(MediaFormat.KEY_PRIORITY, 1);
        }
        format.setInteger(MediaFormat.KEY_OPERATING_RATE, 10000);
    }

    private static boolean isSocModel(String... models) {
        if (Build.VERSION.SDK_INT < 31) {
            return false;
        }
        for (String model : models) {
            if (model.equals(Build.SOC_MODEL)) {
                return true;
            }
        }
        return false;
    }

    @NonNull
    private MediaCodec getDecoderByFormat(MediaFormat format) {
        if (format == null) {
            throw new RuntimeException("getDecoderByFormat: format is null");
        }
        ArrayList<String> types = new ArrayList<>();
        String mainType = format.getString(MediaFormat.KEY_MIME);
        types.add(mainType);
        if ("video/dolby-vision".equals(mainType)) {
            types.add("video/hevc");
            types.add("video/avc");
        }
        Exception exception = null;
        while (!types.isEmpty()) {
            try {
                String mime = types.remove(0);
                format.setString(MediaFormat.KEY_MIME, mime);
                return MediaCodec.createDecoderByType(mime);
            } catch (Exception e) {
                if (exception == null) {
                    exception = e;
                }
            }
        }
        throw new RuntimeException(exception);
    }

    public static class ConvertVideoParams {
        String videoPath;
        long videoOffset;
        File cacheFile;
        int rotationValue;
        boolean isSecret;
        int originalWidth, originalHeight;
        int resultWidth, resultHeight;
        int framerate;
        int bitrate;
        int originalBitrate;
        long startTime;
        long endTime;
        long avatarStartTime;
        boolean needCompress;
        long duration;
        MediaController.SavedFilterState savedFilterState;
        String paintPath;
        String blurPath;
        String messagePath;
        String messageVideoMaskPath;
        String backgroundPath;
        ArrayList<VideoEditedInfo.MediaEntity> mediaEntities;
        boolean isPhoto;
        MediaController.CropState cropState;
        boolean isRound;
        MediaController.VideoConvertorListener callback;
        Integer gradientTopColor;
        Integer gradientBottomColor;
        boolean muted;
        float volume;
        boolean isStory;
        StoryEntry.HDRInfo hdrInfo;
        public ArrayList<MixedSoundInfo> soundInfos = new ArrayList<MixedSoundInfo>();
        int account;
        boolean isDark;
        long wallpaperPeerId;
        boolean isSticker;
        CollageLayout collage;
        ArrayList<VideoEditedInfo.Part> collageParts;

        private ConvertVideoParams() {

        }

        public static ConvertVideoParams of(String videoPath, File cacheFile, long videoOffset,
                                            int rotationValue, boolean isSecret,
                                            int originalWidth, int originalHeight,
                                            int resultWidth, int resultHeight,
                                            int framerate, int bitrate, int originalBitrate,
                                            long startTime, long endTime, long avatarStartTime,
                                            boolean needCompress, long duration,
                                            MediaController.VideoConvertorListener callback,
                                            VideoEditedInfo info) {
            ConvertVideoParams params = new ConvertVideoParams();
            params.videoPath = videoPath;
            params.videoOffset = videoOffset;
            params.cacheFile = cacheFile;
            params.rotationValue = rotationValue;
            params.isSecret = isSecret;
            params.originalWidth = originalWidth;
            params.originalHeight = originalHeight;
            params.resultWidth = resultWidth;
            params.resultHeight = resultHeight;
            params.framerate = framerate;
            params.bitrate = bitrate;
            params.originalBitrate = originalBitrate;
            params.startTime = startTime;
            params.endTime = endTime;
            params.avatarStartTime = avatarStartTime;
            params.needCompress = needCompress;
            params.duration = duration;
            params.savedFilterState = info.filterState;
            params.paintPath = info.paintPath;
            params.blurPath = info.blurPath;
            params.mediaEntities = info.mediaEntities;
            params.isPhoto = info.isPhoto;
            params.cropState = info.cropState;
            params.isRound = info.roundVideo;
            params.callback = callback;
            params.gradientTopColor = info.gradientTopColor;
            params.gradientBottomColor = info.gradientBottomColor;
            params.muted = info.muted;
            params.volume = info.volume;
            params.isStory = info.isStory;
            params.hdrInfo = info.hdrInfo;
            params.isDark = info.isDark;
            params.wallpaperPeerId = info.wallpaperPeerId;
            params.account = info.account;
            params.messagePath = info.messagePath;
            params.messageVideoMaskPath = info.messageVideoMaskPath;
            params.backgroundPath = info.backgroundPath;
            params.isSticker = info.isSticker;
            params.collage = info.collage;
            params.collageParts = info.collageParts;
            return params;
        }
    }

    public static class MixedSoundInfo {

        final String audioFile;
        public float volume = 1f;
        public long audioOffset;
        public long startTime;
        public long duration;

        public MixedSoundInfo(String file) {
            this.audioFile = file;
        }
    }

}
