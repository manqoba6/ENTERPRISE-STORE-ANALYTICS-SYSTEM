package com.storeanalytics.audit;

import com.storeanalytics.security.AuthenticatedUser;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Writes the audit trail. Never put secrets (passwords, tokens) in the details.
 * <ul>
 *   <li>{@link #log}: joins the caller's transaction, so if the business action rolls back, its audit line does too.</li>
 *   <li>{@link #logIndependent} and {@link #logFor}: always written, even if the caller fails or is read-only
 *       (failed sign-ins, report downloads).</li>
 * </ul>
 */
@Service
public class AuditService {

    private final AuditLogRepository repository;

    public AuditService(AuditLogRepository repository) {
        this.repository = repository;
    }

    /** Records an action by the signed-in user. */
    @Transactional
    public void log(String action, String entityType, Long entityId, String details) {
        save(currentActor(), action, entityType, entityId, details);
    }

    /** Like {@link #log} but in its own transaction. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void logIndependent(String action, String entityType, Long entityId, String details) {
        save(currentActor(), action, entityType, entityId, details);
    }

    /** For events with no signed-in user (sign-in attempts, password reset): the actor is given explicitly. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void logFor(Long enterpriseId, Long userId, String actorEmail, String action, String entityType, Long entityId, String details) {
        save(new Actor(enterpriseId, userId, actorEmail), action, entityType, entityId, details);
    }

    private record Actor(Long enterpriseId, Long userId, String email) {
    }

    private Actor currentActor() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof AuthenticatedUser user) {
            return new Actor(user.enterpriseId(), user.userId(), user.email());
        }
        return new Actor(null, null, null);
    }

    private void save(Actor actor, String action, String entityType, Long entityId, String details) {
        AuditLog entry = new AuditLog();
        entry.setEnterpriseId(actor.enterpriseId());
        entry.setUserId(actor.userId());
        entry.setActorEmail(truncate(actor.email(), 255));
        entry.setAction(action);
        entry.setEntityType(entityType);
        entry.setEntityId(entityId);
        entry.setDetails(truncate(details, 1000));
        entry.setIpAddress(clientIp());
        repository.save(entry);
    }

    private static String clientIp() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servlet) {
            return truncate(servlet.getRequest().getRemoteAddr(), 45);
        }
        return null;
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
