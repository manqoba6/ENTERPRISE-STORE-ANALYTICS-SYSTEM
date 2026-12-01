package com.storeanalytics.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/**
 * Counts failures per key inside a sliding time window. A key is blocked once it has reached the maximum number
 * of failures within the window, and becomes free again as the oldest failures age out.
 * State lives in memory, so limits apply per application instance; run behind a shared limiter (for example Redis)
 * if you scale out to several instances.
 */
public class SlidingWindowLimiter {

    private static final int PURGE_THRESHOLD = 10_000;

    private final Map<String, Deque<Instant>> failures = new HashMap<>();
    private final Duration window;
    private final Clock clock;

    public SlidingWindowLimiter(Duration window, Clock clock) {
        this.window = window;
        this.clock = clock;
    }

    public synchronized boolean isBlocked(String key, int maxFailures) {
        Deque<Instant> deque = failures.get(key);
        if (deque == null) {
            return false;
        }
        prune(key, deque);
        return failures.containsKey(key) && deque.size() >= maxFailures;
    }

    public synchronized void recordFailure(String key) {
        if (failures.size() > PURGE_THRESHOLD) {
            purgeExpired();
        }
        failures.computeIfAbsent(key, k -> new ArrayDeque<>()).addLast(clock.instant());
    }

    public synchronized void clear(String key) {
        failures.remove(key);
    }

    /** Seconds until the oldest counted failure leaves the window (at least 1). */
    public synchronized long retryAfterSeconds(String key) {
        Deque<Instant> deque = failures.get(key);
        if (deque == null || deque.isEmpty()) {
            return 1;
        }
        long seconds = Duration.between(clock.instant(), deque.peekFirst().plus(window)).toSeconds() + 1;
        return Math.max(1, seconds);
    }

    public synchronized void purgeExpired() {
        failures.keySet().removeIf(key -> {
            Deque<Instant> deque = failures.get(key);
            Instant cutoff = clock.instant().minus(window);
            while (!deque.isEmpty() && deque.peekFirst().isBefore(cutoff)) {
                deque.pollFirst();
            }
            return deque.isEmpty();
        });
    }

    private void prune(String key, Deque<Instant> deque) {
        Instant cutoff = clock.instant().minus(window);
        while (!deque.isEmpty() && deque.peekFirst().isBefore(cutoff)) {
            deque.pollFirst();
        }
        if (deque.isEmpty()) {
            failures.remove(key);
        }
    }
}
