package com.storeanalytics.forecast;

import com.storeanalytics.audit.AuditService;
import com.storeanalytics.analytics.AnalyticsProperties;
import com.storeanalytics.common.BadRequestException;
import com.storeanalytics.forecast.ForecastDtos.AccuracyPoint;
import com.storeanalytics.forecast.ForecastDtos.AccuracyResponse;
import com.storeanalytics.forecast.ForecastDtos.ForecastRow;
import com.storeanalytics.forecast.ForecastDtos.GenerateRequest;
import com.storeanalytics.forecast.ForecastDtos.GenerateResponse;
import com.storeanalytics.security.CurrentUser;
import com.storeanalytics.store.Store;
import com.storeanalytics.store.StoreAccessService;
import com.storeanalytics.store.StoreRepository;
import com.storeanalytics.store.StoreScope;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ForecastService {

    private static final int DEFAULT_HORIZON_DAYS = 14;
    private static final int MAX_TRAINING_DAYS = 84;     // 12 weeks of history
    private static final int MIN_HISTORY_DAYS = 56;      // 8 weeks
    private static final int MAX_LIST_DAYS = 366;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final NamedParameterJdbcTemplate jdbc;
    private final SalesForecastRepository forecasts;
    private final StoreRepository storeRepository;
    private final StoreAccessService access;
    private final ZoneId zone;

    private final AuditService audit;

    public ForecastService(NamedParameterJdbcTemplate jdbc, SalesForecastRepository forecasts, StoreRepository storeRepository,
                           StoreAccessService access, AnalyticsProperties properties, AuditService audit) {
        this.audit = audit;
        this.jdbc = jdbc;
        this.forecasts = forecasts;
        this.storeRepository = storeRepository;
        this.access = access;
        this.zone = ZoneId.of(properties.zone() == null ? "Africa/Johannesburg" : properties.zone());
    }

    // ------------------------------------------------------------------ generate

    /**
     * Forecasts a store's daily net revenue from today onwards and stores the result. Needs at least 8 weeks of
     * sales history (up to the last 12 weeks are used; today is excluded because it is not finished).
     * Earlier forecasts are kept so their accuracy can be checked later.
     */
    @Transactional
    public GenerateResponse generate(GenerateRequest request) {
        Long enterpriseId = CurrentUser.enterpriseId();
        Long storeId = request.storeId();
        StoreScope scope = access.resolveScope(storeId);   // 404 for foreign or inaccessible stores
        int horizon = request.horizonDays() == null ? DEFAULT_HORIZON_DAYS : request.horizonDays();

        LocalDate today = LocalDate.now(zone);
        LocalDate windowStart = today.minusDays(MAX_TRAINING_DAYS);

        LocalDate firstSale = firstSaleDate(scope.enterpriseId(), storeId);
        if (firstSale == null) {
            throw new BadRequestException("This store has no sales yet, so there is nothing to forecast from.");
        }
        LocalDate start = firstSale.isAfter(windowStart) ? firstSale : windowStart;
        int historyDays = (int) ChronoUnit.DAYS.between(start, today);
        if (historyDays < MIN_HISTORY_DAYS) {
            throw new BadRequestException("Not enough history: a forecast needs at least " + MIN_HISTORY_DAYS
                    + " days (8 weeks) of sales and this store has " + Math.max(historyDays, 0) + ".");
        }

        Map<LocalDate, BigDecimal> daily = dailyNetRevenue(enterpriseId, storeId, start, today);
        double[] revenue = new double[historyDays];
        for (int i = 0; i < historyDays; i++) {
            revenue[i] = daily.getOrDefault(start.plusDays(i), BigDecimal.ZERO).doubleValue();
        }

        ForecastModel.Result result = ForecastModel.forecast(revenue, horizon);
        Store store = storeRepository.findByIdAndEnterpriseId(storeId, enterpriseId).orElseThrow();
        LocalDate trainingEnd = today.minusDays(1);

        List<SalesForecast> rows = new ArrayList<>();
        for (ForecastModel.Prediction p : result.predictions()) {
            SalesForecast f = new SalesForecast();
            f.setEnterpriseId(enterpriseId);
            f.setStoreId(storeId);
            f.setForecastDate(start.plusDays(p.dayIndex()));        // dayIndex historyDays is today
            f.setPredictedRevenue(money(p.predicted()));
            f.setLowerBound(money(p.lower()));
            f.setUpperBound(money(p.upper()));
            f.setModelName(ForecastModel.NAME);
            f.setTrainingStartDate(start);
            f.setTrainingEndDate(trainingEnd);
            f.setGeneratedByUserId(CurrentUser.get().userId());
            rows.add(f);
        }
        List<SalesForecast> saved = forecasts.saveAll(rows);

        audit.log("FORECAST_GENERATED", "STORE", storeId, "horizonDays=" + horizon + ", historyDays=" + historyDays);
        List<ForecastRow> responseRows = saved.stream().map(f -> toRow(f, store.getStoreCode())).toList();
        BigDecimal mape = result.backtestMapePercent() == null ? null
                : BigDecimal.valueOf(result.backtestMapePercent()).setScale(2, RoundingMode.HALF_UP);
        return new GenerateResponse(storeId, ForecastModel.NAME, start, trainingEnd, historyDays, mape,
                ForecastModel.INTERVAL_CONFIDENCE_PERCENT, responseRows);
    }

    // ------------------------------------------------------------------ read

    /** The latest forecast for each store and date between from and to (default: today to 30 days ahead). */
    @Transactional(readOnly = true)
    public List<ForecastRow> list(Long storeId, LocalDate from, LocalDate to) {
        StoreScope scope = access.resolveScope(storeId);
        LocalDate start = from != null ? from : LocalDate.now(zone);
        LocalDate end = to != null ? to : start.plusDays(30);
        if (end.isBefore(start)) {
            throw new BadRequestException("'to' must not be before 'from'.");
        }
        if (ChronoUnit.DAYS.between(start, end) > MAX_LIST_DAYS) {
            throw new BadRequestException("The date range cannot be longer than " + MAX_LIST_DAYS + " days.");
        }
        if (scope.none()) {
            return List.of();
        }
        MapSqlParameterSource p = new MapSqlParameterSource().addValue("eid", scope.enterpriseId())
                .addValue("from", start).addValue("to", end);
        String storeFilter = "";
        if (scope.storeIds() != null) {
            p.addValue("storeIds", scope.storeIds());
            storeFilter = " AND f.store_id IN (:storeIds)";
        }
        return jdbc.query("""
                SELECT DISTINCT ON (f.store_id, f.forecast_date)
                       f.store_id, st.store_code, f.forecast_date, f.predicted_revenue, f.lower_bound, f.upper_bound,
                       f.model_name, f.training_start_date, f.training_end_date, f.generated_at
                FROM sales_forecasts f
                JOIN stores st ON st.id = f.store_id AND st.enterprise_id = f.enterprise_id
                WHERE f.enterprise_id = :eid AND f.forecast_date >= :from AND f.forecast_date <= :to
                """ + storeFilter + """
                ORDER BY f.store_id, f.forecast_date, f.generated_at DESC, f.id DESC
                """, p, (rs, n) -> new ForecastRow(rs.getLong("store_id"), rs.getString("store_code"),
                rs.getObject("forecast_date", LocalDate.class), rs.getBigDecimal("predicted_revenue"),
                rs.getBigDecimal("lower_bound"), rs.getBigDecimal("upper_bound"), rs.getString("model_name"),
                rs.getObject("training_start_date", LocalDate.class), rs.getObject("training_end_date", LocalDate.class),
                rs.getObject("generated_at", OffsetDateTime.class).toInstant()));
    }

    /** Compares the latest forecast of each past day (yesterday and earlier) with the revenue that was actually made. */
    @Transactional(readOnly = true)
    public AccuracyResponse accuracy(Long storeId, int days) {
        if (storeId == null) {
            throw new BadRequestException("storeId is required.");
        }
        if (days < 1 || days > 90) {
            throw new BadRequestException("days must be between 1 and 90.");
        }
        StoreScope scope = access.resolveScope(storeId);
        LocalDate today = LocalDate.now(zone);
        LocalDate from = today.minusDays(days);
        LocalDate to = today.minusDays(1);

        List<ForecastRow> past = list(storeId, from, to);
        Map<LocalDate, BigDecimal> actuals = dailyNetRevenue(scope.enterpriseId(), storeId, from, today);

        List<AccuracyPoint> points = new ArrayList<>();
        BigDecimal apeSum = BigDecimal.ZERO;
        int apeCount = 0;
        int withinCount = 0;
        for (ForecastRow f : past) {
            BigDecimal actual = actuals.getOrDefault(f.forecastDate(), BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
            BigDecimal ape = null;
            if (actual.signum() > 0) {
                ape = actual.subtract(f.predictedRevenue()).abs().multiply(HUNDRED).divide(actual, 2, RoundingMode.HALF_UP);
                apeSum = apeSum.add(ape);
                apeCount++;
            }
            boolean within = f.lowerBound() != null && f.upperBound() != null
                    && actual.compareTo(f.lowerBound()) >= 0 && actual.compareTo(f.upperBound()) <= 0;
            if (within) {
                withinCount++;
            }
            points.add(new AccuracyPoint(f.forecastDate(), f.predictedRevenue(), f.lowerBound(), f.upperBound(), actual, ape, within));
        }
        BigDecimal mape = apeCount == 0 ? null : apeSum.divide(BigDecimal.valueOf(apeCount), 2, RoundingMode.HALF_UP);
        BigDecimal withinPercent = points.isEmpty() ? null
                : BigDecimal.valueOf(withinCount).multiply(HUNDRED).divide(BigDecimal.valueOf(points.size()), 2, RoundingMode.HALF_UP);
        return new AccuracyResponse(storeId, from, to, points.size(), mape, withinPercent, points);
    }

    // ------------------------------------------------------------------ helpers

    /** Net revenue (tax excluded, after discounts) per local day for [fromDay, toDay) of completed sales in one store. */
    private Map<LocalDate, BigDecimal> dailyNetRevenue(Long enterpriseId, Long storeId, LocalDate fromDay, LocalDate toDay) {
        MapSqlParameterSource p = new MapSqlParameterSource()
                .addValue("eid", enterpriseId).addValue("sid", storeId).addValue("zone", zone.getId())
                .addValue("from", OffsetDateTime.ofInstant(fromDay.atStartOfDay(zone).toInstant(), ZoneOffset.UTC))
                .addValue("to", OffsetDateTime.ofInstant(toDay.atStartOfDay(zone).toInstant(), ZoneOffset.UTC));
        Map<LocalDate, BigDecimal> result = new HashMap<>();
        jdbc.query("""
                SELECT CAST(s.sold_at AT TIME ZONE :zone AS date) AS local_day, SUM(s.subtotal - s.discount_amount) AS net
                FROM sales s
                WHERE s.enterprise_id = :eid AND s.store_id = :sid AND s.status = 'COMPLETED'
                  AND s.sold_at >= :from AND s.sold_at < :to
                GROUP BY 1
                """, p, (rs, n) -> Map.entry(rs.getObject("local_day", LocalDate.class), rs.getBigDecimal("net")))
                .forEach(e -> result.put(e.getKey(), e.getValue()));
        return result;
    }

    private LocalDate firstSaleDate(Long enterpriseId, Long storeId) {
        MapSqlParameterSource p = new MapSqlParameterSource()
                .addValue("eid", enterpriseId).addValue("sid", storeId).addValue("zone", zone.getId());
        return jdbc.queryForObject("""
                SELECT MIN(CAST(s.sold_at AT TIME ZONE :zone AS date))
                FROM sales s
                WHERE s.enterprise_id = :eid AND s.store_id = :sid AND s.status = 'COMPLETED'
                """, p, (rs, n) -> rs.getObject(1, LocalDate.class));
    }

    private static ForecastRow toRow(SalesForecast f, String storeCode) {
        return new ForecastRow(f.getStoreId(), storeCode, f.getForecastDate(), f.getPredictedRevenue(), f.getLowerBound(),
                f.getUpperBound(), f.getModelName(), f.getTrainingStartDate(), f.getTrainingEndDate(), f.getGeneratedAt());
    }

    private static BigDecimal money(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP);
    }
}
