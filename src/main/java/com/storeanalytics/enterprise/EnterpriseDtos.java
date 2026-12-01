package com.storeanalytics.enterprise;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;

public final class EnterpriseDtos {

    private EnterpriseDtos() {
    }

    /** First Enterprise Administrator, created together with the enterprise. */
    public record AdminRequest(
            @NotBlank @Size(max = 150) String fullName,
            @NotBlank @Email @Size(max = 255) String email,
            @NotBlank @Size(min = 8, max = 72) String password) {
    }

    public record CreateRequest(
            @NotBlank @Size(max = 150) String name,
            @Size(max = 50) String registrationNumber,
            @NotBlank @Email @Size(max = 255) String email,
            @Size(max = 30) String phone,
            @Pattern(regexp = "[A-Z]{3}", message = "must be a 3-letter ISO currency code such as ZAR") String currencyCode,
            @NotNull @Valid AdminRequest admin) {
    }

    /** Currency is deliberately not updatable: changing it after sales exist would corrupt historical totals. */
    public record UpdateRequest(
            @NotBlank @Size(max = 150) String name,
            @Size(max = 50) String registrationNumber,
            @NotBlank @Email @Size(max = 255) String email,
            @Size(max = 30) String phone,
            @NotNull EnterpriseStatus status) {
    }

    public record Response(
            Long id, String name, String registrationNumber, String email, String phone,
            String currencyCode, EnterpriseStatus status, Instant createdAt, Instant updatedAt) {

        public static Response from(Enterprise e) {
            return new Response(e.getId(), e.getName(), e.getRegistrationNumber(), e.getEmail(), e.getPhone(),
                    e.getCurrencyCode(), e.getStatus(), e.getCreatedAt(), e.getUpdatedAt());
        }
    }
}
