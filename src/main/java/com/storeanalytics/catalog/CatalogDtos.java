package com.storeanalytics.catalog;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;

public final class CatalogDtos {

    private CatalogDtos() {
    }

    // ---------- categories ----------

    public record CategoryRequest(
            @NotBlank @Size(max = 100) String name,
            @Size(max = 255) String description) {
    }

    public record CategoryResponse(Long id, String name, String description, Instant createdAt) {
        public static CategoryResponse from(Category c) {
            return new CategoryResponse(c.getId(), c.getName(), c.getDescription(), c.getCreatedAt());
        }
    }

    // ---------- products ----------

    public record CreateProductRequest(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9._-]{1,50}", message = "must be 1 to 50 letters, digits, dots, hyphens or underscores") String sku,
            @NotBlank @Size(max = 150) String name,
            @Size(max = 2000) String description,
            @NotNull Long categoryId,
            @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal sellingPrice,
            @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal costPrice) {
    }

    /** The SKU cannot be changed. Price changes apply to future sales only; past sales keep their own snapshot. */
    public record UpdateProductRequest(
            @NotBlank @Size(max = 150) String name,
            @Size(max = 2000) String description,
            @NotNull Long categoryId,
            @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal sellingPrice,
            @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal costPrice,
            @NotNull Boolean active) {
    }

    /** costPrice is null for roles that may not see margins (Staff Users). */
    public record ProductResponse(Long id, String sku, String name, String description, Long categoryId,
                                  String categoryName, BigDecimal sellingPrice, BigDecimal costPrice,
                                  boolean active, Instant createdAt, Instant updatedAt) {
    }
}
