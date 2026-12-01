package com.storeanalytics.inventory;

import com.storeanalytics.audit.AuditService;
import com.storeanalytics.catalog.Product;
import com.storeanalytics.catalog.ProductRepository;
import com.storeanalytics.common.BadRequestException;
import com.storeanalytics.common.ConflictException;
import com.storeanalytics.common.PageResponse;
import com.storeanalytics.common.ResourceNotFoundException;
import com.storeanalytics.inventory.InventoryDtos.AdjustRequest;
import com.storeanalytics.inventory.InventoryDtos.InventoryResponse;
import com.storeanalytics.inventory.InventoryDtos.MovementResponse;
import com.storeanalytics.inventory.InventoryDtos.ReorderLevelRequest;
import com.storeanalytics.security.CurrentUser;
import com.storeanalytics.store.Store;
import com.storeanalytics.store.StoreAccessService;
import com.storeanalytics.store.StoreRepository;
import com.storeanalytics.store.StoreService;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class InventoryService {

    /** One stock change. Used by the adjustment endpoint now and by the sales module in Phase 6. */
    public record MovementCommand(Long enterpriseId, Long storeId, Long productId, Long userId,
                                  MovementType type, int quantityDelta, String note, Long relatedSaleId) {
    }

    private final InventoryRepository inventory;
    private final StockMovementRepository movements;
    private final ProductRepository products;
    private final StoreRepository storeRepository;
    private final StoreService stores;
    private final StoreAccessService access;

    private final AuditService audit;

    public InventoryService(InventoryRepository inventory, StockMovementRepository movements, ProductRepository products,
                            StoreRepository storeRepository, StoreService stores, StoreAccessService access, AuditService audit) {
        this.audit = audit;
        this.inventory = inventory;
        this.movements = movements;
        this.products = products;
        this.storeRepository = storeRepository;
        this.stores = stores;
        this.access = access;
    }

    // ------------------------------------------------------------------ core operation

    /**
     * Changes a balance and records the movement in the same transaction. Joins the caller's transaction,
     * so a sale can post all its lines atomically. The balance row is locked while it changes, so two
     * simultaneous requests can never both spend the same stock. Callers touching several products in one
     * transaction should apply them in ascending product-id order to avoid deadlocks.
     */
    @Transactional
    public StockMovement applyMovement(MovementCommand c) {
        inventory.insertIfAbsent(c.enterpriseId(), c.storeId(), c.productId());
        Inventory row = inventory.findForUpdate(c.enterpriseId(), c.storeId(), c.productId())
                .orElseThrow(() -> new IllegalStateException("Inventory row missing after insert"));

        long newQuantity = (long) row.getQuantityOnHand() + c.quantityDelta();
        if (newQuantity < 0) {
            throw new ConflictException("Insufficient stock: " + row.getQuantityOnHand() + " on hand, change of "
                    + c.quantityDelta() + " requested.");
        }
        if (newQuantity > Integer.MAX_VALUE) {
            throw new BadRequestException("Quantity is too large.");
        }
        row.setQuantityOnHand((int) newQuantity);
        inventory.save(row);

        StockMovement movement = new StockMovement();
        movement.setEnterpriseId(c.enterpriseId());
        movement.setStoreId(c.storeId());
        movement.setProductId(c.productId());
        movement.setCreatedByUserId(c.userId());
        movement.setRelatedSaleId(c.relatedSaleId());
        movement.setMovementType(c.type());
        movement.setQuantityDelta(c.quantityDelta());
        movement.setQuantityAfter((int) newQuantity);
        movement.setNote(c.note());
        return movements.save(movement);
    }

    // ------------------------------------------------------------------ commands

    @Transactional
    public MovementResponse adjust(AdjustRequest request) {
        MovementType type = request.movementType();
        int delta = request.quantityDelta();
        String note = request.note() == null || request.note().isBlank() ? null : request.note().trim();

        if (type == MovementType.SALE) {
            throw new BadRequestException("Sale movements are created by recording a sale, not manually.");
        }
        if (delta == 0) {
            throw new BadRequestException("quantityDelta must not be zero.");
        }
        if ((type == MovementType.RESTOCK || type == MovementType.RETURN) && delta < 0) {
            throw new BadRequestException(type + " quantities must be positive. Use ADJUSTMENT to remove stock.");
        }
        if (type == MovementType.ADJUSTMENT && note == null) {
            throw new BadRequestException("A note is required for stock adjustments.");
        }

        Long enterpriseId = CurrentUser.enterpriseId();
        requireStoreAccess(request.storeId());
        Product product = findProduct(request.productId(), enterpriseId);

        StockMovement movement = applyMovement(new MovementCommand(enterpriseId, request.storeId(), product.getId(),
                CurrentUser.get().userId(), type, delta, note, null));
        audit.log("STOCK_ADJUSTED", "STORE", movement.getStoreId(), "sku=" + product.getSku() + ", type=" + type + ", change=" + delta
                + ", balance=" + movement.getQuantityAfter() + (note == null ? "" : ", note=" + note));
        return new MovementResponse(movement.getId(), movement.getStoreId(), product.getId(), product.getSku(), product.getName(),
                movement.getMovementType(), movement.getQuantityDelta(), movement.getQuantityAfter(),
                movement.getCreatedByUserId(), movement.getRelatedSaleId(), movement.getNote(), movement.getCreatedAt());
    }

    @Transactional
    public InventoryResponse setReorderLevel(ReorderLevelRequest request) {
        Long enterpriseId = CurrentUser.enterpriseId();
        Store store = requireStoreAccess(request.storeId());
        Product product = findProduct(request.productId(), enterpriseId);

        inventory.insertIfAbsent(enterpriseId, store.getId(), product.getId());
        Inventory row = inventory.findForUpdate(enterpriseId, store.getId(), product.getId()).orElseThrow();
        row.setReorderLevel(request.reorderLevel());
        row = inventory.save(row);
        audit.log("REORDER_LEVEL_CHANGED", "STORE", store.getId(), "sku=" + product.getSku() + ", reorderLevel=" + row.getReorderLevel());
        return new InventoryResponse(row.getId(), store.getId(), store.getStoreCode(), product.getId(), product.getSku(),
                product.getName(), row.getQuantityOnHand(), row.getReorderLevel(), row.isLowStock(), row.getUpdatedAt());
    }

    // ------------------------------------------------------------------ queries

    @Transactional(readOnly = true)
    public PageResponse<InventoryResponse> list(Long storeId, Long productId, String q, Boolean lowStock, Pageable pageable) {
        Long enterpriseId = CurrentUser.enterpriseId();
        Specification<Inventory> spec = (root, query, cb) -> cb.equal(root.get("enterpriseId"), enterpriseId);

        if (storeId != null) {
            requireStoreAccess(storeId);
            spec = spec.and((root, query, cb) -> cb.equal(root.get("storeId"), storeId));
        } else if (!access.hasEnterpriseWideAccess()) {
            Set<Long> ids = access.assignedStoreIds();
            if (ids.isEmpty()) {
                return new PageResponse<>(List.of(), pageable.getPageNumber(), pageable.getPageSize(), 0, 0);
            }
            spec = spec.and((root, query, cb) -> root.get("storeId").in(ids));
        }
        if (productId != null) {
            spec = spec.and((root, query, cb) -> cb.equal(root.get("productId"), productId));
        }
        if (q != null && !q.isBlank()) {
            String pattern = "%" + escapeLike(q.trim().toLowerCase(Locale.ROOT)) + "%";
            spec = spec.and((root, query, cb) -> {
                Subquery<Long> sub = query.subquery(Long.class);
                Root<Product> p = sub.from(Product.class);
                sub.select(p.<Long>get("id")).where(
                        cb.equal(p.get("enterpriseId"), enterpriseId),
                        cb.or(cb.like(cb.lower(p.<String>get("name")), pattern, '\\'),
                              cb.like(cb.lower(p.<String>get("sku")), pattern, '\\')));
                return root.get("productId").in(sub);
            });
        }
        if (lowStock != null) {
            boolean wantLow = lowStock;
            spec = spec.and((root, query, cb) -> wantLow
                    ? cb.lessThanOrEqualTo(root.<Integer>get("quantityOnHand"), root.<Integer>get("reorderLevel"))
                    : cb.greaterThan(root.<Integer>get("quantityOnHand"), root.<Integer>get("reorderLevel")));
        }

        Page<Inventory> page = inventory.findAll(spec, pageable);
        Map<Long, Product> productMap = byId(products.findAllById(ids(page.getContent(), Inventory::getProductId)), Product::getId);
        Map<Long, Store> storeMap = byId(storeRepository.findAllById(ids(page.getContent(), Inventory::getStoreId)), Store::getId);

        return PageResponse.from(page, i -> {
            Product p = productMap.get(i.getProductId());
            Store s = storeMap.get(i.getStoreId());
            return new InventoryResponse(i.getId(), i.getStoreId(), s.getStoreCode(), i.getProductId(), p.getSku(),
                    p.getName(), i.getQuantityOnHand(), i.getReorderLevel(), i.isLowStock(), i.getUpdatedAt());
        });
    }

    @Transactional(readOnly = true)
    public PageResponse<MovementResponse> listMovements(Long storeId, Long productId, MovementType type,
                                                        java.time.Instant from, java.time.Instant to, Pageable pageable) {
        Long enterpriseId = CurrentUser.enterpriseId();
        Specification<StockMovement> spec = (root, query, cb) -> cb.equal(root.get("enterpriseId"), enterpriseId);

        if (storeId != null) {
            requireStoreAccess(storeId);
            spec = spec.and((root, query, cb) -> cb.equal(root.get("storeId"), storeId));
        } else if (!access.hasEnterpriseWideAccess()) {
            Set<Long> ids = access.assignedStoreIds();
            if (ids.isEmpty()) {
                return new PageResponse<>(List.of(), pageable.getPageNumber(), pageable.getPageSize(), 0, 0);
            }
            spec = spec.and((root, query, cb) -> root.get("storeId").in(ids));
        }
        if (productId != null) {
            spec = spec.and((root, query, cb) -> cb.equal(root.get("productId"), productId));
        }
        if (type != null) {
            spec = spec.and((root, query, cb) -> cb.equal(root.get("movementType"), type));
        }
        if (from != null) {
            spec = spec.and((root, query, cb) -> cb.greaterThanOrEqualTo(root.<java.time.Instant>get("createdAt"), from));
        }
        if (to != null) {
            spec = spec.and((root, query, cb) -> cb.lessThan(root.<java.time.Instant>get("createdAt"), to));
        }

        Page<StockMovement> page = movements.findAll(spec, pageable);
        Map<Long, Product> productMap = byId(products.findAllById(ids(page.getContent(), StockMovement::getProductId)), Product::getId);

        return PageResponse.from(page, m -> {
            Product p = productMap.get(m.getProductId());
            return new MovementResponse(m.getId(), m.getStoreId(), m.getProductId(), p.getSku(), p.getName(),
                    m.getMovementType(), m.getQuantityDelta(), m.getQuantityAfter(), m.getCreatedByUserId(),
                    m.getRelatedSaleId(), m.getNote(), m.getCreatedAt());
        });
    }

    // ------------------------------------------------------------------ helpers

    /** The store must exist in the caller's enterprise and be one the caller may use. Otherwise 404. */
    private Store requireStoreAccess(Long storeId) {
        Store store = stores.find(storeId);
        access.requireAccess(storeId);
        return store;
    }

    private Product findProduct(Long productId, Long enterpriseId) {
        return products.findByIdAndEnterpriseId(productId, enterpriseId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found."));
    }

    private static <T> Collection<Long> ids(List<T> items, Function<T, Long> idOf) {
        return items.stream().map(idOf).collect(Collectors.toSet());
    }

    private static <T> Map<Long, T> byId(List<T> items, Function<T, Long> idOf) {
        return items.stream().collect(Collectors.toMap(idOf, Function.identity()));
    }

    private static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
