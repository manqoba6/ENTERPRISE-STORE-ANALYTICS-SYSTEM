package com.storeanalytics.user;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.storeanalytics.AbstractIntegrationTest;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

class UserManagementTest extends AbstractIntegrationTest {

    @Test
    void usersAreTenantScopedAndNeverExposePasswordHashes() throws Exception {
        String slugA = uniqueSlug("usa");
        String adminA = newEnterpriseAdminToken("User Test A", slugA);
        String adminB = newEnterpriseAdminToken("User Test B", uniqueSlug("usb"));

        long analystId = createUser(adminA, "analyst@" + slugA + ".example.com", "BUSINESS_ANALYST");

        String body = mvc.perform(get("/api/users/" + analystId).header(HttpHeaders.AUTHORIZATION, bearer(adminA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("BUSINESS_ANALYST"))
                .andExpect(jsonPath("$.passwordHash").doesNotExist())
                .andExpect(jsonPath("$.password").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(body).doesNotContain("$2a$");

        // Another enterprise's administrator cannot read or modify this user.
        mvc.perform(get("/api/users/" + analystId).header(HttpHeaders.AUTHORIZATION, bearer(adminB)))
                .andExpect(status().isNotFound());
        mvc.perform(put("/api/users/" + analystId).header(HttpHeaders.AUTHORIZATION, bearer(adminB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("fullName", "X", "role", "STAFF", "active", false))))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/users/" + analystId + "/reset-password").header(HttpHeaders.AUTHORIZATION, bearer(adminB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("newPassword", "BrandNewPassw0rd!"))))
                .andExpect(status().isNotFound());

        // The list only contains the caller's own enterprise (the admin and the analyst).
        mvc.perform(get("/api/users").header(HttpHeaders.AUTHORIZATION, bearer(adminA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2));
    }

    @Test
    void creationRulesAreEnforced() throws Exception {
        String slug = uniqueSlug("usc");
        String admin = newEnterpriseAdminToken("User Test C", slug);
        String email = "staff@" + slug + ".example.com";
        createUser(admin, email, "STAFF");

        // Duplicate email (case-insensitive) is a conflict.
        mvc.perform(post("/api/users").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("fullName", "Dup", "email", email.toUpperCase(), "password", PASSWORD, "role", "STAFF"))))
                .andExpect(status().isConflict());

        // Platform administrators cannot be created inside an enterprise.
        mvc.perform(post("/api/users").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("fullName", "Evil", "email", "evil@" + slug + ".example.com", "password", PASSWORD, "role", "PLATFORM_ADMIN"))))
                .andExpect(status().isBadRequest());

        // A weak password is rejected with a field error.
        mvc.perform(post("/api/users").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("fullName", "Weak", "email", "weak@" + slug + ".example.com", "password", "short", "role", "STAFF"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.password").exists());
    }

    @Test
    void deactivatingAUserLocksThemOutAndAdminCannotLockThemselvesOut() throws Exception {
        String slug = uniqueSlug("usd");
        String admin = newEnterpriseAdminToken("User Test D", slug);
        String staffEmail = "staff@" + slug + ".example.com";
        long staffId = createUser(admin, staffEmail, "STAFF");
        String staffToken = login(staffEmail, PASSWORD);

        mvc.perform(put("/api/users/" + staffId).header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("fullName", "Staff Member", "role", "STAFF", "active", false))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false));

        // Existing token and new logins both stop working.
        mvc.perform(get("/api/auth/me").header(HttpHeaders.AUTHORIZATION, bearer(staffToken)))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", staffEmail, "password", PASSWORD))))
                .andExpect(status().isUnauthorized());

        // An administrator cannot deactivate or demote their own account.
        long adminId = ((Number) JsonPath.read(
                mvc.perform(get("/api/auth/me").header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                        .andReturn().getResponse().getContentAsString(), "$.user.id")).longValue();
        mvc.perform(put("/api/users/" + adminId).header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("fullName", "Admin", "role", "ENTERPRISE_ADMIN", "active", false))))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/users/" + adminId).header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("fullName", "Admin", "role", "STAFF", "active", true))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void passwordResetReplacesTheOldPassword() throws Exception {
        String slug = uniqueSlug("use");
        String admin = newEnterpriseAdminToken("User Test E", slug);
        String email = "staff@" + slug + ".example.com";
        long staffId = createUser(admin, email, "STAFF");

        mvc.perform(post("/api/users/" + staffId + "/reset-password").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("newPassword", "BrandNewPassw0rd!"))))
                .andExpect(status().isNoContent());

        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", PASSWORD))))
                .andExpect(status().isUnauthorized());
        login(email, "BrandNewPassw0rd!");
    }

    @Test
    void platformAdministratorHasNoAccessToTenantUsersOrStores() throws Exception {
        String platform = platformToken();
        mvc.perform(get("/api/users").header(HttpHeaders.AUTHORIZATION, bearer(platform))).andExpect(status().isForbidden());
        mvc.perform(get("/api/stores").header(HttpHeaders.AUTHORIZATION, bearer(platform))).andExpect(status().isForbidden());
    }
}
