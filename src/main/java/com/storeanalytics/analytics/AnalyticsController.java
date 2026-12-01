package com.storeanalytics.analytics;

import com.storeanalytics.analytics.AnalyticsDtos.CategoryRow;
import com.storeanalytics.analytics.AnalyticsDtos.InventoryInsights;
import com.storeanalytics.analytics.AnalyticsDtos.ProductRow;
import com.storeanalytics.analytics.AnalyticsDtos.StoreRow;
import com.storeanalytics.analytics.AnalyticsDtos.SummaryResponse;
import com.storeanalytics.analytics.AnalyticsDtos.TrendResponse;
import java.time.Instant;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Dashboard data. Permission matrix: Enterprise Administrators (all stores), Store Managers and Business
 * Analysts (assigned stores). 'from' is inclusive and 'to' exclusive, as ISO-8601 instants; the default is the
 * last 30 days. Staff Users have no access.
 */
@RestController
@RequestMapping("/api/analytics")
@PreAuthorize("hasAnyRole('ENTERPRISE_ADMIN','STORE_MANAGER','BUSINESS_ANALYST')")
public class AnalyticsController {

    private final AnalyticsService service;

    public AnalyticsController(AnalyticsService service) {
        this.service = service;
    }

    /** Summary cards: revenue (net and gross), sales count, units, profit, margin, averages, and the previous period. */
    @GetMapping("/summary")
    public SummaryResponse summary(
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(name = "storeId", required = false) Long storeId) {
        return service.summary(from, to, storeId);
    }

    /** Revenue and sales over time. granularity = DAY (default), WEEK (Monday start) or MONTH. */
    @GetMapping("/trends")
    public TrendResponse trends(
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(name = "storeId", required = false) Long storeId,
            @RequestParam(name = "granularity", defaultValue = "DAY") Granularity granularity) {
        return service.trends(from, to, storeId, granularity);
    }

    /** One row per store you can see, best first. */
    @GetMapping("/stores")
    public List<StoreRow> stores(
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
        return service.storeComparison(from, to);
    }

    /** direction = TOP (default) or LOW; rankBy = REVENUE (default) or UNITS; limit 1 to 100 (default 10). */
    @GetMapping("/products")
    public List<ProductRow> products(
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(name = "storeId", required = false) Long storeId,
            @RequestParam(name = "direction", defaultValue = "TOP") AnalyticsService.Direction direction,
            @RequestParam(name = "rankBy", defaultValue = "REVENUE") AnalyticsService.RankBy rankBy,
            @RequestParam(name = "limit", defaultValue = "10") int limit) {
        return service.products(from, to, storeId, direction, rankBy, limit);
    }

    /** Category contribution to revenue, largest first, with each category's share of the total. */
    @GetMapping("/categories")
    public List<CategoryRow> categories(
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(name = "storeId", required = false) Long storeId) {
        return service.categories(from, to, storeId);
    }

    /** Stock levels, stock value and the lowest-stock items. */
    @GetMapping("/inventory")
    public InventoryInsights inventory(
            @RequestParam(name = "storeId", required = false) Long storeId,
            @RequestParam(name = "limit", defaultValue = "20") int limit) {
        return service.inventoryInsights(storeId, limit);
    }
}
