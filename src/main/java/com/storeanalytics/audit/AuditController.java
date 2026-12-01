package com.storeanalytics.audit;

import com.storeanalytics.common.PageResponse;
import com.storeanalytics.security.AuthenticatedUser;
import com.storeanalytics.security.CurrentUser;
import com.storeanalytics.user.Role;
import java.time.Instant;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Read access to the audit trail. Enterprise Administrators see their own enterprise's events (including sign-in
 * attempts for their users). Platform Administrators see only platform-level events (enterprise management and
 * their own sign-ins), never tenant activity.
 */
@RestController
@RequestMapping("/api/audit-logs")
@PreAuthorize("hasAnyRole('ENTERPRISE_ADMIN','PLATFORM_ADMIN')")
public class AuditController {

    public record AuditResponse(Long id, Long userId, String actorEmail, String action, String entityType, Long entityId,
                                String details, String ipAddress, Instant createdAt) {
    }

    private final AuditLogRepository repository;

    public AuditController(AuditLogRepository repository) {
        this.repository = repository;
    }

    /** GET /api/audit-logs?action=SALE_VOIDED&userId=5&from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z */
    @GetMapping
    @Transactional(readOnly = true)
    public PageResponse<AuditResponse> list(
            @RequestParam(name = "action", required = false) String action,
            @RequestParam(name = "userId", required = false) Long userId,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @PageableDefault(size = 50, sort = {"createdAt", "id"}, direction = Sort.Direction.DESC) Pageable pageable) {
        AuthenticatedUser user = CurrentUser.get();

        Specification<AuditLog> spec = user.role() == Role.PLATFORM_ADMIN
                ? (root, query, cb) -> cb.isNull(root.get("enterpriseId"))
                : (root, query, cb) -> cb.equal(root.get("enterpriseId"), user.enterpriseId());
        if (action != null && !action.isBlank()) {
            String wanted = action.trim().toUpperCase();
            spec = spec.and((root, query, cb) -> cb.equal(root.get("action"), wanted));
        }
        if (userId != null) {
            spec = spec.and((root, query, cb) -> cb.equal(root.get("userId"), userId));
        }
        if (from != null) {
            spec = spec.and((root, query, cb) -> cb.greaterThanOrEqualTo(root.<Instant>get("createdAt"), from));
        }
        if (to != null) {
            spec = spec.and((root, query, cb) -> cb.lessThan(root.<Instant>get("createdAt"), to));
        }
        return PageResponse.from(repository.findAll(spec, pageable), a -> new AuditResponse(a.getId(), a.getUserId(),
                a.getActorEmail(), a.getAction(), a.getEntityType(), a.getEntityId(), a.getDetails(), a.getIpAddress(), a.getCreatedAt()));
    }
}
