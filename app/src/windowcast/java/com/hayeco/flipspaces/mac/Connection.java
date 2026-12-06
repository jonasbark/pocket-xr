package com.hayeco.flipspaces.mac;

import android.os.SystemClock;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** TCP link to the Mac agent. See PROTOCOL.md. Callbacks arrive on the reader thread. */
public final class Connection {
    static final int LIST = 0x01, SUBSCRIBE = 0x02, UNSUBSCRIBE = 0x03, MOUSE = 0x04, TEXT = 0x05,
            KEY = 0x06, RESIZE = 0x07, KEYFRAME = 0x08, VIEWPORT = 0x09, PAUSE = 0x0A, PING = 0x0B, ACK = 0x0C,
            HELLO = 0x0D, REFRESH = 0x0E, UDP_ACK = 0x0F, PROFILE = 0x10, CLOSE_WINDOW = 0x11,
            LIST_APPS = 0x12, LAUNCH = 0x13, KEY_EVENT = 0x14;
    static final int WINDOWS = 0x81, CONFIG = 0x82, FRAME = 0x83, CLOSED = 0x84, PONG = 0x85,
            UDP_READY = 0x86, UDP_ACTIVE = 0x87, AGENT_INFO = 0x88, APPS = 0x89, AUDIO_FORMAT = 0x8A, AUDIO = 0x8B;
    /** KEY_EVENT phases: a key pressed, let go, or auto-repeated while held. */
    static final int KEY_DOWN = 1, KEY_UP = 2, KEY_REPEAT = 3;
    /** How long the agent may take to answer the pairing; with Allow to click on the Mac, much longer. */
    private static final int PAIR_REPLY_MS = 6000, PAIR_ALLOW_MS = 120_000;

    /** Network profiles (see Profile.swift on the agent). */
    static final int NET_LAN = 0, NET_REMOTE_WIFI = 1, NET_CELLULAR = 2;
    static final int FLAG_DATA_SAVER = 1;

    static final int CAP_HEVC = 1, CAP_UDP = 2, CAP_AUDIO = 4;
    static final int CODEC_H264 = 0, CODEC_HEVC = 1;

    static final int MOUSE_MOVE = 0, MOUSE_DOWN = 1, MOUSE_UP = 2, MOUSE_SCROLL = 3, MOUSE_RIGHT = 4;

    /** Acknowledge received bytes at least this often so the agent can bound what's in flight. */
    private static final long ACK_BYTES = 48 * 1024;

    public interface Listener {
        void onConnected(Connection c);
        void onDisconnected(Connection c, String reason);
        void onWindows(Connection c, String json);
        void onConfig(Connection c, int id, int pixelW, int pixelH, float pointW, float pointH, int codec);
        /** {@code data[offset, offset+length)} is the Annex-B access unit; the array is not reused. */
        void onFrame(Connection c, int id, boolean keyframe, long ptsUs, byte[] data, int offset, int length);
        void onClosed(Connection c, int id);
        void onAgentInfo(Connection c, String json);
        /** Pocket XR: the Mac's installed apps (APPS), JSON. */
        default void onApps(Connection c, String json) {}
        /** {kind, flags} for the HELLO, given where the agent turned out to be. */
        int[] initialProfile(Connection c);
        /** The phone's name, shown on the Mac when it asks whether to let the phone in. */
        default String phoneName() { return android.os.Build.MODEL; }
        /** The Mac's identity key from an earlier connection (X9.63), or null if this Mac is new to the phone. */
        default byte[] knownMacKey(Connection c) { return null; }
        /**
         * The Mac asks someone to click Allow after checking it shows the same [code]. If [first] (the Mac is new to the
         * phone), the phone's user compares it too and answers with [Connection#confirmCode]; nothing goes on until then.
         */
        default void onPairingCode(Connection c, String code, boolean first) {}
        /** Paired: the Mac's identity key, to keep for next time. */
        default void onPaired(Connection c, byte[] macKey) {}
        /** The Mac didn't let this phone in (Don't Allow, or a phone app too old for it). */
        default void onPairingRefused(Connection c, String reason) {}
        /** AUDIO_FORMAT. */
        default void onAudioFormat(Connection c, int sampleRate, int channels) {}
        /** AUDIO: {@code data[offset, offset+length)} is 16-bit little-endian PCM; the array is not reused. */
        default void onAudio(Connection c, long ptsUs, byte[] data, int offset, int length) {}
    }

    private final Listener listener;
    private final int capabilities;
    private final long udpToken = new SecureRandom().nextLong();
    private volatile UdpReceiver udp;
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private volatile Socket socket;
    private volatile DataOutputStream out;
    private volatile boolean closedByUser;
    /** After pairing: reads opened on the reader thread, writes sealed on the writer thread. */
    private volatile SecureChannel.Keys keys;
    private SecureChannel.Keys writeKeys; // writer thread
    private volatile boolean refused;

    private volatile long receivedBytes;
    private volatile boolean viaTailscale;
    /** ACK at least this often (ms); a bit less chatty on cellular uplinks. */
    volatile long ackIntervalMs = 10;
    private long lastAckedBytes;
    private long lastAckMs;

    Connection(Listener listener, int capabilities) {
        this.listener = listener;
        this.capabilities = capabilities;
    }

    void connect(String host, int port) {
        new Thread(() -> {
            String reason = "closed";
            try {
                Socket s = new Socket();
                s.setTcpNoDelay(true);
                s.setTrafficClass(0xB8); // DSCP EF: input + acks are latency critical
                s.setReceiveBufferSize(2 << 20);
                s.connect(new InetSocketAddress(host, port), 3500);
                socket = s;
                viaTailscale = isTailscale(s.getInetAddress());
                out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), 8192));
                // Small buffer: headers and small frames are batched, while reads of large frames
                // (>= buffer size) bypass it and land directly in the frame array.
                DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 8192));
                pair(s, in);
                int[] profile = listener.initialProfile(this);
                send(HELLO, ByteBuffer.allocate(15).put((byte) 3).putInt(capabilities).putLong(udpToken)
                        .put((byte) profile[0]).put((byte) profile[1]).array());
                listener.onConnected(this);
                readLoop(in);
            } catch (IOException e) {
                reason = e.getMessage() == null ? e.toString() : e.getMessage();
            } finally {
                shutdown();
                listener.onDisconnected(this, reason);
            }
        }, "wc-reader").start();
    }

    /**
     * Pairing, before anything else (SecureChannel): fresh keys swapped, both sides' identities proven, and on a first
     * pairing the code shown until someone clicks Allow on the Mac. Afterwards every message is sealed.
     */
    private void pair(Socket s, DataInputStream in) throws IOException {
        try {
            byte[] known = listener.knownMacKey(this);
            SecureChannel.Pairing p = new SecureChannel.Pairing(listener.phoneName(), known != null);
            send(SecureChannel.AUTH_START, p.start());
            s.setSoTimeout(PAIR_REPLY_MS);
            byte[] reply = readPairing(in, SecureChannel.AUTH_REPLY);
            p.reply(reply);
            if (known != null && !java.util.Arrays.equals(known, p.macIdentity())) {
                // Another key than last time: a reinstalled Mac, or someone posing as it. Forgetting the Mac and adding
                // it again pairs anew.
                refuse("This Mac's identity changed since it was paired. Forget it and add it again if that is expected.");
            }
            if (known == null && !p.needsApproval) {
                // A Mac new to the phone always shows the code and asks for Allow; one that skips that isn't trusted.
                refuse("This Mac didn't ask for the pairing code. Update its WindowCast agent.");
            }
            send(SecureChannel.AUTH_PROOF, p.proof());
            boolean first = known == null;
            if (p.needsApproval) {
                listener.onPairingCode(this, p.code(), first);
                s.setSoTimeout(PAIR_ALLOW_MS);
            }
            byte[] ok = readPairing(in, SecureChannel.AUTH_OK);
            SecureChannel.Keys k = p.finish(ok);
            if (first) {
                // Both ends compare the code: Allow on the Mac only says the Mac's side matched, and someone posing as
                // the Mac would answer OK by itself. Until the phone's user says the codes match, nothing is sent and
                // the Mac's key isn't kept.
                try {
                    if (!codeChecked.await(PAIR_ALLOW_MS, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                        refuse("Nobody confirmed the pairing code on the phone.");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("pairing interrupted");
                }
                if (!codeMatches) refuse("The pairing code on the phone didn't match the Mac's.");
            }
            keys = k;
            writer.execute(() -> writeKeys = k);
            s.setSoTimeout(0);
            listener.onPaired(this, p.macIdentity());
        } catch (java.net.SocketTimeoutException e) {
            throw new IOException("the Mac did not answer the pairing (is its WindowCast agent up to date?)");
        } catch (java.security.GeneralSecurityException e) {
            throw new IOException("pairing failed: " + e.getMessage());
        }
    }

    private byte[] readPairing(DataInputStream in, int want) throws IOException {
        int type = in.readUnsignedByte();
        int length = in.readInt();
        if (length < 0 || length > 4096) throw new IOException("the Mac sent something else than a pairing answer");
        byte[] p = new byte[length];
        in.readFully(p);
        if (type == SecureChannel.AUTH_DENIED) refuse(new String(p, StandardCharsets.UTF_8));
        if (type != want) throw new IOException("the Mac answered the pairing out of order");
        return p;
    }

    private final java.util.concurrent.CountDownLatch codeChecked = new java.util.concurrent.CountDownLatch(1);
    private volatile boolean codeMatches;

    /**
     * The phone's user compared the pairing code with the Mac's ([Listener.onPairingCode] with first = true). Any thread;
     * a mismatch ends the connection at once and the Mac's key isn't kept.
     */
    void confirmCode(boolean matches) {
        codeMatches = matches;
        codeChecked.countDown();
        if (!matches) {
            refused = true;
            listener.onPairingRefused(this, "The pairing code on the phone didn't match the Mac's.");
            shutdown();
        }
    }

    private void refuse(String reason) throws IOException {
        refused = true;
        listener.onPairingRefused(this, reason);
        throw new IOException(reason);
    }

    /** The Mac didn't let this phone in: connecting again by itself would only ask again. */
    boolean refused() {
        return refused;
    }

    /** User-initiated close: no auto-reconnect. */
    void close() {
        closedByUser = true;
        shutdown();
    }

    boolean closedByUser() {
        return closedByUser;
    }

    private void shutdown() {
        Socket s = socket;
        socket = null;
        out = null;
        UdpReceiver u = udp;
        udp = null;
        if (u != null) u.close();
        if (s != null) {
            try { s.close(); } catch (IOException ignored) { }
        }
    }

    boolean isOpen() {
        return socket != null;
    }

    private void readLoop(DataInputStream in) throws IOException {
        while (true) {
            int type;
            byte[] p;
            int base;
            SecureChannel.Keys k = keys;
            if (k != null) {
                // A sealed record: u32 length | ciphertext | tag, holding type | length | payload.
                int length = in.readInt();
                if (length < 21 || length > 64 << 20) throw new IOException("a broken record from the Mac");
                byte[] body = new byte[length];
                in.readFully(body);
                receivedBytes += 4 + length;
                try {
                    p = k.open(body);
                } catch (java.security.GeneralSecurityException e) {
                    throw new IOException("a record from the Mac failed to decrypt");
                }
                type = p[0] & 0xFF;
                base = 5;
            } else {
                type = in.readUnsignedByte();
                int length = in.readInt();
                p = new byte[length];
                in.readFully(p);
                receivedBytes += 5 + length;
                base = 0;
            }
            maybeAck();
            ByteBuffer b = ByteBuffer.wrap(p, base, p.length - base).slice();
            switch (type) {
                case FRAME: {
                    int id = b.getInt();
                    boolean key = (b.get() & 1) != 0;
                    long pts = b.getLong();
                    listener.onFrame(this, id, key, pts, p, base + 13, p.length - base - 13);
                    break;
                }
                case AUDIO_FORMAT: {
                    int rate = b.getInt();
                    listener.onAudioFormat(this, rate, b.get() & 0xFF);
                    break;
                }
                case AUDIO: {
                    long pts = b.getLong();
                    listener.onAudio(this, pts, p, base + 8, p.length - base - 8);
                    break;
                }
                case WINDOWS:
                    listener.onWindows(this, new String(p, base, p.length - base, StandardCharsets.UTF_8));
                    break;
                case APPS:
                    listener.onApps(this, new String(p, base, p.length - base, StandardCharsets.UTF_8));
                    break;
                case CONFIG: {
                    int id = b.getInt(), pw = b.getInt(), ph = b.getInt();
                    float ptw = b.getFloat(), pth = b.getFloat();
                    int codec = b.hasRemaining() ? b.get() & 0xFF : CODEC_H264;
                    listener.onConfig(this, id, pw, ph, ptw, pth, codec);
                    break;
                }
                case UDP_READY: {
                    int port = b.getShort() & 0xFFFF;
                    int payload = b.remaining() >= 2 ? b.getShort() & 0xFFFF : 1200;
                    startUdp(port, payload);
                    break;
                }
                case AGENT_INFO:
                    listener.onAgentInfo(this, new String(p, base, p.length - base, StandardCharsets.UTF_8));
                    break;
                case UDP_ACTIVE: {
                    UdpReceiver u = udp;
                    if (u != null) u.setActive();
                    break;
                }
                case CLOSED:
                    listener.onClosed(this, b.getInt());
                    break;
                case PONG:
                    ClockSync.sample(b.getLong(), b.getLong());
                    break;
                default:
                    break;
            }
        }
    }

    private void startUdp(int port, int payloadSize) {
        Socket s = socket;
        if (s == null || udp != null) return;
        try {
            UdpReceiver u = new UdpReceiver(s.getInetAddress().getHostAddress(), port, payloadSize, udpToken, keys, new UdpReceiver.Sink() {
                @Override public void onFrame(int id, boolean key, long pts, byte[] data, int off, int len) {
                    listener.onFrame(Connection.this, id, key, pts, data, off, len);
                }

                @Override public void onFrameLost(int id) {
                    keyframe(id);
                }

                @Override public void onAck(long seq, long received) {
                    send(UDP_ACK, ByteBuffer.allocate(8).putInt((int) seq).putInt((int) received).array());
                }
            });
            u.lossDeadlineMs = lossDeadlineMs;
            u.ackIntervalMs = udpAckIntervalMs;
            udp = u;
            u.start();
        } catch (IOException e) {
            udp = null; // stay on TCP
        }
    }

    /** Human-readable transport state for the status line. */
    String transportInfo() {
        UdpReceiver u = udp;
        if (u == null || !u.isActive()) return "TCP";
        return String.format(Locale.ROOT, "UDP · %d recovered · %d lost frame%s", u.recovered, u.lostFrames,
                u.lostFrames == 1 ? "" : "s");
    }

    /** Bytes received this connection (TCP + UDP, incl. headers): data usage on metered links. */
    long bytesReceived() {
        UdpReceiver u = udp;
        return receivedBytes + (u != null ? u.bytes : 0);
    }

    boolean viaTailscale() {
        return viaTailscale;
    }

    private volatile long lossDeadlineMs = 40;

    void setLossDeadline(long ms) {
        lossDeadlineMs = ms;
        UdpReceiver u = udp;
        if (u != null) u.lossDeadlineMs = ms;
    }

    private volatile long udpAckIntervalMs = 15;

    void setUdpAckInterval(long ms) {
        udpAckIntervalMs = ms;
        UdpReceiver u = udp;
        if (u != null) u.ackIntervalMs = ms;
    }

    /** 100.64.0.0/10 or fd7a:115c:a1e0::/48. */
    static boolean isTailscale(java.net.InetAddress a) {
        byte[] b = a.getAddress();
        if (b.length == 4) return (b[0] & 0xFF) == 100 && (b[1] & 0xC0) == 64;
        return b.length == 16 && (b[0] & 0xFF) == 0xfd && (b[1] & 0xFF) == 0x7a && (b[2] & 0xFF) == 0x11
                && (b[3] & 0xFF) == 0x5c && (b[4] & 0xFF) == 0xa1 && (b[5] & 0xFF) == 0xe0;
    }

    /** Same check for a host string that is an IP literal (no DNS lookup). */
    static boolean looksLikeTailscale(String host) {
        if (host.endsWith(".ts.net")) return true;
        String h = host.contains(":") && host.indexOf(':') == host.lastIndexOf(':') ? host.substring(0, host.indexOf(':')) : host;
        String[] parts = h.split("\\.");
        if (parts.length == 4) {
            try {
                int a = Integer.parseInt(parts[0]), b = Integer.parseInt(parts[1]);
                return a == 100 && (b & 0xC0) == 64;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return h.toLowerCase(Locale.ROOT).startsWith("fd7a:115c:a1e0");
    }

    private void maybeAck() {
        long now = SystemClock.uptimeMillis();
        if (receivedBytes - lastAckedBytes >= ACK_BYTES || now - lastAckMs >= ackIntervalMs) {
            lastAckedBytes = receivedBytes;
            lastAckMs = now;
            send(ACK, ByteBuffer.allocate(8).putLong(receivedBytes).array());
        }
    }

    private void send(int type, byte[] payload) {
        writer.execute(() -> {
            DataOutputStream o = out;
            if (o == null) return;
            try {
                SecureChannel.Keys k = writeKeys;
                if (k != null) {
                    byte[] plain = ByteBuffer.allocate(5 + payload.length).put((byte) type).putInt(payload.length).put(payload).array();
                    byte[] sealed = k.seal(plain);
                    o.writeInt(sealed.length);
                    o.write(sealed);
                } else {
                    o.writeByte(type);
                    o.writeInt(payload.length);
                    o.write(payload);
                }
                o.flush();
            } catch (IOException | java.security.GeneralSecurityException e) {
                shutdown();
            }
        });
    }

    private static byte[] id(int id) {
        return ByteBuffer.allocate(4).putInt(id).array();
    }

    void list() { send(LIST, new byte[0]); }

    /** Pocket XR: the Mac's installed apps, answered with APPS (agents before it ignore it). */
    void listApps() { send(LIST_APPS, new byte[0]); }

    /** Pocket XR: start a Mac app by its bundle id; its window then comes in WINDOWS. */
    void launch(String bundle) { send(LAUNCH, bundle.getBytes(StandardCharsets.UTF_8)); }

    void subscribe(int id, int boxW, int boxH) {
        send(SUBSCRIBE, ByteBuffer.allocate(12).putInt(id).putInt(boxW).putInt(boxH).array());
    }

    void unsubscribe(int id) { send(UNSUBSCRIBE, id(id)); }

    /** Close the real Mac window (its close button); the stream then ends with CLOSED. */
    void closeWindow(int id) { send(CLOSE_WINDOW, id(id)); }

    void keyframe(int id) { send(KEYFRAME, id(id)); }

    /** Re-send the current picture as a normal (small) frame. */
    void refresh(int id) { send(REFRESH, id(id)); }

    void sendProfile(int kind, int flags) {
        send(PROFILE, new byte[]{(byte) kind, (byte) flags});
    }

    void viewport(int id, int boxW, int boxH) {
        send(VIEWPORT, ByteBuffer.allocate(12).putInt(id).putInt(boxW).putInt(boxH).array());
    }

    void pause(int id, boolean paused) {
        send(PAUSE, ByteBuffer.allocate(5).putInt(id).put((byte) (paused ? 1 : 0)).array());
    }

    void ping() {
        send(PING, ByteBuffer.allocate(8).putLong(ClockSync.nowUs()).array());
    }

    void mouse(int id, int action, float x, float y, float dx, float dy) {
        mouse(id, action, x, y, dx, dy, 0);
    }

    /** [modifiers] as in KEY: ⌘-click, ⇧-click. */
    void mouse(int id, int action, float x, float y, float dx, float dy, int modifiers) {
        send(MOUSE, ByteBuffer.allocate(22).putInt(id).put((byte) action)
                .putFloat(x).putFloat(y).putFloat(dx).putFloat(dy).put((byte) modifiers).array());
    }

    /** A key pressed, let go, or auto-repeated ([KEY_DOWN], [KEY_UP], [KEY_REPEAT]), for keys held down. */
    void keyEvent(int id, int macKeyCode, int modifiers, int phase) {
        send(KEY_EVENT, ByteBuffer.allocate(8).putInt(id).putShort((short) macKeyCode).put((byte) modifiers).put((byte) phase).array());
    }

    void text(int id, String s) {
        byte[] t = s.getBytes(StandardCharsets.UTF_8);
        send(TEXT, ByteBuffer.allocate(4 + t.length).putInt(id).put(t).array());
    }

    void key(int id, int macKeyCode, int modifiers) {
        send(KEY, ByteBuffer.allocate(7).putInt(id).putShort((short) macKeyCode).put((byte) modifiers).array());
    }

    void resize(int id, float wPoints, float hPoints) {
        send(RESIZE, ByteBuffer.allocate(12).putInt(id).putFloat(wPoints).putFloat(hPoints).array());
    }
}
