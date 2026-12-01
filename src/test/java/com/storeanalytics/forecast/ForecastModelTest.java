package com.storeanalytics.forecast;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.storeanalytics.forecast.ForecastModel.Prediction;
import com.storeanalytics.forecast.ForecastModel.Result;
import org.junit.jupiter.api.Test;

class ForecastModelTest {

    /** 10 weeks of a perfectly repeating weekly pattern: 100, 110, 120 ... 160. */
    private static double[] weeklyPattern(int days) {
        double[] revenue = new double[days];
        for (int i = 0; i < days; i++) {
            revenue[i] = 100 + 10 * (i % 7);
        }
        return revenue;
    }

    @Test
    void aRepeatingWeeklyPatternIsForecastExactlyWithNoUncertainty() {
        Result result = ForecastModel.forecast(weeklyPattern(70), 14);

        assertThat(result.historyDays()).isEqualTo(70);
        assertThat(result.predictions()).hasSize(14);
        assertThat(result.residualRmse()).isZero();
        assertThat(result.backtestMapePercent()).isEqualTo(0.0);

        // Day 70 is the same weekday as day 0 (a "Monday" at 100); the next days follow the pattern.
        Prediction first = result.predictions().get(0);
        assertThat(first.dayIndex()).isEqualTo(70);
        assertThat(first.predicted()).isEqualTo(100.0);
        assertThat(result.predictions().get(6).predicted()).isEqualTo(160.0);
        // The second week of the forecast repeats the first, even though it lies beyond the history.
        assertThat(result.predictions().get(7).predicted()).isEqualTo(100.0);
        assertThat(result.predictions().get(13).predicted()).isEqualTo(160.0);
        // No errors, so the band collapses onto the forecast.
        assertThat(first.lower()).isEqualTo(first.predicted());
        assertThat(first.upper()).isEqualTo(first.predicted());
    }

    @Test
    void noisyHistoryGivesAWiderBandAroundTheForecast() {
        double[] revenue = new double[70];
        for (int i = 0; i < 70; i++) {
            revenue[i] = (i / 7) % 2 == 0 ? 80 : 120;   // every week differs from the last by 40
        }
        Result result = ForecastModel.forecast(revenue, 7);

        assertThat(result.residualRmse()).isGreaterThan(10);
        for (Prediction p : result.predictions()) {
            assertThat(p.lower()).isLessThan(p.predicted());
            assertThat(p.upper()).isGreaterThan(p.predicted());
            assertThat(p.upper() - p.predicted()).isCloseTo(1.2816 * result.residualRmse(), within(1e-9));
        }
        assertThat(result.backtestMapePercent()).isGreaterThan(0.0);
    }

    @Test
    void theLowerBoundNeverGoesBelowZero() {
        double[] revenue = new double[70];
        for (int i = 0; i < 70; i++) {
            revenue[i] = (i / 7) % 2 == 0 ? 0 : 100;
        }
        Result result = ForecastModel.forecast(revenue, 7);
        assertThat(result.predictions()).allSatisfy(p -> assertThat(p.lower()).isGreaterThanOrEqualTo(0.0));
        assertThat(result.predictions()).anySatisfy(p -> assertThat(p.lower()).isZero());
    }

    @Test
    void veryShortHistoryFallsBackToThePlainAverage() {
        double[] revenue = new double[10];
        java.util.Arrays.fill(revenue, 50);
        Result result = ForecastModel.forecast(revenue, 3);

        assertThat(result.predictions()).extracting(Prediction::predicted).containsExactly(50.0, 50.0, 50.0);
        assertThat(result.backtestMapePercent()).isNull();   // too little history to measure accuracy
        assertThat(result.residualRmse()).isZero();
    }

    @Test
    void emptyHistoryForecastsZero() {
        Result result = ForecastModel.forecast(new double[0], 2);
        assertThat(result.predictions()).extracting(Prediction::predicted).containsExactly(0.0, 0.0);
    }

    @Test
    void onlyTheLastEightSameWeekdaysCount() {
        // 12 weeks: the first 4 weeks are 0, the last 8 weeks are 70 on every day.
        double[] revenue = new double[84];
        for (int i = 28; i < 84; i++) {
            revenue[i] = 70;
        }
        Result result = ForecastModel.forecast(revenue, 1);
        assertThat(result.predictions().get(0).predicted()).isEqualTo(70.0);
    }
}
