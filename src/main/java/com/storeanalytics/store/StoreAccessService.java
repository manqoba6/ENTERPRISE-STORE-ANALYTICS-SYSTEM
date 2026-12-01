package com.storeanalytics.store;

import com.storeanalytics.common.ResourceNotFoundException;
import com.storeanalytics.security.AuthenticatedUser;
import com.storeanalytics.security.CurrentUser;
import com.storeanalytics.user.Role;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Decides which stores the current user may see. Enterprise Administrators see every store of their
 * enterprise; every other role sees only the stores they are assigned to. Later phases (inventory,
 * sales, analytics) call this before touching store-level data.
 */
@Service
@Transactional(readOnly = true)
public class StoreAccessService {

    private final StoreUserRepository storeUsers;
    private final StoreRepository stores;

    public StoreAccessService(StoreUserRepository storeUsers, StoreRepository stores) {
        this.storeUsers = storeUsers;
        this.stores = stores;
    }

    public boolean hasEnterpriseWideAccess() {
        return CurrentUser.get().role() == Role.ENTERPRISE_ADMIN;
    }

    public Set<Long> assignedStoreIds() {
        AuthenticatedUser user = CurrentUser.get();
        if (user.enterpriseId() == null) {
            return Set.of();
        }
        return storeUsers.findStoreIdsByUser(user.userId(), user.enterpriseId());
    }

    /** Throws 404 (not 403) so the existence of stores the user cannot access is not revealed. */
    public void requireAccess(Long storeId) {
        if (!hasEnterpriseWideAccess() && !assignedStoreIds().contains(storeId)) {
            throw new ResourceNotFoundException("Store not found.");
        }
    }

    /**
     * The stores a read request may cover. With a storeId, that store must exist in the caller's enterprise and
     * be accessible to them (otherwise 404); without one, all stores they may see.
     */
    public StoreScope resolveScope(Long storeId) {
        AuthenticatedUser user = CurrentUser.get();
        Long enterpriseId = user.enterpriseId();
        if (storeId != null) {
            stores.findByIdAndEnterpriseId(storeId, enterpriseId)
                    .orElseThrow(() -> new ResourceNotFoundException("Store not found."));
            requireAccess(storeId);
            return new StoreScope(enterpriseId, Set.of(storeId), false);
        }
        if (hasEnterpriseWideAccess()) {
            return new StoreScope(enterpriseId, null, false);
        }
        Set<Long> assigned = assignedStoreIds();
        return new StoreScope(enterpriseId, assigned, assigned.isEmpty());
    }
}
