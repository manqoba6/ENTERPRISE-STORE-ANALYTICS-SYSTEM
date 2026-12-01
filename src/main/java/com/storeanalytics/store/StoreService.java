package com.storeanalytics.store;

import com.storeanalytics.audit.AuditService;
import com.storeanalytics.common.ConflictException;
import com.storeanalytics.common.PageResponse;
import com.storeanalytics.common.ResourceNotFoundException;
import com.storeanalytics.security.CurrentUser;
import com.storeanalytics.store.StoreDtos.CreateRequest;
import com.storeanalytics.store.StoreDtos.Response;
import com.storeanalytics.store.StoreDtos.UpdateRequest;
import java.util.Locale;
import java.util.Set;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class StoreService {

    private final StoreRepository stores;
    private final StoreAccessService access;

    private final AuditService audit;

    public StoreService(StoreRepository stores, StoreAccessService access, AuditService audit) {
        this.audit = audit;
        this.stores = stores;
        this.access = access;
    }

    @Transactional
    public Response create(CreateRequest request) {
        Long enterpriseId = CurrentUser.enterpriseId();
        String code = request.storeCode().trim().toUpperCase(Locale.ROOT);
        if (stores.existsByEnterpriseIdAndStoreCode(enterpriseId, code)) {
            throw new ConflictException("A store with this code already exists in your enterprise.");
        }
        Store store = new Store();
        store.setEnterpriseId(enterpriseId);
        store.setName(request.name().trim());
        store.setStoreCode(code);
        store.setAddress(blankToNull(request.address()));
        store.setPhone(blankToNull(request.phone()));
        Store saved = stores.save(store);
        audit.log("STORE_CREATED", "STORE", saved.getId(), "code=" + saved.getStoreCode() + ", name=" + saved.getName());
        return Response.from(saved);
    }

    @Transactional(readOnly = true)
    public PageResponse<Response> list(Pageable pageable) {
        Long enterpriseId = CurrentUser.enterpriseId();
        Page<Store> page;
        if (access.hasEnterpriseWideAccess()) {
            page = stores.findByEnterpriseId(enterpriseId, pageable);
        } else {
            Set<Long> ids = access.assignedStoreIds();
            page = ids.isEmpty() ? Page.empty(pageable) : stores.findByEnterpriseIdAndIdIn(enterpriseId, ids, pageable);
        }
        return PageResponse.from(page, Response::from);
    }

    @Transactional(readOnly = true)
    public Response get(Long id) {
        Store store = find(id);
        access.requireAccess(id);
        return Response.from(store);
    }

    @Transactional
    public Response update(Long id, UpdateRequest request) {
        Store store = find(id);
        store.setName(request.name().trim());
        store.setAddress(blankToNull(request.address()));
        store.setPhone(blankToNull(request.phone()));
        Store saved = stores.save(store);
        audit.log("STORE_UPDATED", "STORE", saved.getId(), "code=" + saved.getStoreCode() + ", name=" + saved.getName());
        return Response.from(saved);
    }

    @Transactional
    public Response setStatus(Long id, StoreStatus status) {
        Store store = find(id);
        store.setStatus(status);
        Store saved = stores.save(store);
        audit.log("STORE_STATUS_CHANGED", "STORE", saved.getId(), "code=" + saved.getStoreCode() + ", status=" + saved.getStatus());
        return Response.from(saved);
    }

    /** Looks up a store inside the caller's enterprise; other enterprises' stores look like missing ones. */
    public Store find(Long id) {
        return stores.findByIdAndEnterpriseId(id, CurrentUser.enterpriseId())
                .orElseThrow(() -> new ResourceNotFoundException("Store not found."));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
