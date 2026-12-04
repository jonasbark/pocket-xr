package com.hayeco.flipspaces.mac;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.util.Log;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;

/**
 * H.264 Annex-B decoder in MediaCodec async mode: input is queued the moment both a frame and a
 * codec buffer are available (no polling), output is rendered immediately.
 * With adaptive playback, resolution changes happen in-stream (new SPS) without recreating the codec.
 */
public final class Decoder {
    private static final String TAG = "FlipSpaces/Mac";
    private static final int MAX_W = 3840, MAX_H = 2160;

    private static final class Frame {
        final byte[] data;
        final int offset, length;
        final long ptsUs;
        Frame(byte[] data, int offset, int length, long ptsUs) {
            this.data = data;
            this.offset = offset;
            this.length = length;
            this.ptsUs = ptsUs;
        }
    }

    private final Object lock = new Object();
    private final ArrayDeque<Integer> freeInputs = new ArrayDeque<>();
    private final ArrayDeque<Frame> pending = new ArrayDeque<>();
    private final Runnable onError;
    private MediaCodec codec;
    private HandlerThread thread;
    private boolean adaptive;
    private boolean waitingForKeyframe = true;

    // stats (read by the UI once per second)
    volatile int framesOut;
    volatile long bytesIn;
    volatile double latencyUs;
    /** Split of latencyUs: Mac capture -> arrival here, and arrival -> decoder output. */
    volatile double networkUs, decodeUs;
    private final java.util.HashMap<Long, Long> arrivals = new java.util.HashMap<>(); // pts -> arrival (lock)
    /** Agent-clock timestamp of the newest frame sent to the display (scroll prediction). */
    volatile long lastRenderedPtsUs;
    private String mime = MediaFormat.MIMETYPE_VIDEO_AVC;

    static String mimeFor(int codec) {
        return codec == Connection.CODEC_HEVC ? MediaFormat.MIMETYPE_VIDEO_HEVC : MediaFormat.MIMETYPE_VIDEO_AVC;
    }

    String mime() {
        return mime;
    }

    Decoder(Runnable onError) {
        this.onError = onError;
    }

    boolean isRunning() {
        synchronized (lock) {
            return codec != null;
        }
    }

    /** New stream size. Returns true if handled in-stream (no restart needed). */
    boolean resize(int width, int height) {
        synchronized (lock) {
            if (codec == null || !adaptive || width > MAX_W || height > MAX_H) return false;
            waitingForKeyframe = true; // the agent sends a keyframe with the new SPS
            pending.clear();
            return true;
        }
    }

    void start(Surface surface, int width, int height, String mime) {
        stop();
        this.mime = mime;
        HandlerThread t = new HandlerThread("wc-decoder", Process.THREAD_PRIORITY_URGENT_DISPLAY);
        t.start();
        MediaCodec c = null;
        try {
            c = MediaCodec.createDecoderByType(mime);
            boolean adaptivePlayback = c.getCodecInfo().getCapabilitiesForType(mime)
                    .isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_AdaptivePlayback);
            c.setCallback(callback, new Handler(t.getLooper()));
            try {
                c.configure(format(mime, width, height, adaptivePlayback, true), surface, null, 0);
            } catch (Exception e) {
                Log.w(TAG, "low-latency configure failed, retrying plain", e);
                c.reset();
                c.setCallback(callback, new Handler(t.getLooper()));
                c.configure(format(mime, width, height, adaptivePlayback, false), surface, null, 0);
            }
            synchronized (lock) {
                codec = c;
                thread = t;
                adaptive = adaptivePlayback;
                waitingForKeyframe = true;
                freeInputs.clear();
                pending.clear();
            }
            c.start();
        } catch (Exception e) {
            Log.e(TAG, "decoder start failed", e);
            if (c != null) c.release();
            t.quitSafely();
            synchronized (lock) {
                codec = null;
                thread = null;
            }
        }
    }

    private static MediaFormat format(String mime, int w, int h, boolean adaptive, boolean lowLatency) {
        MediaFormat f = MediaFormat.createVideoFormat(mime, w, h);
        if (adaptive) {
            f.setInteger(MediaFormat.KEY_MAX_WIDTH, MAX_W);
            f.setInteger(MediaFormat.KEY_MAX_HEIGHT, MAX_H);
        }
        f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(2 << 20, MAX_W * MAX_H / 2));
        if (lowLatency) {
            f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
            f.setInteger(MediaFormat.KEY_PRIORITY, 0);
            // Qualcomm: output frames in decode order, no reorder buffering.
            f.setInteger("vendor.qti-ext-dec-low-latency.enable", 1);
            f.setInteger("vendor.qti-ext-dec-picture-order.enable", 1);
        }
        return f;
    }

    void stop() {
        MediaCodec c;
        HandlerThread t;
        synchronized (lock) {
            c = codec;
            t = thread;
            codec = null;
            thread = null;
            freeInputs.clear();
            pending.clear();
        }
        // Release outside the lock: callbacks that race in see codec == null and bail.
        if (c != null) {
            try { c.release(); } catch (Exception ignored) { }
        }
        if (t != null) t.quitSafely();
    }

    /** Switch rendering to another surface without restarting the codec. */
    boolean setOutputSurface(Surface surface) {
        synchronized (lock) {
            if (codec == null) return false;
            try {
                codec.setOutputSurface(surface);
                return true;
            } catch (Exception e) {
                Log.w(TAG, "setOutputSurface failed", e);
                return false;
            }
        }
    }

    /** Called from the network thread. Returns false if a keyframe is needed. */
    boolean feed(byte[] data, int offset, int length, boolean keyframe, long ptsUs) {
        synchronized (lock) {
            if (codec == null) return true; // not ready; a keyframe is requested on start
            bytesIn += length;
            long nowUs = ClockSync.nowUs();
            if (arrivals.size() > 120) arrivals.clear();
            arrivals.put(ptsUs, nowUs);
            if (ClockSync.valid) {
                long net = ClockSync.ageUs(ptsUs);
                if (net > 0 && net < 5_000_000) networkUs = networkUs == 0 ? net : networkUs * 0.9 + net * 0.1;
            }
            if (waitingForKeyframe) {
                if (!keyframe) return false;
                waitingForKeyframe = false;
                pending.clear();
            }
            if (pending.size() > 10) { // decoder can't keep up: resync on a keyframe
                pending.clear();
                waitingForKeyframe = true;
                return false;
            }
            Integer index = freeInputs.poll();
            if (index != null) queueLocked(index, data, offset, length, ptsUs);
            else pending.add(new Frame(data, offset, length, ptsUs));
            return true;
        }
    }

    private void queueLocked(int index, byte[] data, int offset, int length, long ptsUs) {
        try {
            ByteBuffer buf = codec.getInputBuffer(index);
            if (buf == null || length > buf.capacity()) {
                codec.queueInputBuffer(index, 0, 0, ptsUs, 0);
                waitingForKeyframe = true;
                return;
            }
            buf.clear();
            buf.put(data, offset, length); // the only copy: socket array -> codec buffer
            codec.queueInputBuffer(index, 0, length, ptsUs, 0);
        } catch (IllegalStateException e) {
            Log.w(TAG, "queueInputBuffer failed", e);
        }
    }

    private final MediaCodec.Callback callback = new MediaCodec.Callback() {
        @Override public void onInputBufferAvailable(MediaCodec mc, int index) {
            synchronized (lock) {
                if (mc != codec) return;
                Frame f = pending.poll();
                if (f == null) freeInputs.add(index);
                else queueLocked(index, f.data, f.offset, f.length, f.ptsUs);
            }
        }

        @Override public void onOutputBufferAvailable(MediaCodec mc, int index, MediaCodec.BufferInfo info) {
            synchronized (lock) {
                if (mc != codec) return;
                try {
                    // Timestamped release: if the display can't show every frame (producer at the
                    // refresh rate, or faster), SurfaceFlinger drops stale frames instead of queueing
                    // them, so the decoder never stalls behind a full BufferQueue (latency stays ~1 frame).
                    mc.releaseOutputBuffer(index, System.nanoTime());
                } catch (IllegalStateException e) {
                    return;
                }
            }
            framesOut++;
            lastRenderedPtsUs = info.presentationTimeUs;
            Long arrived;
            synchronized (lock) { arrived = arrivals.remove(info.presentationTimeUs); }
            if (arrived != null) {
                long dec = ClockSync.nowUs() - arrived;
                if (dec >= 0 && dec < 5_000_000) decodeUs = decodeUs == 0 ? dec : decodeUs * 0.9 + dec * 0.1;
            }
            if (ClockSync.valid) {
                long age = ClockSync.ageUs(info.presentationTimeUs);
                if (age > 0 && age < 5_000_000) latencyUs = latencyUs == 0 ? age : latencyUs * 0.9 + age * 0.1;
            }
        }

        @Override public void onError(MediaCodec mc, MediaCodec.CodecException e) {
            Log.e(TAG, "decoder error", e);
            synchronized (lock) {
                if (mc != codec) return;
            }
            onError.run();
        }

        @Override public void onOutputFormatChanged(MediaCodec mc, MediaFormat format) { }
    };
}
