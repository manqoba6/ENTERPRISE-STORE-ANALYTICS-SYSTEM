package com.storeanalytics.auth;

import com.storeanalytics.common.TooManyRequestsException;
import com.storeanalytics.config.SecurityProperties;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Slows down password guessing and reset-email abuse. Limits apply to the email address and to the client IP, and
 * to unknown addresses exactly like known ones, so the limit itself cannot be used to find out who has an account.
 */
@Component
public class LoginRateLimiter {

    private final SlidingWindowLimiter limiter;
    private final int maxPerEmail;
    private final int maxPerIp;

    @Autowired
    public LoginRateLimiter(SecurityProperties properties) {
        this(properties, Clock.systemUTC());
    }

    LoginRateLimiter(SecurityProperties properties, Clock clock) {
        this.limiter = new SlidingWindowLimiter(properties.loginWindow(), clock);
        this.maxPerEmail = properties.maxFailuresPerEmail();
        this.maxPerIp = properties.maxFailuresPerIp();
    }

    /** @throws TooManyRequestsException when this email or this IP has failed too often recently */
    public void checkLogin(String email, String ip) {
        check("login:email:" + email, maxPerEmail);
        check("login:ip:" + ip, maxPerIp);
    }

    public void recordLoginFailure(String email, String ip) {
        limiter.recordFailure("login:email:" + email);
        limiter.recordFailure("login:ip:" + ip);
    }

    public void clearLoginFailures(String email) {
        limiter.clear("login:email:" + email);
    }

    /** Every password-reset request counts, successful or not, so it cannot be used to flood someone's inbox. */
    public void checkAndRecordResetRequest(String email, String ip) {
        check("reset:email:" + email, maxPerEmail);
        check("reset:ip:" + ip, maxPerIp);
        limiter.recordFailure("reset:email:" + email);
        limiter.recordFailure("reset:ip:" + ip);
    }

    public void purgeExpired() {
        limiter.purgeExpired();
    }

    private void check(String key, int max) {
        if (limiter.isBlocked(key, max)) {
            throw new TooManyRequestsException(limiter.retryAfterSeconds(key));
        }
    }
}
