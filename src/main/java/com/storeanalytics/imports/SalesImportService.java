package com.storeanalytics.imports;

import com.storeanalytics.audit.AuditService;
import com.storeanalytics.catalog.Product;
import com.storeanalytics.catalog.ProductRepository;
import com.storeanalytics.common.BadRequestException;
import com.storeanalytics.common.ConflictException;
import com.storeanalytics.common.PageResponse;
import com.storeanalytics.common.ResourceNotFoundException;
import com.storeanalytics.imports.ImportDtos.BatchResponse;
import com.storeanalytics.imports.ImportDtos.RowErrorResponse;
import com.storeanalytics.sales.PaymentMethod;
import com.storeanalytics.sales.SaleRepository;
import com.storeanalytics.sales.SalesService;
import com.storeanalytics.sales.SalesService.LineInput;
import com.storeanalytics.sales.SalesService.PostCommand;
import com.storeanalytics.security.AuthenticatedUser;
import com.storeanalytics.security.CurrentUser;
import com.storeanalytics.store.Store;
import com.storeanalytics.store.StoreAccessService;
import com.storeanalytics.store.StoreRepository;
import com.storeanalytics.store.StoreStatus;
import com.storeanalytics.user.Role;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * Imports sales from CSV, one row per sale line. Rows sharing a sale_ref form one sale. Every sale is posted in
 * its own transaction, so valid sales are saved and invalid ones are reported row by row (partial import).
 * This class is deliberately not @Transactional: a failing sale must not roll back the ones before it.
 */
@Service
public class SalesImportService {

    private static final Logger log = LoggerFactory.getLogger(SalesImportService.class);
    private static final List<String> REQUIRED_COLUMNS = List.of("sale_ref", "sold_at", "store_code", "sku", "quantity");
    private static final int MAX_STORED_ERRORS = 1000;
    private static final Duration CLOCK_TOLERANCE = Duration.ofMinutes(5);

    private final ImportBatchRepository batches;
    private final ImportRowErrorRepository errorRepository;
    private final StoreRepository storeRepository;
    private final StoreAccessService access;
    private final ProductRepository products;
    private final SaleRepository sales;
    private final SalesService salesService;
    private final ZoneId zone;
    private final int maxRows;

    private final AuditService audit;

    public SalesImportService(ImportBatchRepository batches, ImportRowErrorRepository errorRepository,
                              StoreRepository storeRepository, StoreAccessService access, ProductRepository products,
                              SaleRepository sales, SalesService salesService, ImportsProperties properties, AuditService audit) {
        this.audit = audit;
        this.batches = batches;
        this.errorRepository = errorRepository;
        this.storeRepository = storeRepository;
        this.access = access;
        this.products = products;
        this.sales = sales;
        this.salesService = salesService;
        this.zone = ZoneId.of(properties.defaultZone() == null ? "Africa/Johannesburg" : properties.defaultZone());
        this.maxRows = properties.maxRows() == null ? 5000 : properties.maxRows();
    }

    /** One valid, parsed CSV row. */
    private record Row(int number, String saleRef, Instant soldAt, String storeCode, String sku, int quantity,
                       BigDecimal unitPrice, BigDecimal unitCost, PaymentMethod paymentMethod) {
    }

    /** Collected problems, kept in memory then stored with the batch. */
    private static final class Errors {
        final List<ImportRowError> stored = new ArrayList<>();
        int total;
        private final Long enterpriseId;
        private final Long batchId;

        Errors(Long enterpriseId, Long batchId) {
            this.enterpriseId = enterpriseId;
            this.batchId = batchId;
        }

        void add(int rowNumber, String saleRef, String message) {
            total++;
            if (stored.size() < MAX_STORED_ERRORS) {
                stored.add(new ImportRowError(enterpriseId, batchId, rowNumber, saleRef, message));
            }
        }
    }

    // ------------------------------------------------------------------ import

    public BatchResponse importSales(MultipartFile file, boolean affectStock) {
        AuthenticatedUser user = CurrentUser.get();
        Long enterpriseId = user.enterpriseId();

        // ---- whole-file validation: problems here reject the upload before anything is created
        if (file == null || file.isEmpty()) {
            throw new BadRequestException("The file is empty.");
        }
        List<List<String>> table;
        try {
            table = CsvParser.parse(new String(file.getBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new BadRequestException("The file could not be read.");
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(e.getMessage());
        }
        if (table.isEmpty()) {
            throw new BadRequestException("The file is empty.");
        }
        Map<String, Integer> columns = new HashMap<>();
        List<String> header = table.get(0);
        for (int i = 0; i < header.size(); i++) {
            columns.putIfAbsent(header.get(i).trim().toLowerCase(Locale.ROOT).replace(' ', '_'), i);
        }
        List<String> missing = REQUIRED_COLUMNS.stream().filter(c -> !columns.containsKey(c)).toList();
        if (!missing.isEmpty()) {
            throw new BadRequestException("Missing required column(s): " + String.join(", ", missing)
                    + ". Required: " + String.join(", ", REQUIRED_COLUMNS) + ".");
        }
        if (table.size() - 1 > maxRows) {
            throw new BadRequestException("The file has more than " + maxRows + " rows. Split it into smaller files.");
        }

        ImportBatch batch = new ImportBatch();
        batch.setEnterpriseId(enterpriseId);
        batch.setUploadedByUserId(user.userId());
        batch.setFileName(sanitiseFileName(file.getOriginalFilename()));
        batch.setAffectStock(affectStock);
        batch = batches.save(batch);

        Errors errors = new Errors(enterpriseId, batch.getId());
        int totalRows = 0;
        int successfulRows = 0;
        int salesCreated = 0;

        // ---- pass 1: parse and validate every row on its own, group the valid ones by sale_ref
        Map<String, List<Row>> groups = new LinkedHashMap<>();
        Set<String> invalidRefs = new HashSet<>();

        for (int i = 1; i < table.size(); i++) {
            List<String> cells = table.get(i);
            if (cells.stream().allMatch(c -> c.isBlank())) {
                continue;   // blank line
            }
            totalRows++;
            int rowNumber = i + 1;   // the header is row 1
            String saleRef = cell(cells, columns, "sale_ref");

            List<String> problems = new ArrayList<>();
            Row row = parseRow(rowNumber, cells, columns, problems);
            if (!problems.isEmpty()) {
                problems.forEach(p -> errors.add(rowNumber, saleRef.isEmpty() ? null : saleRef, p));
                if (!saleRef.isEmpty()) {
                    invalidRefs.add(saleRef);   // one bad line rejects the whole sale
                }
            } else {
                groups.computeIfAbsent(saleRef, k -> new ArrayList<>()).add(row);
            }
        }

        // ---- pass 2: check each sale as a whole and post it in its own transaction
        Map<String, Optional<Store>> storeCache = new HashMap<>();
        Map<String, Optional<Product>> productCache = new HashMap<>();

        for (Map.Entry<String, List<Row>> group : groups.entrySet()) {
            String ref = group.getKey();
            List<Row> rows = group.getValue();
            if (invalidRefs.contains(ref)) {
                continue;   // one bad line rejects the whole sale; its errors are already recorded
            }
            Row first = rows.get(0);
            int before = errors.total;

            checkSale(ref, rows, first, enterpriseId, user, storeCache, productCache, errors);

            if (errors.total == before) {
                try {
                    Store store = storeCache.get(first.storeCode().toUpperCase(Locale.ROOT)).orElseThrow();
                    List<LineInput> lines = rows.stream()
                            .map(r -> new LineInput(productCache.get(r.sku().toUpperCase(Locale.ROOT)).orElseThrow().getId(),
                                    r.quantity(), r.unitPrice(), r.unitCost()))
                            .toList();
                    salesService.post(new PostCommand(store.getId(), first.paymentMethod(), null, first.soldAt(), ref,
                            batch.getId(), affectStock, lines));
                    salesCreated++;
                    successfulRows += rows.size();
                } catch (BadRequestException | ConflictException | ResourceNotFoundException e) {
                    errors.add(first.number(), ref, e.getMessage());
                } catch (DataIntegrityViolationException e) {
                    errors.add(first.number(), ref, "Sale reference '" + ref + "' was already imported or conflicts with existing data.");
                } catch (RuntimeException e) {
                    log.error("Unexpected error importing sale {}", ref, e);
                    errors.add(first.number(), ref, "Unexpected error while importing this sale.");
                }
            }
        }

        // ---- finish the batch
        batch.setTotalRows(totalRows);
        batch.setSuccessfulRows(successfulRows);
        batch.setFailedRows(totalRows - successfulRows);   // every row not imported, whatever the reason
        batch.setSalesCreated(salesCreated);
        batch.setStatus(salesCreated == 0 ? ImportStatus.FAILED
                : (totalRows - successfulRows == 0 ? ImportStatus.COMPLETED : ImportStatus.PARTIAL));
        batch.setErrorSummary(errors.total == 0 ? null : errors.total + " problem(s) found; see the error list.");
        batch = batches.save(batch);
        errorRepository.saveAll(errors.stored);

        audit.logIndependent("SALES_IMPORTED", "IMPORT", batch.getId(), "file=" + batch.getFileName() + ", status=" + batch.getStatus()
                + ", salesCreated=" + batch.getSalesCreated() + ", rejectedRows=" + batch.getFailedRows() + ", affectStock=" + affectStock);
        return toResponse(batch, errors.stored, errors.total > errors.stored.size());
    }

    // ------------------------------------------------------------------ reading batches

    @Transactional(readOnly = true)
    public BatchResponse get(Long id) {
        ImportBatch batch = find(id);
        List<ImportRowError> errors = errorRepository.findByBatchIdAndEnterpriseIdOrderByRowNumAscIdAsc(id, batch.getEnterpriseId());
        return toResponse(batch, errors, false);
    }

    @Transactional(readOnly = true)
    public PageResponse<BatchResponse> list(Pageable pageable) {
        AuthenticatedUser user = CurrentUser.get();
        var page = user.role() == Role.ENTERPRISE_ADMIN
                ? batches.findByEnterpriseId(user.enterpriseId(), pageable)
                : batches.findByEnterpriseIdAndUploadedByUserId(user.enterpriseId(), user.userId(), pageable);
        return PageResponse.from(page, b -> toResponse(b, null, false));
    }

    private ImportBatch find(Long id) {
        AuthenticatedUser user = CurrentUser.get();
        ImportBatch batch = batches.findByIdAndEnterpriseId(id, user.enterpriseId())
                .orElseThrow(() -> new ResourceNotFoundException("Import not found."));
        // Managers see only their own uploads.
        if (user.role() != Role.ENTERPRISE_ADMIN && !batch.getUploadedByUserId().equals(user.userId())) {
            throw new ResourceNotFoundException("Import not found.");
        }
        return batch;
    }

    // ------------------------------------------------------------------ row and sale checks

    private Row parseRow(int rowNumber, List<String> cells, Map<String, Integer> columns, List<String> problems) {
        String saleRef = cell(cells, columns, "sale_ref");
        if (saleRef.isEmpty()) {
            problems.add("sale_ref is required.");
        } else if (saleRef.length() > 100) {
            problems.add("sale_ref is longer than 100 characters.");
        }

        Instant soldAt = null;
        String soldAtRaw = cell(cells, columns, "sold_at");
        if (soldAtRaw.isEmpty()) {
            problems.add("sold_at is required.");
        } else {
            soldAt = parseInstant(soldAtRaw);
            if (soldAt == null) {
                problems.add("sold_at '" + soldAtRaw + "' is not a valid date (use 2026-11-01 or 2026-11-01T10:30:00Z).");
            } else if (soldAt.isAfter(Instant.now().plus(CLOCK_TOLERANCE))) {
                problems.add("sold_at cannot be in the future.");
            }
        }

        String storeCode = cell(cells, columns, "store_code");
        if (storeCode.isEmpty()) {
            problems.add("store_code is required.");
        }
        String sku = cell(cells, columns, "sku");
        if (sku.isEmpty()) {
            problems.add("sku is required.");
        }

        int quantity = 0;
        String quantityRaw = cell(cells, columns, "quantity");
        try {
            quantity = Integer.parseInt(quantityRaw);
            if (quantity < 1 || quantity > 100000) {
                problems.add("quantity must be between 1 and 100000.");
            }
        } catch (NumberFormatException e) {
            problems.add("quantity '" + quantityRaw + "' is not a whole number.");
        }

        BigDecimal unitPrice = parseMoney(cell(cells, columns, "unit_price"), "unit_price", problems);
        BigDecimal unitCost = parseMoney(cell(cells, columns, "unit_cost"), "unit_cost", problems);

        PaymentMethod paymentMethod = PaymentMethod.OTHER;
        String paymentRaw = cell(cells, columns, "payment_method");
        if (!paymentRaw.isEmpty()) {
            try {
                paymentMethod = PaymentMethod.valueOf(paymentRaw.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                problems.add("payment_method must be CASH, CARD, EFT or OTHER.");
            }
        }
        return problems.isEmpty()
                ? new Row(rowNumber, saleRef, soldAt, storeCode, sku, quantity, unitPrice, unitCost, paymentMethod)
                : null;
    }

    /** Checks everything that depends on the database or on other lines of the same sale. Adds to errors. */
    private void checkSale(String ref, List<Row> rows, Row first, Long enterpriseId, AuthenticatedUser user,
                           Map<String, Optional<Store>> storeCache, Map<String, Optional<Product>> productCache, Errors errors) {
        // Lines of one sale must agree on the sale-level fields.
        Set<String> skus = new HashSet<>();
        for (Row r : rows) {
            if (!r.soldAt().equals(first.soldAt())) {
                errors.add(r.number(), ref, "sold_at differs from the first line of sale '" + ref + "'.");
            }
            if (!r.storeCode().equalsIgnoreCase(first.storeCode())) {
                errors.add(r.number(), ref, "store_code differs from the first line of sale '" + ref + "'.");
            }
            if (r.paymentMethod() != first.paymentMethod()) {
                errors.add(r.number(), ref, "payment_method differs from the first line of sale '" + ref + "'.");
            }
            if (!skus.add(r.sku().toUpperCase(Locale.ROOT))) {
                errors.add(r.number(), ref, "SKU '" + r.sku() + "' appears more than once in sale '" + ref + "'.");
            }
        }

        Optional<Store> store = storeCache.computeIfAbsent(first.storeCode().toUpperCase(Locale.ROOT),
                code -> lookUpUsableStore(enterpriseId, code, user));
        if (store.isEmpty()) {
            errors.add(first.number(), ref, "Unknown store code '" + first.storeCode() + "', or it is inactive or not assigned to you.");
        }

        for (Row r : rows) {
            Optional<Product> product = productCache.computeIfAbsent(r.sku().toUpperCase(Locale.ROOT),
                    sku -> products.findByEnterpriseIdAndSku(enterpriseId, sku));
            if (product.isEmpty()) {
                errors.add(r.number(), ref, "Unknown SKU '" + r.sku() + "'.");
            } else if (!product.get().isActive()) {
                errors.add(r.number(), ref, "SKU '" + r.sku() + "' is inactive.");
            }
        }

        if (sales.existsByEnterpriseIdAndExternalRef(enterpriseId, ref)) {
            errors.add(first.number(), ref, "Sale reference '" + ref + "' has already been imported.");
        }
    }

    private Optional<Store> lookUpUsableStore(Long enterpriseId, String code, AuthenticatedUser user) {
        return storeRepository.findByEnterpriseIdAndStoreCode(enterpriseId, code)
                .filter(s -> s.getStatus() == StoreStatus.ACTIVE)
                .filter(s -> user.role() == Role.ENTERPRISE_ADMIN || access.assignedStoreIds().contains(s.getId()));
    }

    // ------------------------------------------------------------------ small helpers

    private Instant parseInstant(String raw) {
        String s = raw.trim().replace(' ', 'T');
        try {
            return Instant.parse(s);
        } catch (DateTimeParseException ignored) {
            // try the next format
        }
        try {
            return OffsetDateTime.parse(s).toInstant();
        } catch (DateTimeParseException ignored) {
            // try the next format
        }
        try {
            return LocalDateTime.parse(s).atZone(zone).toInstant();
        } catch (DateTimeParseException ignored) {
            // try the next format
        }
        try {
            return LocalDate.parse(s).atStartOfDay(zone).toInstant();
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    private static BigDecimal parseMoney(String raw, String field, List<String> problems) {
        if (raw.isEmpty()) {
            return null;
        }
        try {
            BigDecimal value = new BigDecimal(raw);
            if (value.signum() < 0) {
                problems.add(field + " cannot be negative.");
                return null;
            }
            if (value.stripTrailingZeros().scale() > 2 || value.precision() - value.scale() > 10) {
                problems.add(field + " '" + raw + "' must have at most 2 decimals and 10 whole digits.");
                return null;
            }
            return value;
        } catch (NumberFormatException e) {
            problems.add(field + " '" + raw + "' is not a number.");
            return null;
        }
    }

    private static String cell(List<String> cells, Map<String, Integer> columns, String name) {
        Integer index = columns.get(name);
        return index == null || index >= cells.size() ? "" : cells.get(index).trim();
    }

    private static String sanitiseFileName(String name) {
        if (name == null || name.isBlank()) {
            return "upload.csv";
        }
        String base = name.replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1);
        return base.length() > 255 ? base.substring(base.length() - 255) : base;
    }

    private static BatchResponse toResponse(ImportBatch b, List<ImportRowError> errors, boolean truncated) {
        List<RowErrorResponse> errorResponses = errors == null ? null : errors.stream()
                .sorted(Comparator.comparingInt(ImportRowError::getRowNum))
                .map(e -> new RowErrorResponse(e.getRowNum(), e.getSaleRef(), e.getMessage()))
                .toList();
        return new BatchResponse(b.getId(), b.getFileName(), b.getImportType(), b.getStatus(), b.isAffectStock(),
                b.getTotalRows(), b.getSuccessfulRows(), b.getFailedRows(), b.getSalesCreated(),
                b.getUploadedByUserId(), b.getCreatedAt(), errorResponses, truncated);
    }
}
