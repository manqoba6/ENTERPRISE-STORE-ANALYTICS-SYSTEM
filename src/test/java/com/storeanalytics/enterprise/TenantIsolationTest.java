package com.storeanalytics.enterprise;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.storeanalytics.AbstractIntegrationTest;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

/**
 * End-to-end security tests against a real PostgreSQL (needs Docker running).
 * They prove the rules from Sections 9 and 14 of the design document: authentication is required,
 * roles are enforced, and one enterprise can never read another enterprise's data.
 */
class TenantIsolationTest extends AbstractIntegrationTest {

    @Test
    void enterpriseAdminCanReadOnlyTheirOwnEnterprise() throws Exception {
        String platform = login("root@test.local", "RootPassw0rd!");
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        long alpha = createEnterprise(platform, "Alpha Retail", "alpha-" + suffix);
        long beta = createEnterprise(platform, "Beta Stores", "beta-" + suffix);

        String alphaAdmin = login("admin@alpha-" + suffix + ".example.com", PASSWORD);

        mvc.perform(get("/api/enterprises/" + alpha).header(HttpHeaders.AUTHORIZATION, bearer(alphaAdmin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Alpha Retail"));

        // Another tenant's enterprise: forbidden.
        mvc.perform(get("/api/enterprises/" + beta).header(HttpHeaders.AUTHORIZATION, bearer(alphaAdmin)))
                .andExpect(status().isForbidden());

        // Listing and modifying enterprises is reserved for platform administrators.
        mvc.perform(get("/api/enterprises").header(HttpHeaders.AUTHORIZATION, bearer(alphaAdmin)))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/enterprises/" + alpha).header(HttpHeaders.AUTHORIZATION, bearer(alphaAdmin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Hacked", "email", "x@example.com", "status", "ACTIVE"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void requestsWithoutAValidTokenAreRejected() throws Exception {
        mvc.perform(get("/api/enterprises")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/enterprises").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void wrongPasswordIsRejectedWithAGenericError() throws Exception {
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", "root@test.local", "password", "wrong-password"))))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", "nobody@test.local", "password", "wrong-password"))))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void invalidEnterpriseRequestReturnsFieldErrors() throws Exception {
        String platform = login("root@test.local", "RootPassw0rd!");
        Map<String, Object> body = Map.of("name", "", "email", "not-an-email",
                "admin", Map.of("fullName", "A", "email", "a@example.com", "password", "short"));
        mvc.perform(post("/api/enterprises").header(HttpHeaders.AUTHORIZATION, bearer(platform))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.name").exists())
                .andExpect(jsonPath("$.errors.email").exists())
                .andExpect(jsonPath("$.errors['admin.password']").exists());
    }

    @Test
    void duplicateEnterpriseEmailIsAConflict() throws Exception {
        String platform = login("root@test.local", "RootPassw0rd!");
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        createEnterprise(platform, "Gamma Foods", "gamma-" + suffix);
        mvc.perform(post("/api/enterprises").header(HttpHeaders.AUTHORIZATION, bearer(platform))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(createBody("Gamma Again", "gamma-" + suffix, "other-admin"))))
                .andExpect(status().isConflict());
    }

    @Test
    void suspendingAnEnterpriseLocksOutItsUsersImmediately() throws Exception {
        String platform = login("root@test.local", "RootPassw0rd!");
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        long id = createEnterprise(platform, "Delta Mart", "delta-" + suffix);
        String adminToken = login("admin@delta-" + suffix + ".example.com", PASSWORD);

        Map<String, Object> suspend = Map.of("name", "Delta Mart", "email", "info@delta-" + suffix + ".example.com", "status", "SUSPENDED");
        mvc.perform(put("/api/enterprises/" + id).header(HttpHeaders.AUTHORIZATION, bearer(platform))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(suspend)))
                .andExpect(status().isOk());

        // The token issued earlier stops working, and a new login is refused.
        mvc.perform(get("/api/enterprises/" + id).header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", "admin@delta-" + suffix + ".example.com", "password", PASSWORD))))
                .andExpect(status().isUnauthorized());
    }
}
