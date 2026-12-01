package com.storeanalytics.auth;

import com.storeanalytics.audit.AuditService;
import com.storeanalytics.auth.AuthDtos.ChangePasswordRequest;
import com.storeanalytics.auth.AuthDtos.LoginRequest;
import com.storeanalytics.auth.AuthDtos.LoginResponse;
import com.storeanalytics.auth.AuthDtos.MeResponse;
import com.storeanalytics.auth.AuthDtos.UserSummary;
import com.storeanalytics.common.BadRequestException;
import com.storeanalytics.common.TooManyRequestsException;
import com.storeanalytics.security.AuthenticatedUser;
import com.storeanalytics.security.CurrentUser;
import com.storeanalytics.security.JwtService;
import com.storeanalytics.store.StoreAccessService;
import com.storeanalytics.user.AccountService;
import com.storeanalytics.user.AppUser;
import com.storeanalytics.user.Role;
import com.storeanalytics.user.UserRepository;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {

    private final AccountService accounts;
    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final JwtService jwtService;
    private final StoreAccessService storeAccess;
    private final RefreshTokenService refreshTokens;
    private final LoginRateLimiter limiter;
    private final AuditService audit;
    private final String dummyHash;

    public AuthService(AccountService accounts, UserRepository users, PasswordEncoder encoder, JwtService jwtService,
                       StoreAccessService storeAccess, RefreshTokenService refreshTokens, LoginRateLimiter limiter, AuditService audit) {
        this.accounts = accounts;
        this.users = users;
        this.encoder = encoder;
        this.jwtService = jwtService;
        this.storeAccess = storeAccess;
        this.refreshTokens = refreshTokens;
        this.limiter = limiter;
        this.audit = audit;
        // Compared against when the email is unknown, so unknown and known emails take about the same time.
        this.dummyHash = encoder.encode("not-a-real-password");
    }

    public LoginResponse login(LoginRequest request, String ip) {
        String email = request.email().trim().toLowerCase(Locale.ROOT);
        try {
            limiter.checkLogin(email, ip);
        } catch (TooManyRequestsException e) {
            Optional<AppUser> known = accounts.findByEmail(email);
            audit.logFor(known.map(AppUser::getEnterpriseId).orElse(null), known.map(AppUser::getId).orElse(null),
                    email, "LOGIN_BLOCKED", "USER", known.map(AppUser::getId).orElse(null), "Too many failed attempts");
            throw e;
        }

        // One generic error for unknown email, wrong password, inactive user or suspended enterprise,
        // so the API never reveals which accounts exist.
        Optional<AppUser> usable = accounts.findUsableByEmail(email);
        boolean passwordOk = usable
                .map(u -> encoder.matches(request.password(), u.getPasswordHash()))
                .orElseGet(() -> {
                    encoder.matches(request.password(), dummyHash);
                    return false;
                });

        if (!passwordOk) {
            limiter.recordLoginFailure(email, ip);
            Optional<AppUser> known = accounts.findByEmail(email);
            audit.logFor(known.map(AppUser::getEnterpriseId).orElse(null), known.map(AppUser::getId).orElse(null),
                    email, "LOGIN_FAILED", "USER", known.map(AppUser::getId).orElse(null), "Invalid credentials");
            throw new BadCredentialsException("Invalid email or password");
        }

        AppUser user = usable.get();
        limiter.clearLoginFailures(email);
        audit.logFor(user.getEnterpriseId(), user.getId(), user.getEmail(), "LOGIN_SUCCESS", "USER", user.getId(), null);
        return tokensFor(user, refreshTokens.issue(user.getId()));
    }

    /** Exchanges a refresh token for a new access token and a new refresh token. The old refresh token stops working. */
    public LoginResponse refresh(String refreshToken) {
        RefreshTokenService.Rotated rotated = refreshTokens.rotate(refreshToken);
        Optional<AppUser> user = accounts.findUsableById(rotated.userId());
        if (user.isEmpty()) {
            // The account was deactivated or its enterprise suspended since the token was issued.
            refreshTokens.revokeAll(rotated.userId());
            throw new BadCredentialsException("Invalid refresh token");
        }
        return tokensFor(user.get(), rotated.newToken());
    }

    /** Ends one session. Unknown or already used tokens are ignored, so calling it twice is harmless. */
    public void logout(String refreshToken) {
        refreshTokens.revoke(refreshToken).flatMap(users::findById).ifPresent(user ->
                audit.logFor(user.getEnterpriseId(), user.getId(), user.getEmail(), "LOGOUT", "USER", user.getId(), null));
    }

    /** The user changes their own password. Every session, including this one, must sign in again afterwards. */
    @Transactional
    public void changePassword(ChangePasswordRequest request) {
        AuthenticatedUser principal = CurrentUser.get();
        AppUser user = users.findById(principal.userId()).orElseThrow();
        if (!encoder.matches(request.currentPassword(), user.getPasswordHash())) {
            throw new BadRequestException("The current password is incorrect.");
        }
        if (request.currentPassword().equals(request.newPassword())) {
            throw new BadRequestException("The new password must be different from the current one.");
        }
        user.setPasswordHash(encoder.encode(request.newPassword()));
        user.bumpTokenVersion();
        users.save(user);
        refreshTokens.revokeAll(user.getId());
        audit.log("PASSWORD_CHANGED", "USER", user.getId(), null);
    }

    @Transactional(readOnly = true)
    public MeResponse me() {
        AuthenticatedUser principal = CurrentUser.get();
        AppUser user = accounts.findUsableById(principal.userId())
                .orElseThrow(() -> new BadCredentialsException("Account is not available"));
        boolean allStores = principal.role() == Role.ENTERPRISE_ADMIN;
        Set<Long> storeIds = allStores ? Set.of() : storeAccess.assignedStoreIds();
        return new MeResponse(UserSummary.from(user), allStores, storeIds);
    }

    private LoginResponse tokensFor(AppUser user, String refreshToken) {
        return new LoginResponse(jwtService.generateToken(user), refreshToken, "Bearer",
                jwtService.expiresInSeconds(), UserSummary.from(user));
    }
}
