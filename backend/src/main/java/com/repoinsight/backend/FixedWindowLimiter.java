package com.repoinsight.backend;

import java.time.Clock;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * At most {@code perMinute} calls per key in each one-minute window, in memory. It is per instance,
 * so behind several instances the effective limit is multiplied. Expired windows are dropped when
 * the map grows, which keeps it bounded. The limit must be at least 1: anything lower fails the startup.
 */
public class FixedWindowLimiter {

    private static final long WINDOW_MILLIS = 60_000;
    private static final int SWEEP_ABOVE = 10_000;

    private record Window(long start, int count) {}

    private final int perMinute;
    private final Clock clock;
    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    public FixedWindowLimiter(int perMinute) {
        this(perMinute, Clock.systemUTC());
    }

    /** {@code property} is the setting the limit came from, named in the startup error. */
    FixedWindowLimiter(int perMinute, String property) {
        this(requirePositive(perMinute, property), Clock.systemUTC());
    }

    FixedWindowLimiter(int perMinute, Clock clock) {
        requirePositive(perMinute, "a rate limit");
        this.perMinute = perMinute;
        this.clock = clock;
    }

    /** Counts one call for the key, or throws {@link RequestRateLimitedException} when the window is full. */
    public void check(String key) {
        long now = clock.millis();
        if (windows.size() > SWEEP_ABOVE) {
            sweep(now);
        }
        long[] retryAfter = {0};
        windows.compute(key, (k, w) -> {
            if (w == null || now - w.start() >= WINDOW_MILLIS) {
                return new Window(now, 1);
            }
            if (w.count() >= perMinute) {
                retryAfter[0] = Math.max(1, (w.start() + WINDOW_MILLIS - now + 999) / 1000);
                return w;
            }
            return new Window(w.start(), w.count() + 1);
        });
        if (retryAfter[0] > 0) {
            throw new RequestRateLimitedException(retryAfter[0]);
        }
    }

    private static int requirePositive(int perMinute, String property) {
        if (perMinute <= 0) {
            throw new IllegalArgumentException(property + " must be at least 1 request per minute, but is " + perMinute);
        }
        return perMinute;
    }

    private void sweep(long now) {
        Iterator<Window> it = windows.values().iterator();
        while (it.hasNext()) {
            if (now - it.next().start() >= WINDOW_MILLIS) {
                it.remove();
            }
        }
    }
}
