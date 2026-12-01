package com.storeanalytics.security;

import org.springframework.stereotype.Component;

/** Used from @PreAuthorize expressions, e.g. {@code @tenantGuard.isOwn(#id)}. */
@Component("tenantGuard")
public class TenantGuard {

    public boolean isOwn(Long enterpriseId) {
        Long mine = CurrentUser.get().enterpriseId();
        return mine != null && mine.equals(enterpriseId);
    }
}
