package ssmp.client;

final class CombatPlaybackClock {
    private static final long MS = 1_000_000L;
    private int firstTick;
    private int lastTick = -1;
    private long anchorNs;
    private long latestNs;
    private long lastArrival;
    private long windowStart;
    private long windowMin;
    private long previousMin;
    private long transitFloor;
    private long jitterNs;
    private long cursor;
    private long lastRender;
    private long targetDelay = 100 * MS;
    private double smoothRtt = -1;

    boolean accept(int tick, int tickRate, long arrival) {
        if (tick <= lastTick) return false;
        if (lastTick < 0) {
            anchorNs = arrival;
            firstTick = tick;
            windowStart = arrival;
        }
        latestNs = anchorNs + ((long) tick - firstTick) * 1_000_000_000L / tickRate;
        long transit = arrival - latestNs;
        long elapsed = Math.max(0L, arrival - lastArrival);
        if (arrival - windowStart >= 1_000 * MS) {
            previousMin = arrival - windowStart < 2_000 * MS ? windowMin : transit;
            windowStart = arrival;
            windowMin = transit;
        } else {
            windowMin = Math.min(windowMin, transit);
        }
        transitFloor = Math.min(windowMin, previousMin);
        jitterNs = Math.max(Math.max(0L, transit - transitFloor), jitterNs - elapsed / 32);
        lastArrival = arrival;
        lastTick = tick;
        return true;
    }

    void recordRtt(int ms) {
        smoothRtt = smoothRtt < 0 ? ms : smoothRtt + (ms - smoothRtt) * 0.25;
    }

    long nextCursor(long now, long period) {
        if (lastTick < 0) return Long.MIN_VALUE;
        double rtt = smoothRtt < 0 ? 120 : smoothRtt;
        double intervals = 1.5 + Math.min(1.5, Math.max(0, rtt - 30) / 60.0);
        targetDelay = Math.min(250 * MS, Math.max((long) (intervals * period), period + jitterNs + 8 * MS));
        long desired = now - transitFloor - targetDelay;
        long ceiling = latestNs + 65 * MS;
        if (lastRender == 0) return Math.min(desired, ceiling);
        long elapsed = Math.max(0, now - lastRender);
        long nominal = cursor + elapsed;
        long error = desired - nominal;
        long adjustment = Math.max(-elapsed / 5, Math.min(elapsed / 4, error));
        return Math.max(cursor, Math.min(ceiling, nominal + adjustment));
    }

    long commit(long proposed, long now, long nextUnstaged) {
        if (lastTick < 0) return Long.MIN_VALUE;
        long allowed = Math.min(proposed, nextUnstaged);
        cursor = lastRender == 0 ? allowed : Math.max(cursor, allowed);
        lastRender = now;
        return cursor;
    }

    int visibleTick(int rate) {
        if (lastRender == 0 || cursor < anchorNs || cursor > latestNs) return -1;
        return firstTick + (int) Math.round((cursor - anchorNs) * (rate / 1_000_000_000.0));
    }

    long localTriggerEstimate(long sampleNs) {
        return sampleNs + transitFloor - (long) (Math.max(0.0, smoothRtt) * MS);
    }

    long latestSample() { return latestNs; }
    int targetMs() { return (int) ((targetDelay + MS / 2) / MS); }
}
