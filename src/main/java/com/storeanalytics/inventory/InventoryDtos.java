package com.storeanalytics.inventory;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;

public final class InventoryDtos {

    private InventoryDtos() {
    }

    /** RESTOCK and RETURN need a positive quantity; ADJUSTMENT may be negative but needs a note. SALE is reserved. */
    public record AdjustRequest(
            @NotNull Long storeId,
            @NotNull Long productId,
            @NotNull MovementType movementType,
            @NotNull Integer quantityDelta,
            @Size(max = 255) String note) {
    }

    public record ReorderLevelRequest(
            @NotNull Long storeId,
            @NotNull Long productId,
            @NotNull @Min(0) Integer reorderLevel) {
    }

    public record InventoryResponse(Long id, Long storeId, String storeCode, Long productId, String sku,
                                    String productName, int quantityOnHand, int reorderLevel, boolean lowStock,
                                    Instant updatedAt) {
    }

    public record MovementResponse(Long id, Long storeId, Long productId, String sku, String productName,
                                   MovementType movementType, int quantityDelta, int quantityAfter,
                                   Long createdByUserId, Long relatedSaleId, String note, Instant createdAt) {
    }
}
