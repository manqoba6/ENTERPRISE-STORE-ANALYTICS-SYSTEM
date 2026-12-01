package com.storeanalytics.store;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;

public final class StoreDtos {

    private StoreDtos() {
    }

    public record CreateRequest(
            @NotBlank @Size(max = 150) String name,
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{2,30}", message = "must be 2 to 30 letters, digits, hyphens or underscores") String storeCode,
            @Size(max = 255) String address,
            @Size(max = 30) String phone) {
    }

    /** The store code is permanent: it is used on receipts and reports. */
    public record UpdateRequest(
            @NotBlank @Size(max = 150) String name,
            @Size(max = 255) String address,
            @Size(max = 30) String phone) {
    }

    public record StatusRequest(@NotNull StoreStatus status) {
    }

    public record AssignRequest(@NotNull Long userId) {
    }

    public record AssignmentResponse(Long storeId, Long userId, Instant assignedAt) {
    }

    public record Response(Long id, String name, String storeCode, String address, String phone,
                           StoreStatus status, Instant createdAt, Instant updatedAt) {
        public static Response from(Store s) {
            return new Response(s.getId(), s.getName(), s.getStoreCode(), s.getAddress(), s.getPhone(),
                    s.getStatus(), s.getCreatedAt(), s.getUpdatedAt());
        }
    }
}
