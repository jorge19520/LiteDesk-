package com.litedesk.app.video;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Hardware-accelerated Android API 19 MediaCodec video decoder for RustDesk streams.
 * Supports H.264 (OMX.rk.video_decoder.avc), VP8 (OMX.google.vp8.decoder), and VP9.
 */
public class VideoDecoder {

    public interface StatsListener {
        void onFirstFrameRendered();
        void onVideoStats(String codecLabel, int width, int height, int fps);
        void onDecoderError(String message);
    }

    private final Object lock = new Object();
    private Surface surface;
    private MediaCodec codec;
    private String activeMime;
    private int width = 1280;
    private int height = 720;
    private byte[] lastSps;
    private byte[] lastPps;
    private boolean configured = false;
    private boolean waitingForKeyFrame = true;
    private volatile boolean renderedOnCurrentSurface = false;

    private final StatsListener statsListener;
    private int framesThisSecond = 0;
    private long lastStatsTimeMs = System.currentTimeMillis();

    public VideoDecoder(StatsListener statsListener) {
        this.statsListener = statsListener;
    }

    public void setSurface(Surface surface) {
        synchronized (lock) {
            if (this.surface != surface) {
                releaseLocked();
                this.surface = surface;
                this.waitingForKeyFrame = true;
                this.renderedOnCurrentSurface = false;
            }
        }
    }

    public boolean hasRenderedOnCurrentSurface() {
        return renderedOnCurrentSurface;
    }

    public void resetStreamState() {
        synchronized (lock) {
            releaseLocked();
            this.activeMime = null;
            this.lastSps = null;
            this.lastPps = null;
            this.waitingForKeyFrame = true;
            this.renderedOnCurrentSurface = false;
        }
    }

    public void setRemoteSize(int width, int height) {
        synchronized (lock) {
            if (width > 0 && height > 0 && (this.width != width || this.height != height)) {
                this.width = width;
                this.height = height;
                if (configured && !"video/avc".equals(activeMime)) {
                    releaseLocked();
                    waitingForKeyFrame = true;
                }
            }
        }
    }

    public void decodeFrame(String mime, byte[] data, boolean isKey, long ptsUs) {
        if (data == null || data.length == 0) {
            return;
        }
        synchronized (lock) {
            if (surface == null || !surface.isValid()) {
                return;
            }
            if (activeMime != null && !activeMime.equals(mime)) {
                releaseLocked();
                waitingForKeyFrame = true;
            }

            if ("video/avc".equals(mime)) {
                handleH264Frame(data, isKey, ptsUs);
            } else {
                handleGenericFrame(mime, data, isKey, ptsUs);
            }
        }
    }

    private void handleH264Frame(byte[] data, boolean isKey, long ptsUs) {
        List<byte[]> nals = splitAnnexBNals(data);
        byte[] sps = null;
        byte[] pps = null;
        boolean hasIdr = isKey;

        for (byte[] nal : nals) {
            int headerIdx = startCodeLen(nal);
            if (headerIdx < nal.length) {
                int nalType = nal[headerIdx] & 0x1F;
                if (nalType == 7) {
                    sps = nal;
                } else if (nalType == 8) {
                    pps = nal;
                } else if (nalType == 5) {
                    hasIdr = true;
                }
            }
        }

        boolean spsChanged = (sps != null && !Arrays.equals(sps, lastSps))
                || (pps != null && !Arrays.equals(pps, lastPps));

        if (!configured || spsChanged) {
            if (sps != null) lastSps = sps;
            if (pps != null) lastPps = pps;
            if (lastSps == null || lastPps == null) {
                // Wait for SPS/PPS on keyframe before configuring KitKat OMX decoder
                return;
            }
            if (!configureDecoder("video/avc", lastSps, lastPps)) {
                return;
            }
            waitingForKeyFrame = true;
        }

        if (waitingForKeyFrame) {
            if (!hasIdr) {
                return;
            }
            waitingForKeyFrame = false;
        }

        feedDecoder(data, ptsUs, hasIdr);
    }

    private void handleGenericFrame(String mime, byte[] data, boolean isKey, long ptsUs) {
        if (!configured) {
            if (!isKey && waitingForKeyFrame) {
                return;
            }
            if (!configureDecoder(mime, null, null)) {
                return;
            }
            waitingForKeyFrame = false;
        }
        feedDecoder(data, ptsUs, isKey);
    }

    private boolean configureDecoder(String mime, byte[] csd0, byte[] csd1) {
        releaseLocked();
        try {
            MediaFormat format = MediaFormat.createVideoFormat(mime, width, height);
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(width * height, 1024 * 1024));
            if (csd0 != null) {
                format.setByteBuffer("csd-0", ByteBuffer.wrap(csd0));
            }
            if (csd1 != null) {
                format.setByteBuffer("csd-1", ByteBuffer.wrap(csd1));
            }

            MediaCodec mc = null;
            if ("video/avc".equals(mime)) {
                try {
                    mc = MediaCodec.createByCodecName("OMX.rk.video_decoder.avc");
                } catch (Throwable ignored) {
                    mc = null;
                }
            }
            if (mc == null) {
                mc = MediaCodec.createDecoderByType(mime);
            }
            mc.configure(format, surface, null, 0);
            mc.start();
            this.codec = mc;
            this.activeMime = mime;
            this.configured = true;
            return true;
        } catch (Throwable t) {
            releaseLocked();
            if (statsListener != null) {
                statsListener.onDecoderError("MediaCodec (" + mime + "): " + t.getMessage());
            }
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private void feedDecoder(byte[] data, long ptsUs, boolean isKey) {
        if (codec == null) {
            return;
        }
        try {
            ByteBuffer[] inputBuffers = codec.getInputBuffers();
            int inIdx = codec.dequeueInputBuffer(15000);
            if (inIdx >= 0) {
                ByteBuffer buf = inputBuffers[inIdx];
                buf.clear();
                if (buf.capacity() < data.length) {
                    // Frame larger than decoder input buffer; drop safely
                    codec.queueInputBuffer(inIdx, 0, 0, ptsUs, 0);
                } else {
                    buf.put(data);
                    int flags = isKey ? MediaCodec.BUFFER_FLAG_SYNC_FRAME : 0;
                    codec.queueInputBuffer(inIdx, 0, data.length, ptsUs, flags);
                }
            }

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean renderedInThisCall = false;
            int tryAgainLimit = !renderedOnCurrentSurface ? 4 : 0;
            int tryAgainCount = 0;
            while (true) {
                long timeoutUs = (!renderedOnCurrentSurface && !renderedInThisCall) ? 20000L : 0L;
                int outIdx = codec.dequeueOutputBuffer(info, timeoutUs);
                if (outIdx >= 0) {
                    codec.releaseOutputBuffer(outIdx, true);
                    renderedInThisCall = true;
                    recordRenderedFrame();
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat outFmt = codec.getOutputFormat();
                    if (outFmt.containsKey(MediaFormat.KEY_WIDTH)) {
                        width = outFmt.getInteger(MediaFormat.KEY_WIDTH);
                    }
                    if (outFmt.containsKey(MediaFormat.KEY_HEIGHT)) {
                        height = outFmt.getInteger(MediaFormat.KEY_HEIGHT);
                    }
                } else if (outIdx == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) {
                    codec.getOutputBuffers();
                } else {
                    if (!renderedOnCurrentSurface && !renderedInThisCall && tryAgainCount < tryAgainLimit) {
                        tryAgainCount++;
                        continue;
                    }
                    break;
                }
            }
        } catch (Throwable t) {
            if (statsListener != null) {
                statsListener.onDecoderError("Decode err: " + t.getMessage());
            }
            releaseLocked();
            waitingForKeyFrame = true;
        }
    }

    private void recordRenderedFrame() {
        if (!renderedOnCurrentSurface) {
            renderedOnCurrentSurface = true;
            if (statsListener != null) {
                statsListener.onFirstFrameRendered();
            }
        }
        framesThisSecond++;
        long now = System.currentTimeMillis();
        if (now - lastStatsTimeMs >= 1000) {
            int fps = framesThisSecond;
            framesThisSecond = 0;
            lastStatsTimeMs = now;
            if (statsListener != null) {
                String label = "video/avc".equals(activeMime) ? "H.264"
                        : "video/x-vnd.on2.vp8".equals(activeMime) ? "VP8"
                        : "video/x-vnd.on2.vp9".equals(activeMime) ? "VP9" : activeMime;
                statsListener.onVideoStats(label, width, height, fps);
            }
        }
    }

    public void release() {
        synchronized (lock) {
            releaseLocked();
            this.surface = null;
        }
    }

    private void releaseLocked() {
        configured = false;
        if (codec != null) {
            try {
                codec.stop();
            } catch (Throwable ignored) {
            }
            try {
                codec.release();
            } catch (Throwable ignored) {
            }
            codec = null;
        }
    }

    private static int startCodeLen(byte[] nal) {
        if (nal.length >= 4 && nal[0] == 0 && nal[1] == 0 && nal[2] == 0 && nal[3] == 1) {
            return 4;
        }
        if (nal.length >= 3 && nal[0] == 0 && nal[1] == 0 && nal[2] == 1) {
            return 3;
        }
        return 0;
    }

    /**
     * Splits an Annex-B H.264 buffer into individual NAL units (each retaining its start code).
     */
    public static List<byte[]> splitAnnexBNals(byte[] data) {
        List<byte[]> nals = new ArrayList<byte[]>();
        int start = -1;
        int i = 0;
        int n = data.length;
        while (i < n - 2) {
            boolean sc4 = (i + 3 < n && data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 0 && data[i + 3] == 1);
            boolean sc3 = (!sc4 && data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1);
            if (sc4 || sc3) {
                if (start >= 0 && i > start) {
                    nals.add(Arrays.copyOfRange(data, start, i));
                }
                start = i;
                i += sc4 ? 4 : 3;
            } else {
                i++;
            }
        }
        if (start >= 0 && start < n) {
            nals.add(Arrays.copyOfRange(data, start, n));
        }
        return nals;
    }
}
