package com.storeanalytics.imports;

import java.time.Instant;
import java.util.List;

public final class ImportDtos {

    private ImportDtos() {
    }

    public record RowErrorResponse(int rowNumber, String saleRef, String message) {
    }

    /** errors is null in list responses and filled in when a single batch is fetched or uploaded. */
    public record BatchResponse(Long id, String fileName, String importType, ImportStatus status, boolean affectStock,
                                int totalRows, int successfulRows, int failedRows, int salesCreated,
                                Long uploadedByUserId, Instant createdAt, List<RowErrorResponse> errors,
                                boolean errorsTruncated) {
    }
}
