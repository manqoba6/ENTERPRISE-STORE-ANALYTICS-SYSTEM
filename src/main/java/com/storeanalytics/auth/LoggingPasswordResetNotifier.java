package com.storeanalytics.auth;

import com.storeanalytics.config.SecurityProperties;
import com.storeanalytics.user.AppUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Development default: writes the reset link to the log, and only when app.security.log-reset-tokens is true. */
@Component
public class LoggingPasswordResetNotifier implements PasswordResetNotifier {

    private static final Logger log = LoggerFactory.getLogger(LoggingPasswordResetNotifier.class);

    private final SecurityProperties properties;

    public LoggingPasswordResetNotifier(SecurityProperties properties) {
        this.properties = properties;
    }

    @Override
    public void sendResetLink(AppUser user, String token) {
        if (properties.shouldLogResetTokens()) {
            log.info("Password reset link for {}: {}?token={}", user.getEmail(), properties.resetUrl(), token);
        } else {
            log.warn("Password reset requested for {}, but no email sender is configured. "
                    + "Provide a PasswordResetNotifier bean that sends the link.", user.getEmail());
        }
    }
}
