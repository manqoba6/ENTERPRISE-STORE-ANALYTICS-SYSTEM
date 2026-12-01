package com.storeanalytics.enterprise;

import com.storeanalytics.common.PageResponse;
import com.storeanalytics.enterprise.EnterpriseDtos.CreateRequest;
import com.storeanalytics.enterprise.EnterpriseDtos.Response;
import com.storeanalytics.enterprise.EnterpriseDtos.UpdateRequest;
import jakarta.validation.Valid;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/enterprises")
public class EnterpriseController {

    private static final String PLATFORM_ADMIN = "hasRole('PLATFORM_ADMIN')";

    private final EnterpriseService service;

    public EnterpriseController(EnterpriseService service) {
        this.service = service;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(PLATFORM_ADMIN)
    public Response create(@Valid @RequestBody CreateRequest request) {
        return service.create(request);
    }

    @GetMapping
    @PreAuthorize(PLATFORM_ADMIN)
    public PageResponse<Response> list(Pageable pageable) {
        return service.list(pageable);
    }

    /** Platform admins may view any enterprise; an enterprise admin only their own. */
    @GetMapping("/{id}")
    @PreAuthorize(PLATFORM_ADMIN + " or (hasRole('ENTERPRISE_ADMIN') and @tenantGuard.isOwn(#id))")
    public Response get(@PathVariable("id") Long id) {
        return service.get(id);
    }

    @PutMapping("/{id}")
    @PreAuthorize(PLATFORM_ADMIN)
    public Response update(@PathVariable("id") Long id, @Valid @RequestBody UpdateRequest request) {
        return service.update(id, request);
    }
}
