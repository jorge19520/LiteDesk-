package com.litedesk.app.audio;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;

import java.util.concurrent.LinkedBlockingQueue;

import io.github.jaredmdobson.OpusDecoder;

/**
 * Pure-Java Opus audio decoder (Concentus) -> Android API 19 AudioTrack.
 * Plays remote PC audio from RustDesk AudioFormat + AudioFrame messages.
 */
public class AudioPlayer {

    private static final int MAX_QUEUE_PACKETS = 25;
    private static final int MAX_FRAME_SAMPLES_PER_CH = 5760; // 120ms @ 48kHz

    private final Object lock = new Object();
    private final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<byte[]>();

    private volatile boolean running = false;
    private volatile boolean muted = false;
    private int sampleRate = 48000;
    private int channels = 2;

    private OpusDecoder decoder;
    private AudioTrack audioTrack;
    private Thread workerThread;

    public void setMuted(boolean muted) {
        this.muted = muted;
        if (muted) {
            queue.clear();
        }
    }

    public boolean isMuted() {
        return muted;
    }

    public void configure(int sampleRate, int channels) {
        int validRate = normalizeOpusSampleRate(sampleRate);
        int validCh = (channels == 1) ? 1 : 2;
        synchronized (lock) {
            if (running && this.sampleRate == validRate && this.channels == validCh && audioTrack != null) {
                return;
            }
            stopLocked();
            this.sampleRate = validRate;
            this.channels = validCh;
            startLocked();
        }
    }

    public void pushOpusFrame(byte[] opusPacket) {
        if (muted || opusPacket == null || opusPacket.length == 0) {
            return;
        }
        if (!running) {
            configure(sampleRate, channels);
        }
        while (queue.size() >= MAX_QUEUE_PACKETS) {
            queue.poll(); // drop stale audio to keep low latency
        }
        queue.offer(opusPacket);
    }

    public void release() {
        synchronized (lock) {
            stopLocked();
        }
    }

    @SuppressWarnings("deprecation")
    private void startLocked() {
        try {
            decoder = new OpusDecoder(sampleRate, channels);
            int channelCfg = (channels == 1)
                    ? AudioFormat.CHANNEL_OUT_MONO
                    : AudioFormat.CHANNEL_OUT_STEREO;
            int minBuf = AudioTrack.getMinBufferSize(
                    sampleRate, channelCfg, AudioFormat.ENCODING_PCM_16BIT);
            if (minBuf <= 0) {
                minBuf = sampleRate * channels * 2 / 10; // 100ms fallback
            }
            int bufSize = Math.max(minBuf * 2, sampleRate * channels * 2 / 15);
            audioTrack = new AudioTrack(
                    AudioManager.STREAM_MUSIC,
                    sampleRate,
                    channelCfg,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize,
                    AudioTrack.MODE_STREAM
            );
            audioTrack.play();
            running = true;

            final OpusDecoder dec = decoder;
            final AudioTrack track = audioTrack;
            final int ch = channels;
            workerThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    short[] pcm = new short[MAX_FRAME_SAMPLES_PER_CH * ch];
                    while (running) {
                        try {
                            byte[] packet = queue.take();
                            if (!running || muted) continue;
                            int samplesPerCh = dec.decode(
                                    packet, 0, packet.length,
                                    pcm, 0, MAX_FRAME_SAMPLES_PER_CH,
                                    false
                            );
                            if (samplesPerCh > 0 && running && !muted) {
                                track.write(pcm, 0, samplesPerCh * ch);
                            }
                        } catch (InterruptedException ie) {
                            break;
                        } catch (Throwable ignored) {
                            // Skip malformed packet without killing playback loop
                        }
                    }
                }
            }, "LiteDesk-Audio");
            workerThread.setPriority(Thread.MAX_PRIORITY);
            workerThread.start();
        } catch (Throwable ignored) {
            stopLocked();
        }
    }

    private void stopLocked() {
        running = false;
        queue.clear();
        if (workerThread != null) {
            workerThread.interrupt();
            workerThread = null;
        }
        if (audioTrack != null) {
            try {
                audioTrack.pause();
                audioTrack.flush();
                audioTrack.stop();
            } catch (Throwable ignored) {
            }
            try {
                audioTrack.release();
            } catch (Throwable ignored) {
            }
            audioTrack = null;
        }
        decoder = null;
    }

    public static int normalizeOpusSampleRate(int rate) {
        if (rate == 8000 || rate == 12000 || rate == 16000 || rate == 24000 || rate == 48000) {
            return rate;
        }
        return 48000;
    }
}
