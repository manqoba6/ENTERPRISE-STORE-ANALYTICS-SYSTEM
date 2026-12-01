package com.storeanalytics.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.bootstrap.platform-admin")
public record PlatformAdminProperties(String fullName, String email, String password) {
}
