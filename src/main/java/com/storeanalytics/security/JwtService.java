package com.storeanalytics.security;

import com.storeanalytics.config.JwtProperties;
import com.storeanalytics.user.AppUser;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import javax.crypto.SecretKey;
import org.springframework.stereotype.Service;

@Service
public class JwtService {

    /** What a valid token proves: who it was issued to and under which token version. */
    public record TokenInfo(Long userId, int version) {
    }

    private final SecretKey key;
    private final Duration ttl;

    public JwtService(JwtProperties props) {
        if (props.secret() == null || props.secret().getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("app.jwt.secret must be at least 32 characters. Set the JWT_SECRET environment variable.");
        }
        this.key = Keys.hmacShaKeyFor(props.secret().getBytes(StandardCharsets.UTF_8));
        this.ttl = props.expiration() == null ? Duration.ofHours(1) : props.expiration();
    }

    public String generateToken(AppUser user) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(String.valueOf(user.getId()))
                .claim("role", user.getRole().name())   // informational only; authorisation uses the database
                .claim("ver", user.getTokenVersion())
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(ttl)))
                .signWith(key)
                .compact();
    }

    /** @throws JwtException if the token is invalid, tampered with or expired */
    public TokenInfo parse(String token) {
        Claims claims = Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
        Long userId;
        try {
            userId = Long.valueOf(claims.getSubject());
        } catch (NumberFormatException e) {
            throw new JwtException("Invalid token subject");
        }
        Integer version = claims.get("ver", Integer.class);
        return new TokenInfo(userId, version == null ? -1 : version);
    }

    /** @throws JwtException if the token is invalid, tampered with or expired */
    public Long parseUserId(String token) {
        return parse(token).userId();
    }

    public long expiresInSeconds() {
        return ttl.toSeconds();
    }
}
