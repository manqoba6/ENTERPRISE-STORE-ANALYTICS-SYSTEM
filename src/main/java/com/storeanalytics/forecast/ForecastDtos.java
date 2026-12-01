package com.storeanalytics.forecast;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** All forecast amounts are net revenue (tax excluded), the same figure as netRevenue in the analytics endpoints. */
public final class ForecastDtos {

    private ForecastDtos() {
    }

    /** horizonDays defaults to 14. The forecast starts today and covers the next horizonDays days (1 to 30). */
    public record GenerateRequest(
            @NotNull Long storeId,
            @Min(1) @Max(30) Integer horizonDays) {
    }

    public record ForecastRow(Long storeId, String storeCode, LocalDate forecastDate, BigDecimal predictedRevenue,
                              BigDecimal lowerBound, BigDecimal upperBound, String modelName,
                              LocalDate trainingStartDate, LocalDate trainingEndDate, Instant generatedAt) {
    }

    /**
     * backtestMapePercent is the model's average percentage error over the last 28 days of history (null if it
     * could not be measured). The lower and upper bounds form an interval of intervalConfidencePercent.
     */
    public record GenerateResponse(Long storeId, String modelName, LocalDate trainingStartDate, LocalDate trainingEndDate,
                                   int historyDays, BigDecimal backtestMapePercent, int intervalConfidencePercent,
                                   List<ForecastRow> forecasts) {
    }

    public record AccuracyPoint(LocalDate date, BigDecimal predicted, BigDecimal lowerBound, BigDecimal upperBound,
                                BigDecimal actual, BigDecimal absolutePercentError, boolean withinRange) {
    }

    /** Past forecasts compared with what really sold. MAPE ignores days with no sales (percentage of zero is undefined). */
    public record AccuracyResponse(Long storeId, LocalDate from, LocalDate to, int daysCompared, BigDecimal mapePercent,
                                   BigDecimal withinRangePercent, List<AccuracyPoint> points) {
    }
}
