package com.storeanalytics.catalog;

import com.storeanalytics.audit.AuditService;
import com.storeanalytics.catalog.CatalogDtos.CreateProductRequest;
import com.storeanalytics.catalog.CatalogDtos.ProductResponse;
import com.storeanalytics.catalog.CatalogDtos.UpdateProductRequest;
import com.storeanalytics.common.BadRequestException;
import com.storeanalytics.common.ConflictException;
import com.storeanalytics.common.PageResponse;
import com.storeanalytics.common.ResourceNotFoundException;
import com.storeanalytics.security.CurrentUser;
import com.storeanalytics.user.Role;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProductService {

    private final ProductRepository products;
    private final CategoryRepository categories;

    private final AuditService audit;

    public ProductService(ProductRepository products, CategoryRepository categories, AuditService audit) {
        this.audit = audit;
        this.products = products;
        this.categories = categories;
    }

    @Transactional
    public ProductResponse create(CreateProductRequest request) {
        Long enterpriseId = CurrentUser.enterpriseId();
        String sku = request.sku().trim().toUpperCase(Locale.ROOT);
        if (products.existsByEnterpriseIdAndSku(enterpriseId, sku)) {
            throw new ConflictException("A product with this SKU already exists.");
        }
        requireCategory(request.categoryId(), enterpriseId);

        Product product = new Product();
        product.setEnterpriseId(enterpriseId);
        product.setSku(sku);
        product.setName(request.name().trim());
        product.setDescription(blankToNull(request.description()));
        product.setCategoryId(request.categoryId());
        product.setSellingPrice(request.sellingPrice());
        product.setCostPrice(request.costPrice());
        Product saved = products.save(product);
        audit.log("PRODUCT_CREATED", "PRODUCT", saved.getId(), "sku=" + saved.getSku() + ", price=" + saved.getSellingPrice() + ", cost=" + saved.getCostPrice());
        return toResponses(List.of(saved)).get(0);
    }

    /** Searches name and SKU (contains, case-insensitive) and optionally filters by category and active flag. */
    @Transactional(readOnly = true)
    public PageResponse<ProductResponse> search(String q, Long categoryId, Boolean active, Pageable pageable) {
        Long enterpriseId = CurrentUser.enterpriseId();
        Specification<Product> spec = (root, query, cb) -> cb.equal(root.get("enterpriseId"), enterpriseId);

        if (q != null && !q.isBlank()) {
            String pattern = "%" + escapeLike(q.trim().toLowerCase(Locale.ROOT)) + "%";
            spec = spec.and((root, query, cb) -> cb.or(
                    cb.like(cb.lower(root.get("name")), pattern, '\\'),
                    cb.like(cb.lower(root.get("sku")), pattern, '\\')));
        }
        if (categoryId != null) {
            spec = spec.and((root, query, cb) -> cb.equal(root.get("categoryId"), categoryId));
        }
        if (active != null) {
            spec = spec.and((root, query, cb) -> cb.equal(root.get("active"), active));
        }

        Page<Product> page = products.findAll(spec, pageable);
        List<ProductResponse> content = toResponses(page.getContent());
        return new PageResponse<>(content, page.getNumber(), page.getSize(), page.getTotalElements(), page.getTotalPages());
    }

    @Transactional(readOnly = true)
    public ProductResponse get(Long id) {
        return toResponses(List.of(find(id))).get(0);
    }

    @Transactional
    public ProductResponse update(Long id, UpdateProductRequest request) {
        Product product = find(id);
        requireCategory(request.categoryId(), product.getEnterpriseId());
        String before = "price=" + product.getSellingPrice() + ", cost=" + product.getCostPrice() + ", active=" + product.isActive();
        product.setName(request.name().trim());
        product.setDescription(blankToNull(request.description()));
        product.setCategoryId(request.categoryId());
        product.setSellingPrice(request.sellingPrice());
        product.setCostPrice(request.costPrice());
        product.setActive(request.active());
        Product saved = products.save(product);
        audit.log("PRODUCT_UPDATED", "PRODUCT", saved.getId(), "sku=" + saved.getSku() + ", before: " + before
                + ", after: price=" + saved.getSellingPrice() + ", cost=" + saved.getCostPrice() + ", active=" + saved.isActive());
        return toResponses(List.of(saved)).get(0);
    }

    private Product find(Long id) {
        return products.findByIdAndEnterpriseId(id, CurrentUser.enterpriseId())
                .orElseThrow(() -> new ResourceNotFoundException("Product not found."));
    }

    private void requireCategory(Long categoryId, Long enterpriseId) {
        // Same message whether the category is missing or belongs to another enterprise.
        categories.findByIdAndEnterpriseId(categoryId, enterpriseId)
                .orElseThrow(() -> new BadRequestException("Category does not exist."));
    }

    /** Adds category names with one query for the whole page, and hides cost prices from Staff Users. */
    private List<ProductResponse> toResponses(List<Product> items) {
        Collection<Long> categoryIds = items.stream().map(Product::getCategoryId).collect(Collectors.toSet());
        Map<Long, String> names = categoryIds.isEmpty() ? Map.of()
                : categories.findByEnterpriseIdAndIdIn(CurrentUser.enterpriseId(), categoryIds).stream()
                        .collect(Collectors.toMap(Category::getId, Category::getName));
        boolean showCost = CurrentUser.get().role() != Role.STAFF;

        return items.stream().map(p -> new ProductResponse(
                p.getId(), p.getSku(), p.getName(), p.getDescription(), p.getCategoryId(),
                names.get(p.getCategoryId()), p.getSellingPrice(), showCost ? p.getCostPrice() : null,
                p.isActive(), p.getCreatedAt(), p.getUpdatedAt())).toList();
    }

    private static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
