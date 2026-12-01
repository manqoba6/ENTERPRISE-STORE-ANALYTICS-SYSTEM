package com.storeanalytics.sales;

import com.storeanalytics.common.PageResponse;
import com.storeanalytics.sales.SaleDtos.CreateRequest;
import com.storeanalytics.sales.SaleDtos.SaleResponse;
import com.storeanalytics.sales.SaleDtos.SaleSummary;
import com.storeanalytics.sales.SaleDtos.VoidRequest;
import jakarta.validation.Valid;
import java.time.Instant;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/sales")
public class SaleController {

    // Permission matrix: record sales = EA, SM, SU. View sales = EA, SM, BA, SU (store-scoped). Void = EA, SM.
    private static final String RECORD = "hasAnyRole('ENTERPRISE_ADMIN','STORE_MANAGER','STAFF')";
    private static final String VIEW = "hasAnyRole('ENTERPRISE_ADMIN','STORE_MANAGER','BUSINESS_ANALYST','STAFF')";
    private static final String VOID = "hasAnyRole('ENTERPRISE_ADMIN','STORE_MANAGER')";

    private final SalesService service;

    public SaleController(SalesService service) {
        this.service = service;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(RECORD)
    public SaleResponse create(@Valid @RequestBody CreateRequest request) {
        return service.create(request);
    }

    /** GET /api/sales?storeId=1&status=COMPLETED&q=MAIN-&from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z */
    @GetMapping
    @PreAuthorize(VIEW)
    public PageResponse<SaleSummary> list(
            @RequestParam(name = "storeId", required = false) Long storeId,
            @RequestParam(name = "status", required = false) SaleStatus status,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @PageableDefault(size = 20, sort = {"soldAt", "id"}, direction = Sort.Direction.DESC) Pageable pageable) {
        return service.list(storeId, status, q, from, to, pageable);
    }

    @GetMapping("/{id}")
    @PreAuthorize(VIEW)
    public SaleResponse get(@PathVariable("id") Long id) {
        return service.get(id);
    }

    @PostMapping("/{id}/void")
    @PreAuthorize(VOID)
    public SaleResponse voidSale(@PathVariable("id") Long id, @Valid @RequestBody VoidRequest request) {
        return service.voidSale(id, request);
    }
}
