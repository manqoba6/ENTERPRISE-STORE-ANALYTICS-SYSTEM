package com.storeanalytics.auth;

import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Housekeeping: removes tokens that expired more than 30 days ago and forgets old rate-limit counters. */
@Component
public class TokenCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(TokenCleanupJob.class);

    private final RefreshTokenRepository refreshTokens;
    private final PasswordResetTokenRepository resetTokens;
    private final LoginRateLimiter limiter;

    public TokenCleanupJob(RefreshTokenRepository refreshTokens, PasswordResetTokenRepository resetTokens, LoginRateLimiter limiter) {
        this.refreshTokens = refreshTokens;
        this.resetTokens = resetTokens;
        this.limiter = limiter;
    }

    @Scheduled(cron = "0 30 3 * * *")
    @Transactional
    public void cleanUp() {
        Instant cutoff = Instant.now().minus(Duration.ofDays(30));
        int refresh = refreshTokens.deleteExpiredBefore(cutoff);
        int reset = resetTokens.deleteExpiredBefore(cutoff);
        limiter.purgeExpired();
        log.info("Token cleanup removed {} refresh tokens and {} reset tokens", refresh, reset);
    }
}
