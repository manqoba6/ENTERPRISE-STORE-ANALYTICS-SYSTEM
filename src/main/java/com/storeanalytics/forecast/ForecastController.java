package com.storeanalytics.forecast;

import com.storeanalytics.forecast.ForecastDtos.AccuracyResponse;
import com.storeanalytics.forecast.ForecastDtos.ForecastRow;
import com.storeanalytics.forecast.ForecastDtos.GenerateRequest;
import com.storeanalytics.forecast.ForecastDtos.GenerateResponse;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/**
 * Permission: Enterprise Administrators and Business Analysts generate forecasts; Enterprise Administrators,
 * Store Managers and Business Analysts read them (assigned stores only, except administrators).
 */
@RestController
@RequestMapping("/api/forecasts")
public class ForecastController {

    private static final String GENERATE = "hasAnyRole('ENTERPRISE_ADMIN','BUSINESS_ANALYST')";
    private static final String READ = "hasAnyRole('ENTERPRISE_ADMIN','STORE_MANAGER','BUSINESS_ANALYST')";

    private final ForecastService service;

    public ForecastController(ForecastService service) {
        this.service = service;
    }

    @PostMapping("/generate")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(GENERATE)
    public GenerateResponse generate(@Valid @RequestBody GenerateRequest request) {
        return service.generate(request);
    }

    /** GET /api/forecasts?storeId=1&from=2026-11-20&to=2026-12-05 (dates are local dates; default: next 30 days) */
    @GetMapping
    @PreAuthorize(READ)
    public List<ForecastRow> list(
            @RequestParam(name = "storeId", required = false) Long storeId,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return service.list(storeId, from, to);
    }

    /** GET /api/forecasts/accuracy?storeId=1&days=30 */
    @GetMapping("/accuracy")
    @PreAuthorize(READ)
    public AccuracyResponse accuracy(@RequestParam(name = "storeId") Long storeId,
                                     @RequestParam(name = "days", defaultValue = "30") int days) {
        return service.accuracy(storeId, days);
    }
}
