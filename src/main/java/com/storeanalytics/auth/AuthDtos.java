package com.storeanalytics.auth;

import com.storeanalytics.user.AppUser;
import com.storeanalytics.user.Role;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Set;

public final class AuthDtos {

    private AuthDtos() {
    }

    public record LoginRequest(
            @NotBlank @Size(max = 255) String email,
            @NotBlank @Size(max = 72) String password) {
    }

    public record RefreshRequest(@NotBlank @Size(max = 200) String refreshToken) {
    }

    public record ForgotPasswordRequest(@NotBlank @Email @Size(max = 255) String email) {
    }

    public record ResetPasswordRequest(
            @NotBlank @Size(max = 200) String token,
            @NotBlank @Size(min = 8, max = 72) String newPassword) {
    }

    public record ChangePasswordRequest(
            @NotBlank @Size(max = 72) String currentPassword,
            @NotBlank @Size(min = 8, max = 72) String newPassword) {
    }

    public record UserSummary(Long id, String fullName, String email, Role role, Long enterpriseId) {
        public static UserSummary from(AppUser u) {
            return new UserSummary(u.getId(), u.getFullName(), u.getEmail(), u.getRole(), u.getEnterpriseId());
        }
    }

    /** The access token is short-lived; the refresh token (single use) obtains the next pair. */
    public record LoginResponse(String accessToken, String refreshToken, String tokenType, long expiresInSeconds, UserSummary user) {
    }

    /** allStores is true for Enterprise Administrators; otherwise storeIds lists the assigned stores. */
    public record MeResponse(UserSummary user, boolean allStores, Set<Long> storeIds) {
    }
}
