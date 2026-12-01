package com.storeanalytics.support;

import com.storeanalytics.auth.PasswordResetNotifier;
import com.storeanalytics.user.AppUser;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** Replaces the log-only password reset notifier so tests can read the token that would have been emailed. */
@TestConfiguration
public class TestSupportConfig {

    public static class CapturingNotifier implements PasswordResetNotifier {

        private final Map<String, String> lastTokenByEmail = new ConcurrentHashMap<>();

        @Override
        public void sendResetLink(AppUser user, String token) {
            lastTokenByEmail.put(user.getEmail(), token);
        }

        /** The most recent token sent to this address, or null if none was sent. */
        public String tokenFor(String email) {
            return lastTokenByEmail.get(email.toLowerCase());
        }
    }

    @Bean
    @Primary
    public CapturingNotifier capturingNotifier() {
        return new CapturingNotifier();
    }
}
