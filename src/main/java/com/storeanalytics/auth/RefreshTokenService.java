package com.storeanalytics.auth;

import com.storeanalytics.audit.AuditService;
import com.storeanalytics.config.SecurityProperties;
import com.storeanalytics.user.UserRepository;
import java.time.Instant;
import java.util.Optional;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Refresh tokens are single-use: every refresh revokes the presented token and issues a new one (rotation).
 * Presenting a token that was already used means it was copied, so every session of that user is ended.
 */
@Service
public class RefreshTokenService {

    public record Rotated(Long userId, String newToken) {
    }

    private final RefreshTokenRepository repository;
    private final SecurityProperties properties;
    private final AuditService audit;
    private final UserRepository users;

    public RefreshTokenService(RefreshTokenRepository repository, SecurityProperties properties, AuditService audit, UserRepository users) {
        this.repository = repository;
        this.properties = properties;
        this.audit = audit;
        this.users = users;
    }

    /** Creates a refresh token for the user and returns the secret. Only its hash is stored. */
    @Transactional
    public String issue(Long userId) {
        String token = TokenHasher.newToken();
        RefreshToken entity = new RefreshToken();
        entity.setUserId(userId);
        entity.setTokenHash(TokenHasher.hash(token));
        entity.setExpiresAt(Instant.now().plus(properties.refreshTtl()));
        repository.save(entity);
        return token;
    }

    /**
     * Exchanges a valid token for a new one. noRollbackFor keeps the "revoke everything" side effect of reuse
     * detection even though the call ends with an exception.
     */
    @Transactional(noRollbackFor = BadCredentialsException.class)
    public Rotated rotate(String token) {
        RefreshToken stored = repository.findForUpdateByHash(TokenHasher.hash(token))
                .orElseThrow(() -> new BadCredentialsException("Invalid refresh token"));
        Instant now = Instant.now();

        if (stored.getRevokedAt() != null) {
            repository.revokeAllForUser(stored.getUserId(), now);
            users.findById(stored.getUserId()).ifPresent(u -> audit.logFor(u.getEnterpriseId(), u.getId(), u.getEmail(),
                    "TOKEN_REUSE_DETECTED", "USER", u.getId(),
                    "A used refresh token was presented again; all sessions of the user were ended"));
            throw new BadCredentialsException("Invalid refresh token");
        }
        if (stored.getExpiresAt().isBefore(now)) {
            throw new BadCredentialsException("Invalid refresh token");
        }
        stored.setRevokedAt(now);
        repository.save(stored);
        return new Rotated(stored.getUserId(), issue(stored.getUserId()));
    }

    /** Revokes one token if it exists and returns its user. Unknown or already revoked tokens are ignored. */
    @Transactional
    public Optional<Long> revoke(String token) {
        return repository.findForUpdateByHash(TokenHasher.hash(token)).map(stored -> {
            if (stored.getRevokedAt() == null) {
                stored.setRevokedAt(Instant.now());
                repository.save(stored);
            }
            return stored.getUserId();
        });
    }

    @Transactional
    public void revokeAll(Long userId) {
        repository.revokeAllForUser(userId, Instant.now());
    }
}
