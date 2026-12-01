package com.storeanalytics.store;

import com.storeanalytics.common.PageResponse;
import com.storeanalytics.store.StoreDtos.AssignRequest;
import com.storeanalytics.store.StoreDtos.AssignmentResponse;
import com.storeanalytics.store.StoreDtos.CreateRequest;
import com.storeanalytics.store.StoreDtos.Response;
import com.storeanalytics.store.StoreDtos.StatusRequest;
import com.storeanalytics.store.StoreDtos.UpdateRequest;
import com.storeanalytics.user.UserDtos;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/stores")
public class StoreController {

    // Permission matrix, section 2.1 of the design document.
    private static final String ADMIN = "hasRole('ENTERPRISE_ADMIN')";
    // Staff may read the stores they are assigned to (the list is already scoped to them), because they need the
    // store names to record sales. They still cannot create, change or assign anything.
    private static final String VIEWERS = "hasAnyRole('ENTERPRISE_ADMIN','STORE_MANAGER','BUSINESS_ANALYST','STAFF')";

    private final StoreService stores;
    private final StoreAssignmentService assignments;

    public StoreController(StoreService stores, StoreAssignmentService assignments) {
        this.stores = stores;
        this.assignments = assignments;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(ADMIN)
    public Response create(@Valid @RequestBody CreateRequest request) {
        return stores.create(request);
    }

    @GetMapping
    @PreAuthorize(VIEWERS)
    public PageResponse<Response> list(Pageable pageable) {
        return stores.list(pageable);
    }

    @GetMapping("/{id}")
    @PreAuthorize(VIEWERS)
    public Response get(@PathVariable("id") Long id) {
        return stores.get(id);
    }

    @PutMapping("/{id}")
    @PreAuthorize(ADMIN)
    public Response update(@PathVariable("id") Long id, @Valid @RequestBody UpdateRequest request) {
        return stores.update(id, request);
    }

    @PatchMapping("/{id}/status")
    @PreAuthorize(ADMIN)
    public Response setStatus(@PathVariable("id") Long id, @Valid @RequestBody StatusRequest request) {
        return stores.setStatus(id, request.status());
    }

    @PostMapping("/{storeId}/users")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(ADMIN)
    public AssignmentResponse assignUser(@PathVariable("storeId") Long storeId, @Valid @RequestBody AssignRequest request) {
        return assignments.assign(storeId, request.userId());
    }

    @GetMapping("/{storeId}/users")
    @PreAuthorize(ADMIN)
    public List<UserDtos.Response> listUsers(@PathVariable("storeId") Long storeId) {
        return assignments.listUsers(storeId);
    }

    @DeleteMapping("/{storeId}/users/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize(ADMIN)
    public void unassignUser(@PathVariable("storeId") Long storeId, @PathVariable("userId") Long userId) {
        assignments.unassign(storeId, userId);
    }
}
