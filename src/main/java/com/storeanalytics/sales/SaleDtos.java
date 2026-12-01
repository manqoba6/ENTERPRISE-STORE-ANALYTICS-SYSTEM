package com.storeanalytics.sales;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public final class SaleDtos {

    private SaleDtos() {
    }

    /** Prices are never sent by the client: the server uses the product's current selling and cost price. */
    public record LineRequest(
            @NotNull Long productId,
            @NotNull @Min(1) @Max(100000) Integer quantity) {
    }

    /** soldAt is optional (default: now) and may only be set by administrators and managers, for back-capturing. */
    public record CreateRequest(
            @NotNull Long storeId,
            @NotNull PaymentMethod paymentMethod,
            @DecimalMin("0.00") @Digits(integer = 12, fraction = 2) BigDecimal discountAmount,
            Instant soldAt,
            @NotEmpty @Size(max = 100) List<@Valid LineRequest> items) {
    }

    public record VoidRequest(@NotBlank @Size(max = 255) String reason) {
    }

    /** unitCost is null for Staff Users (margin data). */
    public record ItemResponse(Long id, Long productId, String sku, String productName, int quantity,
                               BigDecimal unitPrice, BigDecimal unitCost, BigDecimal lineTotal) {
    }

    public record SaleResponse(Long id, String saleNumber, Long storeId, String storeCode, Long cashierUserId,
                               String currencyCode, SaleStatus status, PaymentMethod paymentMethod,
                               BigDecimal subtotal, BigDecimal discountAmount, BigDecimal taxAmount, BigDecimal totalAmount,
                               Instant soldAt, Instant voidedAt, String voidReason, List<ItemResponse> items) {
    }

    public record SaleSummary(Long id, String saleNumber, Long storeId, String storeCode, Long cashierUserId,
                              SaleStatus status, PaymentMethod paymentMethod, BigDecimal totalAmount, Instant soldAt,
                              String currencyCode) {
    }
}
