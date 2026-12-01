package com.storeanalytics.inventory;

import com.storeanalytics.common.PageResponse;
import com.storeanalytics.inventory.InventoryDtos.MovementResponse;
import java.time.Instant;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/stock-movements")
public class StockMovementController {

    /** GET /api/stock-movements?storeId=1&productId=2&type=RESTOCK&from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z */
    @GetMapping
    @PreAuthorize("hasAnyRole('ENTERPRISE_ADMIN','STORE_MANAGER')")
    public PageResponse<MovementResponse> list(
            @RequestParam(name = "storeId", required = false) Long storeId,
            @RequestParam(name = "productId", required = false) Long productId,
            @RequestParam(name = "type", required = false) MovementType type,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @PageableDefault(size = 20, sort = {"createdAt", "id"}, direction = Sort.Direction.DESC) Pageable pageable) {
        return service.listMovements(storeId, productId, type, from, to, pageable);
    }

    private final InventoryService service;

    public StockMovementController(InventoryService service) {
        this.service = service;
    }
}
