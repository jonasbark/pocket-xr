package com.hayeco.flipspaces.mac;

/**
 * Estimates the offset between the Mac host clock and our monotonic clock from PING/PONG pairs,
 * using the lowest-RTT sample of the recent window (NTP-style). Used to measure capture->decode latency.
 */
final class ClockSync {
    private static final int WINDOW = 10;
    private static final long[] rtts = new long[WINDOW];
    private static final long[] offsets = new long[WINDOW];
    private static int samples;

    static volatile boolean valid;
    /** agentClock - localClock, microseconds. */
    static volatile long offsetUs;
    static volatile long rttUs;

    private ClockSync() { }

    static long nowUs() {
        return System.nanoTime() / 1000;
    }

    static synchronized void sample(long sentUs, long agentUs) {
        long now = nowUs();
        long rtt = now - sentUs;
        if (rtt < 0) return;
        int slot = samples % WINDOW;
        rtts[slot] = rtt;
        offsets[slot] = agentUs - (sentUs + rtt / 2);
        samples++;
        int n = Math.min(samples, WINDOW);
        int best = 0;
        for (int i = 1; i < n; i++) if (rtts[i] < rtts[best]) best = i;
        offsetUs = offsets[best];
        rttUs = rtt;
        valid = true;
    }

    /** Lowest RTT in the recent window: the path's real latency, without queueing/Wi-Fi noise. */
    static synchronized long minRttUs() {
        int n = Math.min(samples, WINDOW);
        long best = Long.MAX_VALUE;
        for (int i = 0; i < n; i++) best = Math.min(best, rtts[i]);
        return n == 0 ? 0 : best;
    }

    static synchronized void reset() {
        samples = 0;
        valid = false;
    }

    /** Microseconds from the agent timestamp {@code agentUs} until now. */
    static long ageUs(long agentUs) {
        return nowUs() - (agentUs - offsetUs);
    }
}
