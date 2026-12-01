package com.storeanalytics.user;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;

public final class UserDtos {

    private UserDtos() {
    }

    public record CreateRequest(
            @NotBlank @Size(max = 150) String fullName,
            @NotBlank @Email @Size(max = 255) String email,
            @NotBlank @Size(min = 8, max = 72) String password,
            @NotNull Role role) {
    }

    public record UpdateRequest(
            @NotBlank @Size(max = 150) String fullName,
            @NotNull Role role,
            @NotNull Boolean active) {
    }

    public record ResetPasswordRequest(@NotBlank @Size(min = 8, max = 72) String newPassword) {
    }

    /** Never includes the password hash. */
    public record Response(Long id, Long enterpriseId, String fullName, String email, Role role,
                           boolean active, Instant createdAt, Instant updatedAt) {
        public static Response from(AppUser u) {
            return new Response(u.getId(), u.getEnterpriseId(), u.getFullName(), u.getEmail(), u.getRole(),
                    u.isActive(), u.getCreatedAt(), u.getUpdatedAt());
        }
    }
}
