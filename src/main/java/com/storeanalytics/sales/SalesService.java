package com.storeanalytics.sales;

import com.storeanalytics.audit.AuditService;
import com.storeanalytics.catalog.Product;
import com.storeanalytics.catalog.ProductRepository;
import com.storeanalytics.common.BadRequestException;
import com.storeanalytics.common.ConflictException;
import com.storeanalytics.common.PageResponse;
import com.storeanalytics.common.ResourceNotFoundException;
import com.storeanalytics.enterprise.Enterprise;
import com.storeanalytics.enterprise.EnterpriseRepository;
import com.storeanalytics.inventory.InventoryService;
import com.storeanalytics.inventory.InventoryService.MovementCommand;
import com.storeanalytics.inventory.MovementType;
import com.storeanalytics.sales.SaleDtos.CreateRequest;
import com.storeanalytics.sales.SaleDtos.ItemResponse;
import com.storeanalytics.sales.SaleDtos.LineRequest;
import com.storeanalytics.sales.SaleDtos.SaleResponse;
import com.storeanalytics.sales.SaleDtos.SaleSummary;
import com.storeanalytics.sales.SaleDtos.VoidRequest;
import com.storeanalytics.security.AuthenticatedUser;
import com.storeanalytics.security.CurrentUser;
import com.storeanalytics.store.Store;
import com.storeanalytics.store.StoreAccessService;
import com.storeanalytics.store.StoreRepository;
import com.storeanalytics.store.StoreService;
import com.storeanalytics.store.StoreStatus;
import com.storeanalytics.user.Role;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SalesService {

    private static final BigDecimal DEFAULT_TAX_RATE = new BigDecimal("0.15");
    private static final Duration CLOCK_TOLERANCE = Duration.ofMinutes(5);

    private final SaleRepository sales;
    private final SaleItemRepository saleItems;
    private final ProductRepository products;
    private final StoreRepository storeRepository;
    private final StoreService stores;
    private final StoreAccessService access;
    private final EnterpriseRepository enterprises;
    private final InventoryService inventory;
    private final BigDecimal taxRate;

    private final AuditService audit;

    public SalesService(SaleRepository sales, SaleItemRepository saleItems, ProductRepository products,
                        StoreRepository storeRepository, StoreService stores, StoreAccessService access,
                        EnterpriseRepository enterprises, InventoryService inventory, SalesProperties properties, AuditService audit) {
        this.audit = audit;
        this.sales = sales;
        this.saleItems = saleItems;
        this.products = products;
        this.storeRepository = storeRepository;
        this.stores = stores;
        this.access = access;
        this.enterprises = enterprises;
        this.inventory = inventory;
        this.taxRate = properties.taxRate() == null ? DEFAULT_TAX_RATE : properties.taxRate();
    }

    // ------------------------------------------------------------------ create

    /** One line to post. unitPrice and unitCost are null for normal sales (the product's current values are used). */
    public record LineInput(Long productId, int quantity, BigDecimal unitPrice, BigDecimal unitCost) {
    }

    /** Everything needed to post a sale. Used by the sales endpoint and by the CSV importer. */
    public record PostCommand(Long storeId, PaymentMethod paymentMethod, BigDecimal discountAmount, Instant soldAt,
                              String externalRef, Long importBatchId, boolean affectStock, List<LineInput> lines) {
    }

    /** Records a sale from the sales endpoint. */
    @Transactional
    public SaleResponse create(CreateRequest request) {
        AuthenticatedUser user = CurrentUser.get();
        Instant soldAt = resolveSoldAt(request.soldAt(), user);

        // Merge repeated products into one line.
        Map<Long, Integer> quantities = new TreeMap<>();
        for (LineRequest line : request.items()) {
            quantities.merge(line.productId(), line.quantity(), Integer::sum);
        }
        List<LineInput> lines = quantities.entrySet().stream()
                .map(e -> new LineInput(e.getKey(), e.getValue(), null, null)).toList();

        return post(new PostCommand(request.storeId(), request.paymentMethod(), request.discountAmount(), soldAt,
                null, null, true, lines));
    }

    /**
     * Records a sale, its lines and (unless affectStock is false) the stock movements in ONE transaction.
     * If any line lacks stock the whole sale is rolled back: no sale, no movements, no consumed receipt number.
     * Called without an open transaction (the importer), each call is its own transaction.
     */
    @Transactional
    public SaleResponse post(PostCommand command) {
        AuthenticatedUser user = CurrentUser.get();
        Long enterpriseId = user.enterpriseId();

        Store store = stores.find(command.storeId());
        access.requireAccess(store.getId());
        if (store.getStatus() != StoreStatus.ACTIVE) {
            throw new BadRequestException("This store is inactive and cannot record sales.");
        }

        // TreeMap = ascending product-id order, which is also the stock lock order.
        Map<Long, LineInput> inputs = new TreeMap<>();
        for (LineInput line : command.lines()) {
            if (inputs.putIfAbsent(line.productId(), line) != null) {
                throw new BadRequestException("Product " + line.productId() + " appears more than once in the sale.");
            }
        }
        Map<Long, Product> productMap = products.findAllById(inputs.keySet()).stream()
                .filter(p -> p.getEnterpriseId().equals(enterpriseId))
                .collect(Collectors.toMap(Product::getId, Function.identity()));

        List<SaleItem> lines = new ArrayList<>();
        BigDecimal subtotal = BigDecimal.ZERO;
        for (LineInput input : inputs.values()) {
            Product product = productMap.get(input.productId());
            if (product == null) {
                throw new BadRequestException("Product " + input.productId() + " does not exist.");
            }
            if (!product.isActive()) {
                throw new BadRequestException("Product " + product.getSku() + " is inactive and cannot be sold.");
            }
            // Snapshots: the product's price and cost now (or the explicit historical values for imports).
            BigDecimal unitPrice = input.unitPrice() != null ? input.unitPrice().setScale(2, RoundingMode.UNNECESSARY) : product.getSellingPrice();
            BigDecimal unitCost = input.unitCost() != null ? input.unitCost().setScale(2, RoundingMode.UNNECESSARY) : product.getCostPrice();

            SaleItem line = new SaleItem();
            line.setEnterpriseId(enterpriseId);
            line.setProductId(product.getId());
            line.setQuantity(input.quantity());
            line.setUnitPrice(unitPrice);
            line.setUnitCost(unitCost);
            line.setLineTotal(unitPrice.multiply(BigDecimal.valueOf(input.quantity())));
            lines.add(line);
            subtotal = subtotal.add(line.getLineTotal());
        }

        BigDecimal discount = command.discountAmount() == null ? BigDecimal.ZERO.setScale(2) : command.discountAmount().setScale(2);
        if (discount.compareTo(subtotal) > 0) {
            throw new BadRequestException("The discount cannot be larger than the sale subtotal.");
        }
        BigDecimal taxable = subtotal.subtract(discount);
        BigDecimal tax = taxable.multiply(taxRate).setScale(2, RoundingMode.HALF_UP);
        BigDecimal total = taxable.add(tax);

        Enterprise enterprise = enterprises.findById(enterpriseId).orElseThrow();
        storeRepository.incrementSaleSequence(store.getId(), enterpriseId);
        Long sequence = storeRepository.currentSaleSequence(store.getId(), enterpriseId);

        Sale sale = new Sale();
        sale.setEnterpriseId(enterpriseId);
        sale.setStoreId(store.getId());
        sale.setCashierUserId(user.userId());
        sale.setSaleNumber(store.getStoreCode() + "-" + String.format(Locale.ROOT, "%06d", sequence));
        sale.setCurrencyCode(enterprise.getCurrencyCode());
        sale.setPaymentMethod(command.paymentMethod());
        sale.setSubtotal(subtotal);
        sale.setDiscountAmount(discount);
        sale.setTaxAmount(tax);
        sale.setTotalAmount(total);
        sale.setSoldAt(command.soldAt());
        sale.setExternalRef(command.externalRef());
        sale.setImportBatchId(command.importBatchId());
        sale.setStockAffected(command.affectStock());
        sale = sales.save(sale);

        for (SaleItem line : lines) {
            line.setSaleId(sale.getId());
        }
        lines = saleItems.saveAll(lines);

        if (command.affectStock()) {
            for (SaleItem line : lines) {
                Product product = productMap.get(line.getProductId());
                try {
                    inventory.applyMovement(new MovementCommand(enterpriseId, store.getId(), line.getProductId(), user.userId(),
                            MovementType.SALE, -line.getQuantity(), null, sale.getId()));
                } catch (ConflictException e) {
                    // Rolls the whole transaction back; the message says which product ran short.
                    throw new ConflictException("Product " + product.getSku() + ": " + e.getMessage());
                }
            }
        }
        return toResponse(sale, lines, productMap, store);
    }

    // ------------------------------------------------------------------ void

    /** Cancels a sale and returns its stock. A sale can be voided only once. */
    @Transactional
    public SaleResponse voidSale(Long id, VoidRequest request) {
        AuthenticatedUser user = CurrentUser.get();
        Long enterpriseId = user.enterpriseId();

        Sale sale = sales.findForUpdate(id, enterpriseId).orElseThrow(() -> new ResourceNotFoundException("Sale not found."));
        access.requireAccess(sale.getStoreId());
        if (sale.getStatus() == SaleStatus.VOIDED) {
            throw new ConflictException("This sale has already been voided.");
        }

        List<SaleItem> lines = saleItems.findBySaleIdOrderByProductId(sale.getId());   // ascending product id
        for (SaleItem line : lines) {
            if (!sale.isStockAffected()) {
                break;   // historical import that never touched stock: nothing to give back
            }
            inventory.applyMovement(new MovementCommand(enterpriseId, sale.getStoreId(), line.getProductId(), user.userId(),
                    MovementType.RETURN, line.getQuantity(), "Void of sale " + sale.getSaleNumber(), sale.getId()));
        }
        sale.setStatus(SaleStatus.VOIDED);
        sale.setVoidedAt(Instant.now());
        sale.setVoidedByUserId(user.userId());
        sale.setVoidReason(request.reason().trim());
        sale = sales.save(sale);

        audit.log("SALE_VOIDED", "SALE", sale.getId(), "sale=" + sale.getSaleNumber() + ", total=" + sale.getTotalAmount() + ", reason=" + sale.getVoidReason());
        return toResponse(sale, lines, productsFor(lines), stores.find(sale.getStoreId()));
    }

    // ------------------------------------------------------------------ queries

    @Transactional(readOnly = true)
    public SaleResponse get(Long id) {
        Sale sale = find(id);
        access.requireAccess(sale.getStoreId());
        List<SaleItem> lines = saleItems.findBySaleIdOrderByProductId(id);
        return toResponse(sale, lines, productsFor(lines), stores.find(sale.getStoreId()));
    }

    @Transactional(readOnly = true)
    public PageResponse<SaleSummary> list(Long storeId, SaleStatus status, String q, Instant from, Instant to, Pageable pageable) {
        Long enterpriseId = CurrentUser.enterpriseId();
        Specification<Sale> spec = (root, query, cb) -> cb.equal(root.get("enterpriseId"), enterpriseId);

        if (storeId != null) {
            stores.find(storeId);
            access.requireAccess(storeId);
            spec = spec.and((root, query, cb) -> cb.equal(root.get("storeId"), storeId));
        } else if (!access.hasEnterpriseWideAccess()) {
            Set<Long> ids = access.assignedStoreIds();
            if (ids.isEmpty()) {
                return new PageResponse<>(List.of(), pageable.getPageNumber(), pageable.getPageSize(), 0, 0);
            }
            spec = spec.and((root, query, cb) -> root.get("storeId").in(ids));
        }
        if (status != null) {
            spec = spec.and((root, query, cb) -> cb.equal(root.get("status"), status));
        }
        if (q != null && !q.isBlank()) {
            String pattern = "%" + escapeLike(q.trim().toLowerCase(Locale.ROOT)) + "%";
            spec = spec.and((root, query, cb) -> cb.like(cb.lower(root.<String>get("saleNumber")), pattern, '\\'));
        }
        if (from != null) {
            spec = spec.and((root, query, cb) -> cb.greaterThanOrEqualTo(root.<Instant>get("soldAt"), from));
        }
        if (to != null) {
            spec = spec.and((root, query, cb) -> cb.lessThan(root.<Instant>get("soldAt"), to));
        }

        Page<Sale> page = sales.findAll(spec, pageable);
        Map<Long, Store> storeMap = storeRepository
                .findAllById(page.getContent().stream().map(Sale::getStoreId).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(Store::getId, Function.identity()));

        return PageResponse.from(page, s -> new SaleSummary(s.getId(), s.getSaleNumber(), s.getStoreId(),
                storeMap.get(s.getStoreId()).getStoreCode(), s.getCashierUserId(), s.getStatus(), s.getPaymentMethod(),
                s.getTotalAmount(), s.getSoldAt(), s.getCurrencyCode()));
    }

    // ------------------------------------------------------------------ helpers

    private Sale find(Long id) {
        return sales.findByIdAndEnterpriseId(id, CurrentUser.enterpriseId())
                .orElseThrow(() -> new ResourceNotFoundException("Sale not found."));
    }

    private Instant resolveSoldAt(Instant requested, AuthenticatedUser user) {
        if (requested == null) {
            return Instant.now();
        }
        if (user.role() == Role.STAFF) {
            throw new BadRequestException("Only administrators and managers may set the sale time.");
        }
        if (requested.isAfter(Instant.now().plus(CLOCK_TOLERANCE))) {
            throw new BadRequestException("The sale time cannot be in the future.");
        }
        return requested;
    }

    private Map<Long, Product> productsFor(List<SaleItem> lines) {
        return products.findAllById(lines.stream().map(SaleItem::getProductId).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity()));
    }

    private SaleResponse toResponse(Sale sale, List<SaleItem> lines, Map<Long, Product> productMap, Store store) {
        boolean showCost = CurrentUser.get().role() != Role.STAFF;
        List<ItemResponse> items = lines.stream().map(l -> {
            Product p = productMap.get(l.getProductId());
            return new ItemResponse(l.getId(), l.getProductId(), p.getSku(), p.getName(), l.getQuantity(),
                    l.getUnitPrice(), showCost ? l.getUnitCost() : null, l.getLineTotal());
        }).toList();
        return new SaleResponse(sale.getId(), sale.getSaleNumber(), sale.getStoreId(), store.getStoreCode(),
                sale.getCashierUserId(), sale.getCurrencyCode(), sale.getStatus(), sale.getPaymentMethod(),
                sale.getSubtotal(), sale.getDiscountAmount(), sale.getTaxAmount(), sale.getTotalAmount(),
                sale.getSoldAt(), sale.getVoidedAt(), sale.getVoidReason(), items);
    }

    private static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
