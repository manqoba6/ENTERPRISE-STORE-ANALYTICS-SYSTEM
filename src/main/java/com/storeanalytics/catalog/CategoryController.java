package com.storeanalytics.catalog;

import com.storeanalytics.catalog.CatalogDtos.CategoryRequest;
import com.storeanalytics.catalog.CatalogDtos.CategoryResponse;
import com.storeanalytics.common.PageResponse;
import jakarta.validation.Valid;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/categories")
public class CategoryController {

    // Permission matrix: administrators manage the catalogue; every tenant role may read it.
    private static final String ADMIN = "hasRole('ENTERPRISE_ADMIN')";
    private static final String READERS = "hasAnyRole('ENTERPRISE_ADMIN','STORE_MANAGER','BUSINESS_ANALYST','STAFF')";

    private final CategoryService service;

    public CategoryController(CategoryService service) {
        this.service = service;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(ADMIN)
    public CategoryResponse create(@Valid @RequestBody CategoryRequest request) {
        return service.create(request);
    }

    @GetMapping
    @PreAuthorize(READERS)
    public PageResponse<CategoryResponse> list(@PageableDefault(size = 50, sort = "name") Pageable pageable) {
        return service.list(pageable);
    }

    @GetMapping("/{id}")
    @PreAuthorize(READERS)
    public CategoryResponse get(@PathVariable("id") Long id) {
        return service.get(id);
    }

    @PutMapping("/{id}")
    @PreAuthorize(ADMIN)
    public CategoryResponse update(@PathVariable("id") Long id, @Valid @RequestBody CategoryRequest request) {
        return service.update(id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize(ADMIN)
    public void delete(@PathVariable("id") Long id) {
        service.delete(id);
    }
}
