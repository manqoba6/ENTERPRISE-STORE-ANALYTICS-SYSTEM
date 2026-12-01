package com.storeanalytics.analytics;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** zone decides which calendar day, week or month a sale belongs to (a sale at 23:30 UTC is already tomorrow in Johannesburg). */
@ConfigurationProperties(prefix = "app.analytics")
public record AnalyticsProperties(String zone) {
}
