package com.storeanalytics.reports;

import java.time.Instant;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Permission matrix: Enterprise Administrators, Store Managers and Business Analysts export reports (assigned stores). */
@RestController
@RequestMapping("/api/reports")
@PreAuthorize("hasAnyRole('ENTERPRISE_ADMIN','STORE_MANAGER','BUSINESS_ANALYST')")
public class ReportController {

    private final ReportService service;

    public ReportController(ReportService service) {
        this.service = service;
    }

    /**
     * GET /api/reports/sales?format=CSV|PDF&from=...&to=...&storeId=...
     * 'from' is inclusive and 'to' exclusive (ISO-8601 instants); default is the last 30 days.
     */
    @GetMapping("/sales")
    public ResponseEntity<byte[]> sales(
            @RequestParam(name = "format", defaultValue = "CSV") ReportFormat format,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(name = "storeId", required = false) Long storeId) {
        ReportService.ReportFile file = service.salesReport(format, from, to, storeId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file.filename()).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(file.contentType()))
                .body(file.content());
    }
}
