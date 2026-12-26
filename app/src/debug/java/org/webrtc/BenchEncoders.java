package org.webrtc;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;

/** The emulator only has Android's software H.264 encoder, which the hardware factory skips. */
public final class BenchEncoders {
    private BenchEncoders() {}

    public static VideoEncoderFactory create(EglBase.Context context) {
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
