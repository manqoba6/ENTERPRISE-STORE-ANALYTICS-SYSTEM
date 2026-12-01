package com.storeanalytics.analytics;

public enum Granularity {
    DAY("day"),
    WEEK("week"),    // weeks start on Monday
    MONTH("month");

    private final String sqlUnit;

    Granularity(String sqlUnit) {
        this.sqlUnit = sqlUnit;
    }

    public String sqlUnit() {
        return sqlUnit;
    }
}
