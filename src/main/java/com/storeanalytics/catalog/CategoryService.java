package com.storeanalytics.catalog;

import com.storeanalytics.audit.AuditService;
import com.storeanalytics.catalog.CatalogDtos.CategoryRequest;
import com.storeanalytics.catalog.CatalogDtos.CategoryResponse;
import com.storeanalytics.common.ConflictException;
import com.storeanalytics.common.PageResponse;
import com.storeanalytics.common.ResourceNotFoundException;
import com.storeanalytics.security.CurrentUser;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CategoryService {

    private final CategoryRepository categories;
    private final ProductRepository products;

    private final AuditService audit;

    public CategoryService(CategoryRepository categories, ProductRepository products, AuditService audit) {
        this.audit = audit;
        this.categories = categories;
        this.products = products;
    }

    @Transactional
    public CategoryResponse create(CategoryRequest request) {
        Long enterpriseId = CurrentUser.enterpriseId();
        String name = request.name().trim();
        if (categories.existsByEnterpriseIdAndNameIgnoreCase(enterpriseId, name)) {
            throw new ConflictException("A category with this name already exists.");
        }
        Category category = new Category();
        category.setEnterpriseId(enterpriseId);
        category.setName(name);
        category.setDescription(blankToNull(request.description()));
        Category saved = categories.save(category);
        audit.log("CATEGORY_CREATED", "CATEGORY", saved.getId(), "name=" + saved.getName());
        return CategoryResponse.from(saved);
    }

    @Transactional(readOnly = true)
    public PageResponse<CategoryResponse> list(Pageable pageable) {
        return PageResponse.from(categories.findByEnterpriseId(CurrentUser.enterpriseId(), pageable), CategoryResponse::from);
    }

    @Transactional(readOnly = true)
    public CategoryResponse get(Long id) {
        return CategoryResponse.from(find(id));
    }

    @Transactional
    public CategoryResponse update(Long id, CategoryRequest request) {
        Category category = find(id);
        String name = request.name().trim();
        if (categories.existsByEnterpriseIdAndNameIgnoreCaseAndIdNot(category.getEnterpriseId(), name, id)) {
            throw new ConflictException("A category with this name already exists.");
        }
        category.setName(name);
        category.setDescription(blankToNull(request.description()));
        Category saved = categories.save(category);
        audit.log("CATEGORY_UPDATED", "CATEGORY", saved.getId(), "name=" + saved.getName());
        return CategoryResponse.from(saved);
    }

    @Transactional
    public void delete(Long id) {
        Category category = find(id);
        if (products.existsByEnterpriseIdAndCategoryId(category.getEnterpriseId(), id)) {
            throw new ConflictException("This category still has products. Move or deactivate them first.");
        }
        categories.delete(category);
        audit.log("CATEGORY_DELETED", "CATEGORY", id, "name=" + category.getName());
    }

    private Category find(Long id) {
        return categories.findByIdAndEnterpriseId(id, CurrentUser.enterpriseId())
                .orElseThrow(() -> new ResourceNotFoundException("Category not found."));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
