package org.webrtc;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;

/** The emulator only has Android's software H.264 encoder, which the hardware factory skips. */
public final class BenchEncoders {
    private BenchEncoders() {}

    /** @param part encode a copy of 1/part the width and height. A phone has hardware for this work. Here the
     * processor does it, and everything else would have to wait: what is measured then is the encoder.
     * @param hold keep every picture this many ms, like a phone that is far too busy */
    public static VideoEncoderFactory create(EglBase.Context context, int part, long hold) {
        VideoEncoderFactory whole = create(context);
        if (part < 2 && hold == 0) return whole;
        return new VideoEncoderFactory() {
            @Override public VideoEncoder createEncoder(VideoCodecInfo codec) { return new Small(whole.createEncoder(codec), Math.max(part, 1), hold); }
            @Override public VideoCodecInfo[] getSupportedCodecs() { return whole.getSupportedCodecs(); }
        };
    }

    private static final class Small implements VideoEncoder {
        private final VideoEncoder inner;
        private final int part;
        private final long hold;
        private int width, height;
        Small(VideoEncoder inner, int part, long hold) { this.inner = inner; this.part = part; this.hold = hold; }
        private int cut(int side) { return side / part / 2 * 2; }

        @Override public VideoCodecStatus initEncode(Settings all, Callback callback) {
            width = all.width;
            height = all.height;
            return inner.initEncode(new Settings(all.numberOfCores, cut(width), cut(height), all.startBitrate, all.maxFramerate,
                all.numberOfSimulcastStreams, all.automaticResizeOn, all.capabilities), (image, info) -> {
                    image.retain();
                    EncodedImage named = EncodedImage.builder().setBuffer(image.buffer, image::release).setEncodedWidth(width).setEncodedHeight(height)
                        .setCaptureTimeNs(image.captureTimeNs).setRotation(image.rotation).setFrameType(image.frameType).setQp(image.qp).createEncodedImage();
                    callback.onEncodedFrame(named, info);
                    named.release();
                });
        }
        @Override public VideoCodecStatus encode(VideoFrame frame, EncodeInfo info) {
            if (hold > 0) android.os.SystemClock.sleep(hold);
            VideoFrame.Buffer from = frame.getBuffer();
            VideoFrame small = new VideoFrame(from.cropAndScale(0, 0, from.getWidth(), from.getHeight(), cut(width), cut(height)),
                frame.getRotation(), frame.getTimestampNs());
            try { return inner.encode(small, info); } finally { small.release(); }
        }
        @Override public VideoCodecStatus release() { return inner.release(); }
        @Override public VideoCodecStatus setRateAllocation(BitrateAllocation bitrate, int fps) { return inner.setRateAllocation(bitrate, fps); }
        @Override public VideoCodecStatus setRates(RateControlParameters rates) { return inner.setRates(rates); }
        @Override public ScalingSettings getScalingSettings() { return inner.getScalingSettings(); }
        @Override public String getImplementationName() { return inner.getImplementationName(); }
        @Override public EncoderInfo getEncoderInfo() { return inner.getEncoderInfo(); }
    }

    private static VideoEncoderFactory create(EglBase.Context context) {
        VideoEncoderFactory hardware = new HardwareVideoEncoderFactory(context, false, false);
        for (VideoCodecInfo codec : hardware.getSupportedCodecs()) if (codec.name.equals("H264")) return hardware;
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.ALL_CODECS).getCodecInfos()) {
            if (!info.isEncoder() || !MediaCodecUtils.codecSupportsType(info, VideoCodecMimeType.H264)) continue;
            MediaCodecInfo.CodecCapabilities able = info.getCapabilitiesForType(VideoCodecMimeType.H264.mimeType());
            Integer surface = MediaCodecUtils.selectColorFormat(MediaCodecUtils.TEXTURE_COLOR_FORMATS, able);
            Integer yuv = MediaCodecUtils.selectColorFormat(MediaCodecUtils.ENCODER_COLOR_FORMATS, able);
            if (yuv == null) continue;
            String name = info.getName();
            return new VideoEncoderFactory() {
                @Override public VideoEncoder createEncoder(VideoCodecInfo codec) {
                    return new HardwareVideoEncoder(new MediaCodecWrapperFactoryImpl(), name, VideoCodecMimeType.H264,
                        surface, yuv, codec.params, 3600, 0, new BaseBitrateAdjuster(), (EglBase14.Context) context);
                }
                @Override public VideoCodecInfo[] getSupportedCodecs() {
                    return new VideoCodecInfo[] {new VideoCodecInfo("H264",
                        MediaCodecUtils.getCodecProperties(VideoCodecMimeType.H264, false), java.util.List.of())};
                }
            };
        }
        return hardware;
    }
}
