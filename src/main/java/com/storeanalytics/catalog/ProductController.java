package com.storeanalytics.catalog;

import com.storeanalytics.catalog.CatalogDtos.CreateProductRequest;
import com.storeanalytics.catalog.CatalogDtos.ProductResponse;
import com.storeanalytics.catalog.CatalogDtos.UpdateProductRequest;
import com.storeanalytics.common.PageResponse;
import jakarta.validation.Valid;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/products")
public class ProductController {

    private static final String ADMIN = "hasRole('ENTERPRISE_ADMIN')";
    private static final String READERS = "hasAnyRole('ENTERPRISE_ADMIN','STORE_MANAGER','BUSINESS_ANALYST','STAFF')";

    private final ProductService service;

    public ProductController(ProductService service) {
        this.service = service;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(ADMIN)
    public ProductResponse create(@Valid @RequestBody CreateProductRequest request) {
        return service.create(request);
    }

    /** GET /api/products?q=cola&categoryId=3&active=true&page=0&size=20&sort=name,asc */
    @GetMapping
    @PreAuthorize(READERS)
    public PageResponse<ProductResponse> search(
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "categoryId", required = false) Long categoryId,
            @RequestParam(name = "active", required = false) Boolean active,
            @PageableDefault(size = 20, sort = "name") Pageable pageable) {
        return service.search(q, categoryId, active, pageable);
    }

    @GetMapping("/{id}")
    @PreAuthorize(READERS)
    public ProductResponse get(@PathVariable("id") Long id) {
        return service.get(id);
    }

    @PutMapping("/{id}")
    @PreAuthorize(ADMIN)
    public ProductResponse update(@PathVariable("id") Long id, @Valid @RequestBody UpdateProductRequest request) {
        return service.update(id, request);
    }
}
