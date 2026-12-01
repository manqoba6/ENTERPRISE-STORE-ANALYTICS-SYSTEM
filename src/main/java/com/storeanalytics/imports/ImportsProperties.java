package com.storeanalytics.imports;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.imports")
public record ImportsProperties(String defaultZone, Integer maxRows) {
}
