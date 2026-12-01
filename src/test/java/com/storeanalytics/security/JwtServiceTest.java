package com.storeanalytics.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.storeanalytics.config.JwtProperties;
import com.storeanalytics.user.AppUser;
import com.storeanalytics.user.Role;
import io.jsonwebtoken.JwtException;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class JwtServiceTest {

    private static final String SECRET = "unit-test-secret-0123456789-abcdefghijklmnop";

    private static AppUser user() {
        AppUser u = new AppUser();
        u.setId(42L);
        u.setRole(Role.ENTERPRISE_ADMIN);
        return u;
    }

    @Test
    void roundTripReturnsTheUserId() {
        JwtService jwt = new JwtService(new JwtProperties(SECRET, Duration.ofMinutes(5)));
        String token = jwt.generateToken(user());
        assertThat(jwt.parseUserId(token)).isEqualTo(42L);
    }

    @Test
    void expiredTokenIsRejected() {
        JwtService jwt = new JwtService(new JwtProperties(SECRET, Duration.ofSeconds(-30)));
        String token = jwt.generateToken(user());
        assertThatThrownBy(() -> jwt.parseUserId(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void tokenSignedWithAnotherKeyIsRejected() {
        JwtService issuer = new JwtService(new JwtProperties("another-secret-0123456789-abcdefghijklmnopqr", Duration.ofMinutes(5)));
        JwtService verifier = new JwtService(new JwtProperties(SECRET, Duration.ofMinutes(5)));
        String token = issuer.generateToken(user());
        assertThatThrownBy(() -> verifier.parseUserId(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void garbageTokenIsRejected() {
        JwtService jwt = new JwtService(new JwtProperties(SECRET, Duration.ofMinutes(5)));
        assertThatThrownBy(() -> jwt.parseUserId("not-a-jwt")).isInstanceOf(JwtException.class);
    }

    @Test
    void shortSecretPreventsStartup() {
        assertThatThrownBy(() -> new JwtService(new JwtProperties("too-short", Duration.ofMinutes(5))))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void tokensRememberTheUsersTokenVersion() {
        JwtService jwt = new JwtService(new JwtProperties(SECRET, Duration.ofMinutes(5)));
        AppUser u = user();
        String before = jwt.generateToken(u);
        u.bumpTokenVersion();
        String after = jwt.generateToken(u);

        assertThat(jwt.parse(before).version()).isEqualTo(0);
        assertThat(jwt.parse(after).version()).isEqualTo(1);
        assertThat(jwt.parse(after).userId()).isEqualTo(42L);
    }
}
