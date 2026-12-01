package com.storeanalytics.store;

import com.storeanalytics.audit.AuditService;
import com.storeanalytics.common.BadRequestException;
import com.storeanalytics.common.ConflictException;
import com.storeanalytics.common.ResourceNotFoundException;
import com.storeanalytics.security.CurrentUser;
import com.storeanalytics.store.StoreDtos.AssignmentResponse;
import com.storeanalytics.user.AppUser;
import com.storeanalytics.user.Role;
import com.storeanalytics.user.UserDtos;
import com.storeanalytics.user.UserRepository;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class StoreAssignmentService {

    private final StoreService stores;
    private final UserRepository users;
    private final StoreUserRepository storeUsers;

    private final AuditService audit;

    public StoreAssignmentService(StoreService stores, UserRepository users, StoreUserRepository storeUsers, AuditService audit) {
        this.audit = audit;
        this.stores = stores;
        this.users = users;
        this.storeUsers = storeUsers;
    }

    @Transactional
    public AssignmentResponse assign(Long storeId, Long userId) {
        Long enterpriseId = CurrentUser.enterpriseId();
        Store store = stores.find(storeId);
        AppUser user = users.findByIdAndEnterpriseId(userId, enterpriseId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found."));

        if (user.getRole() == Role.ENTERPRISE_ADMIN) {
            throw new BadRequestException("Enterprise administrators already have access to every store.");
        }
        if (storeUsers.existsByStoreIdAndUserId(store.getId(), user.getId())) {
            throw new ConflictException("This user is already assigned to the store.");
        }
        StoreUser assignment = new StoreUser();
        assignment.setEnterpriseId(enterpriseId);
        assignment.setStoreId(store.getId());
        assignment.setUserId(user.getId());
        assignment = storeUsers.save(assignment);
        audit.log("STORE_USER_ASSIGNED", "STORE", store.getId(), "user=" + user.getEmail());
        return new AssignmentResponse(store.getId(), user.getId(), assignment.getAssignedAt());
    }

    @Transactional
    public void unassign(Long storeId, Long userId) {
        Long enterpriseId = CurrentUser.enterpriseId();
        stores.find(storeId);
        StoreUser assignment = storeUsers.findByStoreIdAndUserIdAndEnterpriseId(storeId, userId, enterpriseId)
                .orElseThrow(() -> new ResourceNotFoundException("Assignment not found."));
        storeUsers.delete(assignment);
        audit.log("STORE_USER_UNASSIGNED", "STORE", storeId, "userId=" + userId);
    }

    @Transactional(readOnly = true)
    public List<UserDtos.Response> listUsers(Long storeId) {
        Long enterpriseId = CurrentUser.enterpriseId();
        stores.find(storeId);
        List<Long> userIds = storeUsers.findByStoreIdAndEnterpriseId(storeId, enterpriseId)
                .stream().map(StoreUser::getUserId).toList();
        return users.findAllById(userIds).stream().map(UserDtos.Response::from).toList();
    }
}
