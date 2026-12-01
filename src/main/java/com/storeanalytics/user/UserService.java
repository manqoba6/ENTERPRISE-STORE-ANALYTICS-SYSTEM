package com.storeanalytics.user;

import com.storeanalytics.auth.RefreshTokenService;
import com.storeanalytics.audit.AuditService;
import com.storeanalytics.common.BadRequestException;
import com.storeanalytics.common.ConflictException;
import com.storeanalytics.common.PageResponse;
import com.storeanalytics.common.ResourceNotFoundException;
import com.storeanalytics.security.CurrentUser;
import com.storeanalytics.user.UserDtos.CreateRequest;
import com.storeanalytics.user.UserDtos.ResetPasswordRequest;
import com.storeanalytics.user.UserDtos.Response;
import com.storeanalytics.user.UserDtos.UpdateRequest;
import java.util.Locale;
import org.springframework.data.domain.Pageable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** User management for the caller's own enterprise. Every query is scoped by the authenticated user's enterprise. */
@Service
public class UserService {

    private final UserRepository users;
    private final PasswordEncoder encoder;

    private final AuditService audit;

    private final RefreshTokenService refreshTokens;

    public UserService(UserRepository users, PasswordEncoder encoder, AuditService audit, RefreshTokenService refreshTokens) {
        this.refreshTokens = refreshTokens;
        this.audit = audit;
        this.users = users;
        this.encoder = encoder;
    }

    @Transactional
    public Response create(CreateRequest request) {
        requireTenantRole(request.role());
        String email = request.email().trim().toLowerCase(Locale.ROOT);
        if (users.existsByEmail(email)) {
            throw new ConflictException("A user with this email already exists.");
        }
        AppUser user = new AppUser();
        user.setEnterpriseId(CurrentUser.enterpriseId());
        user.setFullName(request.fullName().trim());
        user.setEmail(email);
        user.setPasswordHash(encoder.encode(request.password()));
        user.setRole(request.role());
        user.setActive(true);
        AppUser saved = users.save(user);
        audit.log("USER_CREATED", "USER", saved.getId(), "email=" + saved.getEmail() + ", role=" + saved.getRole());
        return Response.from(saved);
    }

    @Transactional(readOnly = true)
    public PageResponse<Response> list(Pageable pageable) {
        return PageResponse.from(users.findByEnterpriseId(CurrentUser.enterpriseId(), pageable), Response::from);
    }

    @Transactional(readOnly = true)
    public Response get(Long id) {
        return Response.from(find(id));
    }

    @Transactional
    public Response update(Long id, UpdateRequest request) {
        requireTenantRole(request.role());
        AppUser user = find(id);
        boolean editingSelf = CurrentUser.get().userId().equals(id);
        if (editingSelf && (request.role() != user.getRole() || !request.active())) {
            // Prevents an administrator from locking themselves (and possibly the whole enterprise) out.
            throw new BadRequestException("You cannot change your own role or deactivate your own account.");
        }
        boolean wasActive = user.isActive();
        Role oldRole = user.getRole();
        user.setFullName(request.fullName().trim());
        user.setRole(request.role());
        user.setActive(request.active());
        if (wasActive && !request.active()) {
            // A deactivated user is signed out everywhere at once.
            user.bumpTokenVersion();
            refreshTokens.revokeAll(user.getId());
        }
        AppUser saved = users.save(user);
        audit.log("USER_UPDATED", "USER", saved.getId(), "role=" + oldRole + "->" + saved.getRole() + ", active=" + wasActive + "->" + saved.isActive());
        return Response.from(saved);
    }

    @Transactional
    public void resetPassword(Long id, ResetPasswordRequest request) {
        AppUser user = find(id);
        user.setPasswordHash(encoder.encode(request.newPassword()));
        user.bumpTokenVersion();                      // the user's existing sessions end now
        users.save(user);
        refreshTokens.revokeAll(user.getId());
        audit.log("USER_PASSWORD_RESET_BY_ADMIN", "USER", user.getId(), "email=" + user.getEmail());
    }

    private AppUser find(Long id) {
        // Cross-tenant ids look exactly like missing ones: 404, never 403, so existence is not revealed.
        return users.findByIdAndEnterpriseId(id, CurrentUser.enterpriseId())
                .orElseThrow(() -> new ResourceNotFoundException("User not found."));
    }

    private static void requireTenantRole(Role role) {
        if (role == Role.PLATFORM_ADMIN) {
            throw new BadRequestException("Platform administrators cannot be created inside an enterprise.");
        }
    }
}
