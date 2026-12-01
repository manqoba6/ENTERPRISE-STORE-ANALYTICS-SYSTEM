package com.storeanalytics.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Settings under app.security.*. Every getter below supplies a safe default when the value is not configured. */
@ConfigurationProperties(prefix = "app.security")
public record SecurityProperties(Duration refreshTokenExpiration, Duration passwordResetExpiration, String passwordResetUrl,
                                 Boolean logResetTokens, Cors cors, Login login) {

    /** Browser origins allowed to call the API, for example https://app.example.com. Empty means none. */
    public record Cors(List<String> allowedOrigins) {
    }

    /** Failed attempts allowed per email address and per client IP within the window. */
    public record Login(Integer maxFailuresPerEmail, Integer maxFailuresPerIp, Duration window) {
    }

    public Duration refreshTtl() {
        return refreshTokenExpiration == null ? Duration.ofDays(7) : refreshTokenExpiration;
    }

    public Duration resetTtl() {
        return passwordResetExpiration == null ? Duration.ofMinutes(30) : passwordResetExpiration;
    }

    public String resetUrl() {
        return passwordResetUrl == null || passwordResetUrl.isBlank() ? "http://localhost:5173/reset-password" : passwordResetUrl;
    }

    public boolean shouldLogResetTokens() {
        return Boolean.TRUE.equals(logResetTokens);
    }

    public List<String> allowedOrigins() {
        if (cors == null || cors.allowedOrigins() == null) {
            return List.of();
        }
        return cors.allowedOrigins().stream().map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    public int maxFailuresPerEmail() {
        return login == null || login.maxFailuresPerEmail() == null ? 5 : login.maxFailuresPerEmail();
    }

    public int maxFailuresPerIp() {
        return login == null || login.maxFailuresPerIp() == null ? 30 : login.maxFailuresPerIp();
    }

    public Duration loginWindow() {
        return login == null || login.window() == null ? Duration.ofMinutes(15) : login.window();
    }
}
