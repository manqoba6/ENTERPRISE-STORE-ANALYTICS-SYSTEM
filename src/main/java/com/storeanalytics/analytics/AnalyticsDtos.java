package com.storeanalytics.analytics;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Money definitions used everywhere:
 * <ul>
 *   <li><b>netRevenue</b> = subtotal minus discounts (tax excluded)</li>
 *   <li><b>taxCollected</b> = tax charged</li>
 *   <li><b>grossRevenue</b> = netRevenue + taxCollected (what customers paid)</li>
 *   <li><b>grossProfit</b> = netRevenue minus cost of goods sold</li>
 * </ul>
 * Only COMPLETED sales count; voided sales are excluded.
 */
public final class AnalyticsDtos {

    private AnalyticsDtos() {
    }

    public record Period(Instant from, Instant to, String timeZone) {
    }

    public record Metrics(long salesCount, long unitsSold, BigDecimal netRevenue, BigDecimal taxCollected,
                          BigDecimal grossRevenue, BigDecimal discountTotal, BigDecimal costOfGoodsSold,
                          BigDecimal grossProfit, BigDecimal grossMarginPercent,
                          BigDecimal averageNetTransactionValue, BigDecimal averageGrossTransactionValue) {
    }

    /** previous is the period of equal length immediately before; change percentages are null when it had no revenue. */
    public record SummaryResponse(Period period, Long storeId, String currencyCode, Metrics current, Metrics previous,
                                  BigDecimal netRevenueChangePercent, BigDecimal grossRevenueChangePercent) {
    }

    public record TrendPoint(LocalDate periodStart, long salesCount, long unitsSold, BigDecimal netRevenue,
                             BigDecimal grossRevenue, BigDecimal grossProfit) {
    }

    public record TrendResponse(Period period, Granularity granularity, List<TrendPoint> points) {
    }

    public record StoreRow(Long storeId, String storeCode, String storeName, long salesCount, long unitsSold,
                           BigDecimal netRevenue, BigDecimal grossRevenue, BigDecimal grossProfit,
                           BigDecimal grossMarginPercent, BigDecimal averageNetTransactionValue) {
    }

    /** revenue is the sum of line totals: tax-exclusive and before sale-level discounts. */
    public record ProductRow(Long productId, String sku, String name, String category, long unitsSold,
                             BigDecimal revenue, BigDecimal costOfGoodsSold, BigDecimal grossProfit,
                             BigDecimal grossMarginPercent) {
    }

    public record CategoryRow(Long categoryId, String name, long unitsSold, BigDecimal revenue,
                              BigDecimal sharePercent, BigDecimal grossProfit) {
    }

    public record LowStockItem(Long storeId, String storeCode, Long productId, String sku, String name,
                               int quantityOnHand, int reorderLevel) {
    }

    /** Low and out-of-stock counts consider active products only. Stock values use current product prices. */
    public record InventoryInsights(Long storeId, long trackedItems, long unitsOnHand, long lowStockCount,
                                    long outOfStockCount, BigDecimal stockValueAtCost, BigDecimal stockValueAtRetail,
                                    List<LowStockItem> lowStockItems) {
    }
}
