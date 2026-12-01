package com.storeanalytics.inventory;

import com.storeanalytics.common.PageResponse;
import com.storeanalytics.inventory.InventoryDtos.AdjustRequest;
import com.storeanalytics.inventory.InventoryDtos.InventoryResponse;
import com.storeanalytics.inventory.InventoryDtos.MovementResponse;
import com.storeanalytics.inventory.InventoryDtos.ReorderLevelRequest;
import jakarta.validation.Valid;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/inventory")
public class InventoryController {

    // Permission matrix: Enterprise Admin full, Store Manager for assigned stores, Staff view only.
    private static final String MANAGE = "hasAnyRole('ENTERPRISE_ADMIN','STORE_MANAGER')";
    private static final String VIEW = "hasAnyRole('ENTERPRISE_ADMIN','STORE_MANAGER','STAFF')";

    private final InventoryService service;

    public InventoryController(InventoryService service) {
        this.service = service;
    }

    /** GET /api/inventory?storeId=1&q=cola&lowStock=true&page=0&size=20 */
    @GetMapping
    @PreAuthorize(VIEW)
    public PageResponse<InventoryResponse> list(
            @RequestParam(name = "storeId", required = false) Long storeId,
            @RequestParam(name = "productId", required = false) Long productId,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "lowStock", required = false) Boolean lowStock,
            @PageableDefault(size = 20, sort = "updatedAt", direction = org.springframework.data.domain.Sort.Direction.DESC) Pageable pageable) {
        return service.list(storeId, productId, q, lowStock, pageable);
    }

    @PostMapping("/adjustments")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(MANAGE)
    public MovementResponse adjust(@Valid @RequestBody AdjustRequest request) {
        return service.adjust(request);
    }

    @PutMapping("/reorder-level")
    @PreAuthorize(MANAGE)
    public InventoryResponse setReorderLevel(@Valid @RequestBody ReorderLevelRequest request) {
        return service.setReorderLevel(request);
    }
}
