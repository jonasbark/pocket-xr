package com.hayeco.flipspaces.mac;

import android.os.Process;
import android.os.SystemClock;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Receives packetised video over UDP (see Udp.swift on the agent): reassembles frames, rebuilds
 * lost packets from the interleaved XOR parity, delivers frames strictly in order, and declares a
 * frame lost (-> keyframe request over TCP) if it can't be completed within LOSS_DEADLINE_MS.
 * Registers its socket with the agent (token) and keeps the mapping alive.
 */
final class UdpReceiver {
    interface Sink {
        void onFrame(int windowId, boolean keyframe, long ptsUs, byte[] data, int offset, int length);
        void onFrameLost(int windowId);
        void onAck(long highestPacketSeq, long receivedPackets);
    }

    static final int HEADER = 32;
    /** Data bytes per packet; announced by the agent (smaller over Tailscale's 1280 MTU). */
    private final int PAYLOAD;
    private static final int KIND_DATA = 1, KIND_PARITY = 2, KIND_REGISTER = 0x10;
    /** How long to wait for a frame's missing packets once newer data arrived (profile: jitter). */
    volatile long lossDeadlineMs = 40;

    private final DatagramSocket socket;
    private final InetSocketAddress agent;
    private final long token;
    private final Sink sink;
    private volatile boolean running = true;
    private volatile boolean active;
    private final Map<Integer, Reassembler> windows = new HashMap<>(); // receiver thread only

    // stats
    volatile long packets, recovered, lostFrames, bytes;

    private long highestSeq = -1, ackedSeq = -1;
    private long lastAckMs, lastRegisterMs, lastSweepMs;
    /** UDP_ACK at most this often: plenty for delay-based flow control, ~60 % fewer uplink messages than 8 ms. */
    volatile long ackIntervalMs = 15;

    /** The connection's keys from pairing: every packet is sealed (SecureChannel.Keys.openPacket). Null: plain packets. */
    private final SecureChannel.Keys keys;
    private final byte[] opened = new byte[2048];

    UdpReceiver(String host, int port, int payloadSize, long token, SecureChannel.Keys keys, Sink sink) throws IOException {
        this.PAYLOAD = payloadSize;
        this.keys = keys;
        this.agent = new InetSocketAddress(host, port);
        this.token = token;
        this.sink = sink;
        socket = new DatagramSocket();
        socket.setReceiveBufferSize(8 << 20);
        socket.setTrafficClass(0xA0); // DSCP CS5: video
        socket.setSoTimeout(10);
    }

    void start() {
        new Thread(this::run, "wc-udp").start();
    }

    void setActive() {
        active = true;
    }

    boolean isActive() {
        return active;
    }

    void close() {
        running = false;
        socket.close();
    }

    private static final long QUIET_AFTER_MS = 300;
    private static final int QUIET_WAIT_MS = 100;
    private long lastPacketMs;
    private int waitMs = 10;

    private void run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY);
        byte[] buf = new byte[2048];
        DatagramPacket p = new DatagramPacket(buf, buf.length);
        while (running) {
            long now = SystemClock.uptimeMillis();
            if (now - lastRegisterMs >= (active ? 1000 : 150)) register(now);
            Reassembler touched = null;
            try {
                // Pocket XR (battery): the 10 ms wait is for the loss deadlines of frames in flight. With none, and no
                // packet for a while (a still window sends nothing), waiting longer saves 100 wake-ups a second per
                // Mac; a packet still ends the wait at once.
                boolean quiet = now - lastPacketMs > QUIET_AFTER_MS;
                if (quiet) for (Reassembler r : windows.values()) if (!r.partials.isEmpty()) { quiet = false; break; }
                int wait = quiet ? QUIET_WAIT_MS : 10;
                if (wait != waitMs) { waitMs = wait; socket.setSoTimeout(wait); }
                p.setLength(buf.length);
                socket.receive(p);
                lastPacketMs = SystemClock.uptimeMillis();
                if (keys == null) {
                    touched = handle(buf, p.getLength(), lastPacketMs);
                } else {
                    // A packet that doesn't open (forged, or from before a reconnect) is dropped like a lost one.
                    int n = keys.openPacket(buf, p.getLength(), opened);
                    if (n > 0) touched = handle(opened, n, lastPacketMs);
                }
            } catch (SocketTimeoutException ignored) {
                // housekeeping below
            } catch (IOException e) {
                if (!running) break;
            }
            now = SystemClock.uptimeMillis();
            // Deliver for the window that just got a packet; sweep all windows (loss deadlines)
            // only every few ms instead of after every packet.
            if (touched != null) touched.deliver(now);
            if (now - lastSweepMs >= 5) {
                lastSweepMs = now;
                for (Reassembler r : windows.values()) r.deliver(now);
            }
            if (highestSeq >= 0 && highestSeq != ackedSeq && now - lastAckMs >= ackIntervalMs) {
                lastAckMs = now;
                ackedSeq = highestSeq;
                sink.onAck(highestSeq, packets);
            }
        }
    }

    private void register(long now) {
        lastRegisterMs = now;
        byte[] b = new byte[9];
        b[0] = KIND_REGISTER;
        for (int i = 0; i < 8; i++) b[1 + i] = (byte) (token >>> (56 - 8 * i));
        try {
            socket.send(new DatagramPacket(b, b.length, agent));
        } catch (IOException ignored) { }
    }

    private static int u16(byte[] b, int o) { return (b[o] & 0xFF) << 8 | (b[o + 1] & 0xFF); }

    private static long u32(byte[] b, int o) {
        return ((long) (b[o] & 0xFF) << 24) | ((b[o + 1] & 0xFF) << 16) | ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF);
    }

    private static long u64(byte[] b, int o) { return u32(b, o) << 32 | u32(b, o + 4); }

    private Reassembler handle(byte[] b, int len, long now) {
        if (len < HEADER) return null;
        int kind = b[0] & 0xFF;
        if (kind != KIND_DATA && kind != KIND_PARITY) return null;
        packets++;
        bytes += len + 28;
        long seq = u32(b, 1);
        if (seq > highestSeq) highestSeq = seq;
        int windowId = (int) u32(b, 5);
        long frameSeq = u32(b, 9);
        int index = u16(b, 13), k = u16(b, 15), m = u16(b, 17);
        boolean key = (b[19] & 1) != 0;
        long pts = u64(b, 20);
        int length = (int) u32(b, 28);
        Reassembler r = windows.get(windowId);
        if (r == null) {
            r = new Reassembler(windowId);
            windows.put(windowId, r);
        }
        r.add(kind, frameSeq, index, k, m, key, pts, length, b, HEADER, len - HEADER, now);
        return r;
    }

    private final class Partial {
        final int k, m, length;
        final boolean key;
        final long pts, firstMs;
        final byte[] data;
        final boolean[] have;
        final byte[][] parity;
        int haveCount;
        boolean complete;

        Partial(int k, int m, boolean key, long pts, int length, long now) {
            this.k = k;
            this.m = m;
            this.key = key;
            this.pts = pts;
            this.length = length;
            this.firstMs = now;
            data = new byte[length];
            have = new boolean[k];
            parity = new byte[m][];
        }
    }

    private final class Reassembler {
        final int windowId;
        final TreeMap<Long, Partial> partials = new TreeMap<>();
        long nextSeq = -1;
        boolean needKey = true;
        long stallSinceMs = -1;
        long lastLossReportMs;

        Reassembler(int windowId) {
            this.windowId = windowId;
        }

        void add(int kind, long frameSeq, int index, int k, int m, boolean key, long pts, int length,
                 byte[] b, int off, int len, long now) {
            if (nextSeq >= 0 && frameSeq < nextSeq) {
                // Late/duplicate packets of delivered frames (e.g. parity of a frame already complete
                // from its data packets) are normal. A keyframe far behind means the agent restarted
                // this stream (sequence starts over): resync.
                if (!key || nextSeq - frameSeq <= 32) return;
                partials.clear();
                needKey = true;
                nextSeq = -1;
            }
            Partial f = partials.get(frameSeq);
            if (f == null) {
                if (k <= 0 || m <= 0 || length <= 0 || length > (64 << 20)
                        || k != (length + PAYLOAD - 1) / PAYLOAD) return;
                f = new Partial(k, m, key, pts, length, now);
                partials.put(frameSeq, f);
                if (partials.size() > 240) partials.pollFirstEntry();
            }
            if (f.complete) return;
            if (kind == KIND_DATA) {
                if (index >= f.k || f.have[index]) return;
                int start = index * PAYLOAD;
                int size = Math.min(len, f.length - start);
                if (size < 0) return;
                System.arraycopy(b, off, f.data, start, size);
                f.have[index] = true;
                f.haveCount++;
            } else {
                if (index >= f.m || f.parity[index] != null) return;
                f.parity[index] = Arrays.copyOfRange(b, off, off + len);
            }
            if (f.haveCount < f.k) recover(f);
            if (f.haveCount == f.k) f.complete = true;
        }

        /** Parity j = XOR of data packets i ≡ j (mod m): rebuild a class's single missing packet. */
        private void recover(Partial f) {
            for (int j = 0; j < f.m; j++) {
                byte[] par = f.parity[j];
                if (par == null) continue;
                int missing = -1, count = 0;
                for (int i = j; i < f.k; i += f.m) {
                    if (!f.have[i]) {
                        missing = i;
                        if (++count > 1) break;
                    }
                }
                if (count != 1) continue;
                int start = missing * PAYLOAD;
                int size = Math.min(PAYLOAD, f.length - start);
                int n = Math.min(size, par.length);
                System.arraycopy(par, 0, f.data, start, n);
                if (n < size) Arrays.fill(f.data, start + n, start + size, (byte) 0);
                for (int i = j; i < f.k; i += f.m) {
                    if (i == missing) continue;
                    int s = i * PAYLOAD;
                    int lim = Math.min(Math.min(PAYLOAD, f.length - s), size);
                    for (int x = 0; x < lim; x++) f.data[start + x] ^= f.data[s + x];
                }
                f.have[missing] = true;
                f.haveCount++;
                recovered++;
            }
        }

        void deliver(long now) {
            while (true) {
                if (needKey) {
                    Long keySeq = null;
                    for (Map.Entry<Long, Partial> e : partials.entrySet()) {
                        if (e.getValue().complete && e.getValue().key) {
                            keySeq = e.getKey();
                            break;
                        }
                    }
                    if (keySeq == null) return;
                    partials.headMap(keySeq, false).clear();
                    emit(partials.pollFirstEntry().getValue());
                    needKey = false;
                    nextSeq = keySeq + 1;
                    stallSinceMs = -1;
                    continue;
                }
                Partial f = partials.get(nextSeq);
                if (f != null && f.complete) {
                    partials.remove(nextSeq);
                    emit(f);
                    nextSeq++;
                    stallSinceMs = -1;
                    continue;
                }
                // Stuck on nextSeq: newer data exists (the agent sends frames in order, so nextSeq's
                // missing packets aren't coming), or its tail has been missing for a while.
                boolean newer = partials.higherKey(nextSeq) != null;
                long deadline = lossDeadlineMs;
                boolean staleTail = f != null && now - f.firstMs > 2 * deadline;
                if (!newer && !staleTail) {
                    stallSinceMs = -1;
                    return;
                }
                if (stallSinceMs < 0) stallSinceMs = now;
                if (now - stallSinceMs < deadline && !staleTail) return;
                lostFrames++;
                needKey = true;
                stallSinceMs = -1;
                partials.headMap(nextSeq, true).clear();
                if (now - lastLossReportMs > 100) {
                    lastLossReportMs = now;
                    sink.onFrameLost(windowId);
                }
            }
        }

        private void emit(Partial f) {
            sink.onFrame(windowId, f.key, f.pts, f.data, 0, f.length);
        }
    }
}
