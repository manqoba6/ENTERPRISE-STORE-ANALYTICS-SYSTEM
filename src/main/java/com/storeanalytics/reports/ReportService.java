package com.storeanalytics.reports;

import com.storeanalytics.audit.AuditService;
import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import com.storeanalytics.analytics.AnalyticsDtos.CategoryRow;
import com.storeanalytics.analytics.AnalyticsDtos.Metrics;
import com.storeanalytics.analytics.AnalyticsDtos.ProductRow;
import com.storeanalytics.analytics.AnalyticsDtos.StoreRow;
import com.storeanalytics.analytics.AnalyticsDtos.SummaryResponse;
import com.storeanalytics.analytics.AnalyticsProperties;
import com.storeanalytics.analytics.AnalyticsService;
import com.storeanalytics.common.BadRequestException;
import com.storeanalytics.enterprise.EnterpriseRepository;
import com.storeanalytics.security.CurrentUser;
import com.storeanalytics.store.StoreAccessService;
import com.storeanalytics.store.StoreRepository;
import com.storeanalytics.store.StoreScope;
import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Downloadable sales reports. Both formats are limited to the stores the caller may see, exactly like the
 * analytics endpoints. CSV lists every sale of the period (voided ones too, with their status); PDF is a
 * management summary built from the same numbers as the dashboard.
 */
@Service
@Transactional(readOnly = true)
public class ReportService {

    private static final int MAX_CSV_ROWS = 50_000;
    private static final long MAX_RANGE_DAYS = 1830;
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT);

    public record ReportFile(String filename, String contentType, byte[] content) {
    }

    private final NamedParameterJdbcTemplate jdbc;
    private final AnalyticsService analytics;
    private final StoreAccessService access;
    private final StoreRepository storeRepository;
    private final EnterpriseRepository enterprises;
    private final ZoneId zone;

    private final AuditService audit;

    public ReportService(NamedParameterJdbcTemplate jdbc, AnalyticsService analytics, StoreAccessService access,
                         StoreRepository storeRepository, EnterpriseRepository enterprises, AnalyticsProperties properties, AuditService audit) {
        this.audit = audit;
        this.jdbc = jdbc;
        this.analytics = analytics;
        this.access = access;
        this.storeRepository = storeRepository;
        this.enterprises = enterprises;
        this.zone = ZoneId.of(properties.zone() == null ? "Africa/Johannesburg" : properties.zone());
    }

    public ReportFile salesReport(ReportFormat format, Instant from, Instant to, Long storeId) {
        Instant end = to != null ? to : Instant.now();
        Instant start = from != null ? from : end.minus(30, ChronoUnit.DAYS);
        if (!start.isBefore(end)) {
            throw new BadRequestException("'from' must be earlier than 'to'.");
        }
        if (Duration.between(start, end).toDays() > MAX_RANGE_DAYS) {
            throw new BadRequestException("The period cannot be longer than five years.");
        }
        StoreScope scope = access.resolveScope(storeId);

        String firstDay = start.atZone(zone).format(DATE);
        String lastDay = end.minusNanos(1).atZone(zone).format(DATE);
        String filename = "sales-report-" + firstDay + "_to_" + lastDay + "." + format.extension();

        byte[] content = format == ReportFormat.CSV
                ? csv(scope, start, end).getBytes(StandardCharsets.UTF_8)
                : pdf(scope, storeId, start, end, firstDay, lastDay);
        audit.logIndependent("REPORT_EXPORTED", "REPORT", storeId, "format=" + format + ", period=" + firstDay + " to " + lastDay);
        return new ReportFile(filename, format.contentType(), content);
    }

    // ------------------------------------------------------------------ CSV

    private String csv(StoreScope scope, Instant from, Instant to) {
        CsvWriter writer = new CsvWriter();
        writer.row(List.of("sale_number", "sold_at", "store_code", "status", "payment_method", "cashier",
                "subtotal", "discount", "tax", "total"));
        if (scope.none()) {
            return writer.toString();
        }
        MapSqlParameterSource p = new MapSqlParameterSource().addValue("eid", scope.enterpriseId())
                .addValue("from", OffsetDateTime.ofInstant(from, ZoneOffset.UTC))
                .addValue("to", OffsetDateTime.ofInstant(to, ZoneOffset.UTC))
                .addValue("limit", MAX_CSV_ROWS + 1);
        String storeFilter = "";
        if (scope.storeIds() != null) {
            p.addValue("storeIds", scope.storeIds());
            storeFilter = " AND s.store_id IN (:storeIds)";
        }
        List<List<String>> rows = jdbc.query("""
                SELECT s.sale_number, s.sold_at, st.store_code, s.status, s.payment_method, u.full_name,
                       s.subtotal, s.discount_amount, s.tax_amount, s.total_amount
                FROM sales s
                JOIN stores st ON st.id = s.store_id AND st.enterprise_id = s.enterprise_id
                JOIN users u ON u.id = s.cashier_user_id
                WHERE s.enterprise_id = :eid AND s.sold_at >= :from AND s.sold_at < :to
                """ + storeFilter + " ORDER BY s.sold_at, s.id LIMIT :limit", p,
                (rs, n) -> List.of(
                        rs.getString("sale_number"),
                        rs.getObject("sold_at", OffsetDateTime.class).atZoneSameInstant(zone).format(DATE_TIME),
                        rs.getString("store_code"), rs.getString("status"), rs.getString("payment_method"),
                        rs.getString("full_name"),
                        rs.getBigDecimal("subtotal").toPlainString(), rs.getBigDecimal("discount_amount").toPlainString(),
                        rs.getBigDecimal("tax_amount").toPlainString(), rs.getBigDecimal("total_amount").toPlainString()));
        if (rows.size() > MAX_CSV_ROWS) {
            throw new BadRequestException("This report has more than " + MAX_CSV_ROWS + " sales. Choose a shorter period or a single store.");
        }
        rows.forEach(writer::row);
        return writer.toString();
    }

    // ------------------------------------------------------------------ PDF

    private byte[] pdf(StoreScope scope, Long storeId, Instant from, Instant to, String firstDay, String lastDay) {
        SummaryResponse summary = analytics.summary(from, to, storeId);
        List<StoreRow> storeRows = analytics.storeComparison(from, to);
        List<ProductRow> topProducts = analytics.products(from, to, storeId, AnalyticsService.Direction.TOP,
                AnalyticsService.RankBy.REVENUE, 10);
        List<CategoryRow> categories = analytics.categories(from, to, storeId);

        String enterpriseName = enterprises.findById(scope.enterpriseId()).map(e -> e.getName()).orElse("");
        String scopeText = storeId != null
                ? "Store " + storeRepository.findByIdAndEnterpriseId(storeId, scope.enterpriseId()).map(s -> s.getStoreCode() + " (" + s.getName() + ")").orElse("")
                : (scope.storeIds() == null ? "All stores" : "Your assigned stores");
        String currency = summary.currencyCode();

        Font title = new Font(Font.HELVETICA, 18, Font.BOLD, new Color(31, 56, 100));
        Font heading = new Font(Font.HELVETICA, 12, Font.BOLD, new Color(46, 117, 182));
        Font normal = new Font(Font.HELVETICA, 9, Font.NORMAL, Color.BLACK);
        Font small = new Font(Font.HELVETICA, 8, Font.NORMAL, Color.DARK_GRAY);
        Font headerFont = new Font(Font.HELVETICA, 9, Font.BOLD, Color.WHITE);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document document = new Document(PageSize.A4, 40, 40, 40, 40);
        try {
            PdfWriter.getInstance(document, out);
            document.open();

            document.add(new Paragraph("Sales report", title));
            document.add(new Paragraph(enterpriseName, new Font(Font.HELVETICA, 11, Font.NORMAL, Color.BLACK)));
            document.add(new Paragraph("Period: " + firstDay + " to " + lastDay + " (" + summary.period().timeZone() + ")   |   "
                    + scopeText, small));
            document.add(new Paragraph("Generated " + OffsetDateTime.now(zone).format(DATE_TIME) + ". Amounts in " + currency
                    + ". Revenue figures exclude voided sales. Net revenue excludes tax and is after discounts.", small));

            document.add(section("Summary", heading));
            Metrics m = summary.current();
            Metrics prev = summary.previous();
            PdfPTable summaryTable = table(new float[] {3f, 2f, 2f}, headerFont, "Measure", "This period", "Previous period");
            summaryRow(summaryTable, normal, "Sales", String.valueOf(m.salesCount()), String.valueOf(prev.salesCount()));
            summaryRow(summaryTable, normal, "Units sold", String.valueOf(m.unitsSold()), String.valueOf(prev.unitsSold()));
            summaryRow(summaryTable, normal, "Net revenue (excl. tax)", money(m.netRevenue()), money(prev.netRevenue()));
            summaryRow(summaryTable, normal, "Tax collected", money(m.taxCollected()), money(prev.taxCollected()));
            summaryRow(summaryTable, normal, "Gross revenue (incl. tax)", money(m.grossRevenue()), money(prev.grossRevenue()));
            summaryRow(summaryTable, normal, "Discounts given", money(m.discountTotal()), money(prev.discountTotal()));
            summaryRow(summaryTable, normal, "Cost of goods sold", money(m.costOfGoodsSold()), money(prev.costOfGoodsSold()));
            summaryRow(summaryTable, normal, "Gross profit", money(m.grossProfit()), money(prev.grossProfit()));
            summaryRow(summaryTable, normal, "Gross margin", percent(m.grossMarginPercent()), percent(prev.grossMarginPercent()));
            summaryRow(summaryTable, normal, "Average sale (net)", money(m.averageNetTransactionValue()), money(prev.averageNetTransactionValue()));
            summaryRow(summaryTable, normal, "Average sale (gross)", money(m.averageGrossTransactionValue()), money(prev.averageGrossTransactionValue()));
            document.add(summaryTable);
            if (summary.netRevenueChangePercent() != null) {
                document.add(new Paragraph("Net revenue change against the previous period: " + percent(summary.netRevenueChangePercent()), small));
            }

            document.add(section("Stores", heading));
            PdfPTable storeTable = table(new float[] {2f, 1.2f, 2f, 2f, 2f, 1.5f}, headerFont,
                    "Store", "Sales", "Net revenue", "Gross revenue", "Gross profit", "Margin");
            for (StoreRow r : storeRows) {
                row(storeTable, normal, r.storeCode() + " " + r.storeName(), String.valueOf(r.salesCount()), money(r.netRevenue()),
                        money(r.grossRevenue()), money(r.grossProfit()), percent(r.grossMarginPercent()));
            }
            document.add(storeTable);

            document.add(section("Top 10 products by revenue", heading));
            PdfPTable productTable = table(new float[] {1.6f, 3f, 1.2f, 2f, 2f, 1.5f}, headerFont,
                    "SKU", "Product", "Units", "Revenue", "Gross profit", "Margin");
            for (ProductRow r : topProducts) {
                row(productTable, normal, r.sku(), r.name(), String.valueOf(r.unitsSold()), money(r.revenue()),
                        money(r.grossProfit()), percent(r.grossMarginPercent()));
            }
            document.add(productTable);

            document.add(section("Category contribution", heading));
            PdfPTable categoryTable = table(new float[] {3f, 1.2f, 2f, 1.5f, 2f}, headerFont,
                    "Category", "Units", "Revenue", "Share", "Gross profit");
            for (CategoryRow r : categories) {
                row(categoryTable, normal, r.name(), String.valueOf(r.unitsSold()), money(r.revenue()),
                        percent(r.sharePercent()), money(r.grossProfit()));
            }
            document.add(categoryTable);
            document.add(new Paragraph("Product and category revenue is the sum of sale lines (tax excluded, before sale-level discounts).", small));

            document.close();
        } catch (DocumentException e) {
            throw new IllegalStateException("Could not build the PDF report", e);
        }
        return out.toByteArray();
    }

    private static Paragraph section(String text, Font font) {
        Paragraph p = new Paragraph(text, font);
        p.setSpacingBefore(14);
        p.setSpacingAfter(4);
        return p;
    }

    private static PdfPTable table(float[] widths, Font headerFont, String... headers) throws DocumentException {
        PdfPTable table = new PdfPTable(widths.length);
        table.setWidthPercentage(100);
        table.setWidths(widths);
        for (int i = 0; i < headers.length; i++) {
            PdfPCell cell = new PdfPCell(new Phrase(headers[i], headerFont));
            cell.setBackgroundColor(new Color(31, 56, 100));
            cell.setPadding(4);
            cell.setHorizontalAlignment(i == 0 ? Element.ALIGN_LEFT : Element.ALIGN_RIGHT);
            table.addCell(cell);
        }
        table.setHeaderRows(1);
        return table;
    }

    private static void summaryRow(PdfPTable table, Font font, String... cells) {
        row(table, font, cells);
    }

    private static void row(PdfPTable table, Font font, String... cells) {
        for (int i = 0; i < cells.length; i++) {
            PdfPCell cell = new PdfPCell(new Phrase(cells[i] == null ? "" : cells[i], font));
            cell.setPadding(3);
            cell.setHorizontalAlignment(i == 0 ? Element.ALIGN_LEFT : Element.ALIGN_RIGHT);
            table.addCell(cell);
        }
    }

    private static String money(BigDecimal value) {
        return value == null ? "-" : String.format(Locale.ROOT, "%,.2f", value);
    }

    private static String percent(BigDecimal value) {
        return value == null ? "-" : value.toPlainString() + "%";
    }
}
