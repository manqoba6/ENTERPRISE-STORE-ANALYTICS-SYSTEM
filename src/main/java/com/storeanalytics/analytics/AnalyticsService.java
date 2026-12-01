package com.storeanalytics.analytics;

import com.storeanalytics.analytics.AnalyticsDtos.CategoryRow;
import com.storeanalytics.analytics.AnalyticsDtos.InventoryInsights;
import com.storeanalytics.analytics.AnalyticsDtos.LowStockItem;
import com.storeanalytics.analytics.AnalyticsDtos.Metrics;
import com.storeanalytics.analytics.AnalyticsDtos.Period;
import com.storeanalytics.analytics.AnalyticsDtos.ProductRow;
import com.storeanalytics.analytics.AnalyticsDtos.StoreRow;
import com.storeanalytics.analytics.AnalyticsDtos.SummaryResponse;
import com.storeanalytics.analytics.AnalyticsDtos.TrendPoint;
import com.storeanalytics.analytics.AnalyticsDtos.TrendResponse;
import com.storeanalytics.common.BadRequestException;
import com.storeanalytics.enterprise.Enterprise;
import com.storeanalytics.enterprise.EnterpriseRepository;
import com.storeanalytics.security.CurrentUser;
import com.storeanalytics.store.Store;
import com.storeanalytics.store.StoreAccessService;
import com.storeanalytics.store.StoreRepository;
import com.storeanalytics.store.StoreService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only reporting. Every query is scoped to the caller's enterprise and to the stores they may see
 * (all stores for Enterprise Administrators, assigned stores for everyone else). Only COMPLETED sales count.
 */
@Service
@Transactional(readOnly = true)
public class AnalyticsService {

    private static final int MAX_BUCKETS = 1000;
    private static final long MAX_RANGE_DAYS = 1830;   // about five years
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final NamedParameterJdbcTemplate jdbc;
    private final StoreService stores;
    private final StoreRepository storeRepository;
    private final StoreAccessService access;
    private final EnterpriseRepository enterprises;
    private final ZoneId zone;

    public AnalyticsService(NamedParameterJdbcTemplate jdbc, StoreService stores, StoreRepository storeRepository,
                            StoreAccessService access, EnterpriseRepository enterprises, AnalyticsProperties properties) {
        this.jdbc = jdbc;
        this.stores = stores;
        this.storeRepository = storeRepository;
        this.access = access;
        this.enterprises = enterprises;
        this.zone = ZoneId.of(properties.zone() == null ? "Africa/Johannesburg" : properties.zone());
    }

    /** storeIds == null means every store of the enterprise; empty means the user can see no store at all. */
    private record Scope(Long enterpriseId, Set<Long> storeIds, boolean none) {
    }

    private record SaleAgg(long count, BigDecimal net, BigDecimal tax, BigDecimal gross, BigDecimal discount) {
    }

    private record ItemAgg(long units, BigDecimal cogs) {
    }

    // ------------------------------------------------------------------ summary

    public SummaryResponse summary(Instant from, Instant to, Long storeId) {
        Period period = period(from, to);
        Scope scope = scope(storeId);

        Duration length = Duration.between(period.from(), period.to());
        Metrics current = metrics(scope, period.from(), period.to());
        Metrics previous = metrics(scope, period.from().minus(length), period.from());

        String currency = enterprises.findById(scope.enterpriseId()).map(Enterprise::getCurrencyCode).orElse("ZAR");
        return new SummaryResponse(period, storeId, currency, current, previous,
                changePercent(current.netRevenue(), previous.netRevenue()),
                changePercent(current.grossRevenue(), previous.grossRevenue()));
    }

    private Metrics metrics(Scope scope, Instant from, Instant to) {
        if (scope.none()) {
            return build(new SaleAgg(0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO), new ItemAgg(0, BigDecimal.ZERO));
        }
        MapSqlParameterSource p = params(scope, from, to);
        SaleAgg sales = jdbc.queryForObject("""
                SELECT COUNT(*) AS cnt,
                       COALESCE(SUM(s.subtotal - s.discount_amount), 0) AS net,
                       COALESCE(SUM(s.tax_amount), 0) AS tax,
                       COALESCE(SUM(s.total_amount), 0) AS gross,
                       COALESCE(SUM(s.discount_amount), 0) AS disc
                FROM sales s
                WHERE s.enterprise_id = :eid AND s.status = 'COMPLETED' AND s.sold_at >= :from AND s.sold_at < :to
                """ + storeFilter(scope, "s"), p,
                (rs, n) -> new SaleAgg(rs.getLong("cnt"), rs.getBigDecimal("net"), rs.getBigDecimal("tax"),
                        rs.getBigDecimal("gross"), rs.getBigDecimal("disc")));
        ItemAgg items = jdbc.queryForObject("""
                SELECT COALESCE(SUM(i.quantity), 0) AS units, COALESCE(SUM(i.quantity * i.unit_cost), 0) AS cogs
                FROM sale_items i
                JOIN sales s ON s.id = i.sale_id AND s.enterprise_id = i.enterprise_id
                WHERE s.enterprise_id = :eid AND s.status = 'COMPLETED' AND s.sold_at >= :from AND s.sold_at < :to
                """ + storeFilter(scope, "s"), p,
                (rs, n) -> new ItemAgg(rs.getLong("units"), rs.getBigDecimal("cogs")));
        return build(sales, items);
    }

    private static Metrics build(SaleAgg s, ItemAgg i) {
        BigDecimal profit = s.net().subtract(i.cogs());
        return new Metrics(s.count(), i.units(), money(s.net()), money(s.tax()), money(s.gross()), money(s.discount()),
                money(i.cogs()), money(profit), percent(profit, s.net()),
                s.count() == 0 ? null : perUnit(s.net(), s.count()), s.count() == 0 ? null : perUnit(s.gross(), s.count()));
    }

    // ------------------------------------------------------------------ trends

    public TrendResponse trends(Instant from, Instant to, Long storeId, Granularity granularity) {
        Period period = period(from, to);
        Scope scope = scope(storeId);

        List<LocalDate> buckets = buckets(period, granularity);
        if (buckets.size() > MAX_BUCKETS) {
            throw new BadRequestException("This range needs more than " + MAX_BUCKETS + " " + granularity.name().toLowerCase()
                    + " buckets, which is the maximum. Use a larger granularity or a shorter range.");
        }

        record SaleBucket(LocalDate day, long count, BigDecimal net, BigDecimal gross) {
        }
        record ItemBucket(LocalDate day, long units, BigDecimal cogs) {
        }
        Map<LocalDate, SaleBucket> saleBuckets = new HashMap<>();
        Map<LocalDate, ItemBucket> itemBuckets = new HashMap<>();

        if (!scope.none()) {
            MapSqlParameterSource p = params(scope, period.from(), period.to())
                    .addValue("gran", granularity.sqlUnit()).addValue("zone", zone.getId());
            jdbc.query("""
                    SELECT date_trunc(:gran, s.sold_at AT TIME ZONE :zone) AS bucket, COUNT(*) AS cnt,
                           SUM(s.subtotal - s.discount_amount) AS net, SUM(s.total_amount) AS gross
                    FROM sales s
                    WHERE s.enterprise_id = :eid AND s.status = 'COMPLETED' AND s.sold_at >= :from AND s.sold_at < :to
                    """ + storeFilter(scope, "s") + " GROUP BY 1",
                    p, (rs, n) -> new SaleBucket(rs.getObject("bucket", LocalDateTime.class).toLocalDate(),
                            rs.getLong("cnt"), rs.getBigDecimal("net"), rs.getBigDecimal("gross")))
                    .forEach(b -> saleBuckets.put(b.day(), b));
            jdbc.query("""
                    SELECT date_trunc(:gran, s.sold_at AT TIME ZONE :zone) AS bucket,
                           SUM(i.quantity) AS units, SUM(i.quantity * i.unit_cost) AS cogs
                    FROM sale_items i
                    JOIN sales s ON s.id = i.sale_id AND s.enterprise_id = i.enterprise_id
                    WHERE s.enterprise_id = :eid AND s.status = 'COMPLETED' AND s.sold_at >= :from AND s.sold_at < :to
                    """ + storeFilter(scope, "s") + " GROUP BY 1",
                    p, (rs, n) -> new ItemBucket(rs.getObject("bucket", LocalDateTime.class).toLocalDate(),
                            rs.getLong("units"), rs.getBigDecimal("cogs")))
                    .forEach(b -> itemBuckets.put(b.day(), b));
        }

        // Days, weeks or months without sales still appear, with zeros, so charts have no gaps.
        List<TrendPoint> points = new ArrayList<>();
        for (LocalDate day : buckets) {
            SaleBucket sb = saleBuckets.get(day);
            ItemBucket ib = itemBuckets.get(day);
            BigDecimal net = sb == null ? BigDecimal.ZERO : sb.net();
            BigDecimal gross = sb == null ? BigDecimal.ZERO : sb.gross();
            BigDecimal cogs = ib == null ? BigDecimal.ZERO : ib.cogs();
            points.add(new TrendPoint(day, sb == null ? 0 : sb.count(), ib == null ? 0 : ib.units(),
                    money(net), money(gross), money(net.subtract(cogs))));
        }
        return new TrendResponse(period, granularity, points);
    }

    private List<LocalDate> buckets(Period period, Granularity granularity) {
        LocalDate first = truncate(period.from().atZone(zone).toLocalDate(), granularity);
        LocalDate last = period.to().minusNanos(1).atZone(zone).toLocalDate();
        List<LocalDate> result = new ArrayList<>();
        for (LocalDate d = first; !d.isAfter(last); d = next(d, granularity)) {
            result.add(d);
            if (result.size() > MAX_BUCKETS) {
                break;   // far too many; the caller rejects the request
            }
        }
        return result;
    }

    private static LocalDate truncate(LocalDate d, Granularity g) {
        return switch (g) {
            case DAY -> d;
            case WEEK -> d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            case MONTH -> d.withDayOfMonth(1);
        };
    }

    private static LocalDate next(LocalDate d, Granularity g) {
        return switch (g) {
            case DAY -> d.plusDays(1);
            case WEEK -> d.plusWeeks(1);
            case MONTH -> d.plusMonths(1);
        };
    }

    // ------------------------------------------------------------------ store comparison

    public List<StoreRow> storeComparison(Instant from, Instant to) {
        Period period = period(from, to);
        Scope scope = scope(null);
        if (scope.none()) {
            return List.of();
        }
        List<Store> visible = scope.storeIds() == null
                ? storeRepository.findAllByEnterpriseId(scope.enterpriseId())
                : storeRepository.findAllById(scope.storeIds()).stream()
                        .filter(s -> s.getEnterpriseId().equals(scope.enterpriseId())).toList();

        record SaleRowAgg(long count, BigDecimal net, BigDecimal gross) {
        }
        record ItemRowAgg(long units, BigDecimal cogs) {
        }
        MapSqlParameterSource p = params(scope, period.from(), period.to());
        Map<Long, SaleRowAgg> saleAgg = new HashMap<>();
        Map<Long, ItemRowAgg> itemAgg = new HashMap<>();
        jdbc.query("""
                SELECT s.store_id, COUNT(*) AS cnt, SUM(s.subtotal - s.discount_amount) AS net, SUM(s.total_amount) AS gross
                FROM sales s
                WHERE s.enterprise_id = :eid AND s.status = 'COMPLETED' AND s.sold_at >= :from AND s.sold_at < :to
                """ + storeFilter(scope, "s") + " GROUP BY s.store_id", p,
                (rs, n) -> Map.entry(rs.getLong("store_id"), new SaleRowAgg(rs.getLong("cnt"), rs.getBigDecimal("net"), rs.getBigDecimal("gross"))))
                .forEach(e -> saleAgg.put(e.getKey(), e.getValue()));
        jdbc.query("""
                SELECT s.store_id, SUM(i.quantity) AS units, SUM(i.quantity * i.unit_cost) AS cogs
                FROM sale_items i
                JOIN sales s ON s.id = i.sale_id AND s.enterprise_id = i.enterprise_id
                WHERE s.enterprise_id = :eid AND s.status = 'COMPLETED' AND s.sold_at >= :from AND s.sold_at < :to
                """ + storeFilter(scope, "s") + " GROUP BY s.store_id", p,
                (rs, n) -> Map.entry(rs.getLong("store_id"), new ItemRowAgg(rs.getLong("units"), rs.getBigDecimal("cogs"))))
                .forEach(e -> itemAgg.put(e.getKey(), e.getValue()));

        // Every visible store appears, including those with no sales in the period.
        return visible.stream().map(store -> {
            SaleRowAgg sa = saleAgg.get(store.getId());
            ItemRowAgg ia = itemAgg.get(store.getId());
            long count = sa == null ? 0 : sa.count();
            BigDecimal net = sa == null ? BigDecimal.ZERO : sa.net();
            BigDecimal gross = sa == null ? BigDecimal.ZERO : sa.gross();
            BigDecimal profit = net.subtract(ia == null ? BigDecimal.ZERO : ia.cogs());
            return new StoreRow(store.getId(), store.getStoreCode(), store.getName(), count, ia == null ? 0 : ia.units(),
                    money(net), money(gross), money(profit), percent(profit, net), count == 0 ? null : perUnit(net, count));
        }).sorted(Comparator.comparing(StoreRow::netRevenue).reversed().thenComparing(StoreRow::storeCode)).toList();
    }

    // ------------------------------------------------------------------ products

    public enum RankBy { REVENUE, UNITS }

    public enum Direction { TOP, LOW }

    /**
     * TOP: products that sold, best first. LOW: active products that are in stock (somewhere you can see),
     * worst first, including products that did not sell at all.
     */
    public List<ProductRow> products(Instant from, Instant to, Long storeId, Direction direction, RankBy rankBy, int limit) {
        if (limit < 1 || limit > 100) {
            throw new BadRequestException("limit must be between 1 and 100.");
        }
        Period period = period(from, to);
        Scope scope = scope(storeId);
        if (scope.none()) {
            return List.of();
        }
        MapSqlParameterSource p = params(scope, period.from(), period.to()).addValue("limit", limit);

        String extraWhere = "";
        String having = "";
        if (direction == Direction.LOW) {
            extraWhere = " AND p.active = TRUE AND EXISTS (SELECT 1 FROM inventory inv WHERE inv.enterprise_id = :eid"
                    + " AND inv.product_id = p.id AND inv.quantity_on_hand > 0"
                    + (scope.storeIds() == null ? "" : " AND inv.store_id IN (:storeIds)") + ")";
        } else {
            having = " HAVING COALESCE(SUM(i.quantity), 0) > 0";
        }
        String orderColumn = rankBy == RankBy.UNITS ? "units" : "revenue";   // whitelisted, never user text
        String orderDirection = direction == Direction.TOP ? "DESC" : "ASC";

        String sql = """
                SELECT p.id, p.sku, p.name, c.name AS category,
                       COALESCE(SUM(i.quantity), 0) AS units,
                       COALESCE(SUM(i.line_total), 0) AS revenue,
                       COALESCE(SUM(i.quantity * i.unit_cost), 0) AS cogs
                FROM products p
                JOIN categories c ON c.id = p.category_id AND c.enterprise_id = p.enterprise_id
                LEFT JOIN (
                    SELECT it.product_id, it.quantity, it.line_total, it.unit_cost
                    FROM sale_items it
                    JOIN sales s ON s.id = it.sale_id AND s.enterprise_id = it.enterprise_id
                    WHERE s.enterprise_id = :eid AND s.status = 'COMPLETED' AND s.sold_at >= :from AND s.sold_at < :to
                    """ + storeFilter(scope, "s") + """
                ) i ON i.product_id = p.id
                WHERE p.enterprise_id = :eid
                """ + extraWhere + """
                GROUP BY p.id, p.sku, p.name, c.name
                """ + having + " ORDER BY " + orderColumn + " " + orderDirection + ", p.id LIMIT :limit";

        return jdbc.query(sql, p, (rs, n) -> {
            BigDecimal revenue = rs.getBigDecimal("revenue");
            BigDecimal cogs = rs.getBigDecimal("cogs");
            BigDecimal profit = revenue.subtract(cogs);
            return new ProductRow(rs.getLong("id"), rs.getString("sku"), rs.getString("name"), rs.getString("category"),
                    rs.getLong("units"), money(revenue), money(cogs), money(profit), percent(profit, revenue));
        });
    }

    // ------------------------------------------------------------------ categories

    public List<CategoryRow> categories(Instant from, Instant to, Long storeId) {
        Period period = period(from, to);
        Scope scope = scope(storeId);
        if (scope.none()) {
            return List.of();
        }
        record Raw(Long id, String name, long units, BigDecimal revenue, BigDecimal cogs) {
        }
        List<Raw> raw = jdbc.query("""
                SELECT c.id, c.name, SUM(i.quantity) AS units, SUM(i.line_total) AS revenue, SUM(i.quantity * i.unit_cost) AS cogs
                FROM sale_items i
                JOIN sales s ON s.id = i.sale_id AND s.enterprise_id = i.enterprise_id
                JOIN products p ON p.id = i.product_id AND p.enterprise_id = i.enterprise_id
                JOIN categories c ON c.id = p.category_id AND c.enterprise_id = p.enterprise_id
                WHERE s.enterprise_id = :eid AND s.status = 'COMPLETED' AND s.sold_at >= :from AND s.sold_at < :to
                """ + storeFilter(scope, "s") + " GROUP BY c.id, c.name ORDER BY revenue DESC, c.name",
                params(scope, period.from(), period.to()),
                (rs, n) -> new Raw(rs.getLong("id"), rs.getString("name"), rs.getLong("units"),
                        rs.getBigDecimal("revenue"), rs.getBigDecimal("cogs")));

        BigDecimal total = raw.stream().map(Raw::revenue).reduce(BigDecimal.ZERO, BigDecimal::add);
        return raw.stream().map(r -> new CategoryRow(r.id(), r.name(), r.units(), money(r.revenue()),
                percent(r.revenue(), total), money(r.revenue().subtract(r.cogs())))).toList();
    }

    // ------------------------------------------------------------------ inventory insights

    public InventoryInsights inventoryInsights(Long storeId, int lowStockLimit) {
        if (lowStockLimit < 1 || lowStockLimit > 100) {
            throw new BadRequestException("limit must be between 1 and 100.");
        }
        Scope scope = scope(storeId);
        if (scope.none()) {
            return new InventoryInsights(storeId, 0, 0, 0, 0, money(BigDecimal.ZERO), money(BigDecimal.ZERO), List.of());
        }
        MapSqlParameterSource p = new MapSqlParameterSource().addValue("eid", scope.enterpriseId()).addValue("limit", lowStockLimit);
        String storeClause = "";
        if (scope.storeIds() != null) {
            p.addValue("storeIds", scope.storeIds());
            storeClause = " AND i.store_id IN (:storeIds)";
        }

        record Totals(long tracked, long units, long low, long out, BigDecimal cost, BigDecimal retail) {
        }
        Totals totals = jdbc.queryForObject("""
                SELECT COUNT(*) AS tracked,
                       COALESCE(SUM(i.quantity_on_hand), 0) AS units,
                       COUNT(*) FILTER (WHERE p.active AND i.quantity_on_hand <= i.reorder_level) AS low,
                       COUNT(*) FILTER (WHERE p.active AND i.quantity_on_hand = 0) AS out_of_stock,
                       COALESCE(SUM(i.quantity_on_hand * p.cost_price), 0) AS cost_value,
                       COALESCE(SUM(i.quantity_on_hand * p.selling_price), 0) AS retail_value
                FROM inventory i
                JOIN products p ON p.id = i.product_id AND p.enterprise_id = i.enterprise_id
                WHERE i.enterprise_id = :eid
                """ + storeClause, p,
                (rs, n) -> new Totals(rs.getLong("tracked"), rs.getLong("units"), rs.getLong("low"), rs.getLong("out_of_stock"),
                        rs.getBigDecimal("cost_value"), rs.getBigDecimal("retail_value")));

        List<LowStockItem> low = jdbc.query("""
                SELECT i.store_id, st.store_code, p.id AS product_id, p.sku, p.name, i.quantity_on_hand, i.reorder_level
                FROM inventory i
                JOIN products p ON p.id = i.product_id AND p.enterprise_id = i.enterprise_id
                JOIN stores st ON st.id = i.store_id AND st.enterprise_id = i.enterprise_id
                WHERE i.enterprise_id = :eid AND p.active AND i.quantity_on_hand <= i.reorder_level
                """ + storeClause + " ORDER BY (i.quantity_on_hand - i.reorder_level), p.sku, st.store_code LIMIT :limit", p,
                (rs, n) -> new LowStockItem(rs.getLong("store_id"), rs.getString("store_code"), rs.getLong("product_id"),
                        rs.getString("sku"), rs.getString("name"), rs.getInt("quantity_on_hand"), rs.getInt("reorder_level")));

        return new InventoryInsights(storeId, totals.tracked(), totals.units(), totals.low(), totals.out(),
                money(totals.cost()), money(totals.retail()), low);
    }

    // ------------------------------------------------------------------ shared helpers

    private Period period(Instant from, Instant to) {
        Instant end = to != null ? to : Instant.now();
        Instant start = from != null ? from : end.minus(30, ChronoUnit.DAYS);
        if (!start.isBefore(end)) {
            throw new BadRequestException("'from' must be earlier than 'to'.");
        }
        if (Duration.between(start, end).toDays() > MAX_RANGE_DAYS) {
            throw new BadRequestException("The period cannot be longer than five years.");
        }
        return new Period(start, end, zone.getId());
    }

    private Scope scope(Long storeId) {
        Long enterpriseId = CurrentUser.enterpriseId();
        if (storeId != null) {
            stores.find(storeId);                 // 404 if it is not in the caller's enterprise
            access.requireAccess(storeId);        // 404 if the caller has no access to it
            return new Scope(enterpriseId, Set.of(storeId), false);
        }
        if (access.hasEnterpriseWideAccess()) {
            return new Scope(enterpriseId, null, false);
        }
        Set<Long> assigned = access.assignedStoreIds();
        return new Scope(enterpriseId, assigned, assigned.isEmpty());
    }

    private static MapSqlParameterSource params(Scope scope, Instant from, Instant to) {
        MapSqlParameterSource p = new MapSqlParameterSource()
                .addValue("eid", scope.enterpriseId())
                .addValue("from", OffsetDateTime.ofInstant(from, ZoneOffset.UTC))
                .addValue("to", OffsetDateTime.ofInstant(to, ZoneOffset.UTC));
        if (scope.storeIds() != null) {
            p.addValue("storeIds", scope.storeIds());
        }
        return p;
    }

    private static String storeFilter(Scope scope, String alias) {
        return scope.storeIds() == null ? "" : " AND " + alias + ".store_id IN (:storeIds)";
    }

    private static BigDecimal money(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal perUnit(BigDecimal total, long count) {
        return total.divide(BigDecimal.valueOf(count), 2, RoundingMode.HALF_UP);
    }

    private static BigDecimal percent(BigDecimal part, BigDecimal whole) {
        return whole.signum() == 0 ? null : part.multiply(HUNDRED).divide(whole, 2, RoundingMode.HALF_UP);
    }

    private static BigDecimal changePercent(BigDecimal current, BigDecimal previous) {
        return previous.signum() == 0 ? null : current.subtract(previous).multiply(HUNDRED).divide(previous, 2, RoundingMode.HALF_UP);
    }
}
