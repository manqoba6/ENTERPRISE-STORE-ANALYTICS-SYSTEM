package com.storeanalytics.imports;

import com.storeanalytics.common.PageResponse;
import com.storeanalytics.imports.ImportDtos.BatchResponse;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/** Permission matrix: importing sales is for Enterprise Administrators and Store Managers (assigned stores). */
@RestController
@RequestMapping("/api/imports")
@PreAuthorize("hasAnyRole('ENTERPRISE_ADMIN','STORE_MANAGER')")
public class ImportController {

    private final SalesImportService service;

    public ImportController(SalesImportService service) {
        this.service = service;
    }

    /**
     * POST /api/imports/sales (multipart/form-data: file=sales.csv, affectStock=false)
     * Required columns: sale_ref, sold_at, store_code, sku, quantity.
     * Optional columns: unit_price, unit_cost, payment_method.
     */
    @PostMapping(value = "/sales", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public BatchResponse importSales(@RequestPart("file") MultipartFile file,
                                     @RequestParam(name = "affectStock", defaultValue = "false") boolean affectStock) {
        return service.importSales(file, affectStock);
    }

    @GetMapping
    public PageResponse<BatchResponse> list(
            @PageableDefault(size = 20, sort = {"createdAt", "id"}, direction = Sort.Direction.DESC) Pageable pageable) {
        return service.list(pageable);
    }

    @GetMapping("/{id}")
    public BatchResponse get(@PathVariable("id") Long id) {
        return service.get(id);
    }
}
