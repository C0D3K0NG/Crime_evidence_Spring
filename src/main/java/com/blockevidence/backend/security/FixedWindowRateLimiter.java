package com.blockevidence.backend.security;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * K4 (DECISIONS D-104): a per-key fixed-window counter. Each key's window starts at that key's FIRST request (not
 * on a wall-clock minute boundary, so a client cannot fire a full budget at :59 and another at :00). In-memory, one
 * instance per JVM: the deployment is a single backend container (KNOWN_GAPS "single-instance assumptions"). A
 * second instance would give each client twice the budget, never less.
 *
 * <p>Thread-safety: all state for one key changes inside {@link ConcurrentHashMap#compute}, which is atomic per key,
 * and the per-key value is immutable.
 */
public final class FixedWindowRateLimiter {

    /**
     * @param retryAfterSeconds whole seconds until this key's window ends, at least 1 (the Retry-After header)
     * @param firstRejection    true only for the first refused request of a window, so the caller audits a flood
     *                          once per window instead of once per request (an attacker could otherwise use the
     *                          limiter itself to fill audit_log)
     */
    public record Decision(boolean allowed, long retryAfterSeconds, boolean firstRejection) {
    }

    private record Window(long startMillis, int count, boolean rejectionSeen) {
    }

    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();
    private final AtomicLong lastSweepMillis = new AtomicLong();
    private final Clock clock;
    private final long windowMillis;

    public FixedWindowRateLimiter(Clock clock, Duration window) {
        this.clock = clock;
        this.windowMillis = window.toMillis();
    }

    public Decision tryAcquire(String key, int limit) {
        long now = clock.millis();
        sweepIfDue(now);
        // Holders for what compute() decided; its lambda can only return the new map value. Written inside the
        // atomic compute, read after it on the same thread.
        boolean[] allowed = new boolean[1];
        boolean[] firstRejection = new boolean[1];
        Window w = windows.compute(key, (k, cur) -> {
            if (cur == null || now - cur.startMillis() >= windowMillis) {
                allowed[0] = true;
                return new Window(now, 1, false); // first request, or the old window has expired: reset
            }
            if (cur.count() < limit) {
                allowed[0] = true;
                return new Window(cur.startMillis(), cur.count() + 1, cur.rejectionSeen());
            }
            firstRejection[0] = !cur.rejectionSeen();
            return new Window(cur.startMillis(), cur.count(), true);
        });
        long remainingMillis = Math.max(0, w.startMillis() + windowMillis - now);
        long retryAfter = Math.max(1, (remainingMillis + 999) / 1000);
        return new Decision(allowed[0], retryAfter, firstRejection[0]);
    }

    /** Drops expired windows at most once per window length, so memory is bounded by the number of distinct keys
     *  seen in roughly the last two windows rather than growing forever. */
    private void sweepIfDue(long now) {
        long last = lastSweepMillis.get();
        if (now - last >= windowMillis && lastSweepMillis.compareAndSet(last, now)) {
            windows.entrySet().removeIf(e -> now - e.getValue().startMillis() >= windowMillis);
        }
    }

    /** For tests only: how many keys are currently tracked. */
    int trackedKeys() {
        return windows.size();
    }
}
