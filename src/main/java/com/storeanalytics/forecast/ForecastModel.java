package com.storeanalytics.forecast;

import java.util.ArrayList;
import java.util.List;

/**
 * The forecasting method: a weekday moving average. The forecast for a day is the average of the same weekday
 * over the previous 8 weeks (Mondays are forecast from Mondays, and so on), which keeps the weekly rhythm of a shop.
 * With fewer than 3 usable same-weekday values it falls back to the plain average of the history.
 *
 * The uncertainty band comes from a back-test: the last 28 days are "forecast" from the days before them and the
 * root-mean-square error is measured. The band is the forecast plus or minus 1.2816 x that error, an 80% interval
 * if the errors are roughly normal. The lower bound never goes below zero.
 *
 * Pure arithmetic with no database or framework, so it is easy to test.
 */
public final class ForecastModel {

    public static final String NAME = "WEEKDAY_AVERAGE_8W";
    public static final int INTERVAL_CONFIDENCE_PERCENT = 80;

    private static final int WEEKS = 8;
    private static final int MIN_SAME_WEEKDAY_VALUES = 3;
    private static final int BACKTEST_DAYS = 28;
    private static final int MIN_BACKTEST_START = 14;
    private static final int MIN_POINTS_FOR_MAPE = 7;
    private static final double Z_80 = 1.2816;

    private ForecastModel() {
    }

    /** dayIndex counts from the first day of the history: history is 0..n-1, the first forecast day is n. */
    public record Prediction(int dayIndex, double predicted, double lower, double upper) {
    }

    /** backtestMapePercent is null when too few back-test days had sales to measure it. */
    public record Result(List<Prediction> predictions, int historyDays, Double backtestMapePercent, double residualRmse) {
    }

    /**
     * @param revenue daily revenue for consecutive days, oldest first (days without sales are 0)
     * @param horizon number of days to forecast, starting the day after the last history day
     */
    public static Result forecast(double[] revenue, int horizon) {
        int n = revenue.length;

        double squaredErrorSum = 0;
        int errorCount = 0;
        double apeSum = 0;
        int apeCount = 0;
        for (int i = Math.max(MIN_BACKTEST_START, n - BACKTEST_DAYS); i < n; i++) {
            double error = revenue[i] - predictAt(revenue, i, i);   // only days before i are used
            squaredErrorSum += error * error;
            errorCount++;
            if (revenue[i] > 0) {
                apeSum += Math.abs(error) / revenue[i];
                apeCount++;
            }
        }
        double rmse = errorCount == 0 ? 0 : Math.sqrt(squaredErrorSum / errorCount);
        Double mape = apeCount >= MIN_POINTS_FOR_MAPE ? round2(apeSum / apeCount * 100) : null;

        List<Prediction> predictions = new ArrayList<>();
        for (int h = 0; h < horizon; h++) {
            int dayIndex = n + h;
            double predicted = predictAt(revenue, dayIndex, n);
            predictions.add(new Prediction(dayIndex, predicted, Math.max(0, predicted - Z_80 * rmse), predicted + Z_80 * rmse));
        }
        return new Result(predictions, n, mape, rmse);
    }

    /** Average of the same weekday in earlier weeks, using only days with index below {@code available}. */
    private static double predictAt(double[] revenue, int dayIndex, int available) {
        double sum = 0;
        int count = 0;
        for (int k = 1; count < WEEKS; k++) {
            int j = dayIndex - 7 * k;
            if (j < 0) {
                break;
            }
            if (j >= available) {
                continue;   // that day lies in the future for this forecast
            }
            sum += revenue[j];
            count++;
        }
        if (count >= MIN_SAME_WEEKDAY_VALUES) {
            return sum / count;
        }
        if (available == 0) {
            return 0;
        }
        double total = 0;
        for (int j = 0; j < available; j++) {
            total += revenue[j];
        }
        return total / available;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
