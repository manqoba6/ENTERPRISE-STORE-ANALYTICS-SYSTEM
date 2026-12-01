package com.storeanalytics.auth;

import com.storeanalytics.audit.AuditService;
import com.storeanalytics.common.BadRequestException;
import com.storeanalytics.config.SecurityProperties;
import com.storeanalytics.user.AccountService;
import com.storeanalytics.user.AppUser;
import com.storeanalytics.user.UserRepository;
import java.time.Instant;
import java.util.Locale;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PasswordResetService {

    private final AccountService accounts;
    private final UserRepository users;
    private final PasswordResetTokenRepository tokens;
    private final RefreshTokenService refreshTokens;
    private final PasswordEncoder encoder;
    private final PasswordResetNotifier notifier;
    private final LoginRateLimiter limiter;
    private final SecurityProperties properties;
    private final AuditService audit;

    public PasswordResetService(AccountService accounts, UserRepository users, PasswordResetTokenRepository tokens,
                                RefreshTokenService refreshTokens, PasswordEncoder encoder, PasswordResetNotifier notifier,
                                LoginRateLimiter limiter, SecurityProperties properties, AuditService audit) {
        this.accounts = accounts;
        this.users = users;
        this.tokens = tokens;
        this.refreshTokens = refreshTokens;
        this.encoder = encoder;
        this.notifier = notifier;
        this.limiter = limiter;
        this.properties = properties;
        this.audit = audit;
    }

    /**
     * Always behaves the same from the caller's point of view, whether or not the email belongs to an account,
     * so the endpoint cannot be used to find out who is registered.
     */
    @Transactional
    public void requestReset(String rawEmail, String ip) {
        String email = rawEmail.trim().toLowerCase(Locale.ROOT);
        limiter.checkAndRecordResetRequest(email, ip);

        accounts.findUsableByEmail(email).ifPresent(user -> {
            tokens.invalidateOpenTokens(user.getId(), Instant.now());
            String token = TokenHasher.newToken();
            PasswordResetToken entity = new PasswordResetToken();
            entity.setUserId(user.getId());
            entity.setTokenHash(TokenHasher.hash(token));
            entity.setExpiresAt(Instant.now().plus(properties.resetTtl()));
            tokens.save(entity);
            notifier.sendResetLink(user, token);
            audit.logFor(user.getEnterpriseId(), user.getId(), user.getEmail(), "PASSWORD_RESET_REQUESTED", "USER", user.getId(), null);
        });
    }

    /** Sets a new password with a valid, unused, unexpired token, and ends every existing session of the user. */
    @Transactional
    public void reset(String token, String newPassword) {
        PasswordResetToken stored = tokens.findForUpdateByHash(TokenHasher.hash(token))
                .orElseThrow(() -> new BadRequestException("This reset link is invalid or has expired."));
        Instant now = Instant.now();
        if (stored.getUsedAt() != null || stored.getExpiresAt().isBefore(now)) {
            throw new BadRequestException("This reset link is invalid or has expired.");
        }
        AppUser user = users.findById(stored.getUserId()).orElseThrow(() -> new BadRequestException("This reset link is invalid or has expired."));

        user.setPasswordHash(encoder.encode(newPassword));
        user.bumpTokenVersion();
        users.save(user);
        stored.setUsedAt(now);
        tokens.save(stored);
        refreshTokens.revokeAll(user.getId());
        audit.logFor(user.getEnterpriseId(), user.getId(), user.getEmail(), "PASSWORD_RESET_COMPLETED", "USER", user.getId(), null);
    }
}
