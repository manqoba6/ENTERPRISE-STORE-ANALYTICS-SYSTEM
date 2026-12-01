package com.storeanalytics.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class SlidingWindowLimiterTest {

    /** A clock the test can move forward. */
    static final class TestClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T10:00:00Z");

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private final TestClock clock = new TestClock();
    private final SlidingWindowLimiter limiter = new SlidingWindowLimiter(Duration.ofMinutes(15), clock);

    @Test
    void aKeyIsBlockedOnlyAfterTheMaximumNumberOfFailures() {
        for (int i = 0; i < 4; i++) {
            limiter.recordFailure("a");
        }
        assertThat(limiter.isBlocked("a", 5)).isFalse();
        limiter.recordFailure("a");
        assertThat(limiter.isBlocked("a", 5)).isTrue();
        assertThat(limiter.isBlocked("b", 5)).isFalse();     // other keys are unaffected
    }

    @Test
    void failuresAgeOutOfTheWindow() {
        for (int i = 0; i < 5; i++) {
            limiter.recordFailure("a");
            clock.advance(Duration.ofMinutes(1));            // failures at minutes 0..4
        }
        assertThat(limiter.isBlocked("a", 5)).isTrue();       // now minute 5

        clock.advance(Duration.ofMinutes(10));                // minute 15: the failure from minute 0 is exactly 15 minutes old
        assertThat(limiter.isBlocked("a", 5)).isTrue();       // not yet older than the window
        clock.advance(Duration.ofSeconds(61));                // minute 16: failures 0 and 1 have aged out
        assertThat(limiter.isBlocked("a", 5)).isFalse();
    }

    @Test
    void retryAfterCountsDownToWhenTheOldestFailureLeavesTheWindow() {
        limiter.recordFailure("a");
        clock.advance(Duration.ofMinutes(5));
        assertThat(limiter.retryAfterSeconds("a")).isBetween(10 * 60L, 10 * 60L + 1);
        assertThat(limiter.retryAfterSeconds("unknown")).isEqualTo(1);
    }

    @Test
    void clearForgetsAKey() {
        for (int i = 0; i < 5; i++) {
            limiter.recordFailure("a");
        }
        limiter.clear("a");
        assertThat(limiter.isBlocked("a", 5)).isFalse();
    }

    @Test
    void purgeRemovesExpiredKeys() {
        limiter.recordFailure("a");
        clock.advance(Duration.ofMinutes(20));
        limiter.purgeExpired();
        assertThat(limiter.isBlocked("a", 1)).isFalse();
    }
}
