package com.storeanalytics.store;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.storeanalytics.AbstractIntegrationTest;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

class StoreManagementTest extends AbstractIntegrationTest {

    @Test
    void storeCodesAreUniquePerEnterpriseAndStoresAreTenantScoped() throws Exception {
        String adminA = newEnterpriseAdminToken("Store Test A", uniqueSlug("sta"));
        String adminB = newEnterpriseAdminToken("Store Test B", uniqueSlug("stb"));

        long storeA = createStore(adminA, "Main Branch", "main");

        // The same code is fine in a different enterprise, and codes are stored upper-case.
        createStore(adminB, "Main Branch", "MAIN");

        // A duplicate inside the same enterprise is a conflict (codes are case-insensitive).
        mvc.perform(post("/api/stores").header(HttpHeaders.AUTHORIZATION, bearer(adminA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Another", "storeCode", "Main"))))
                .andExpect(status().isConflict());

        mvc.perform(get("/api/stores/" + storeA).header(HttpHeaders.AUTHORIZATION, bearer(adminA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.storeCode").value("MAIN"));

        // Another tenant cannot see, change or even detect this store: always 404.
        mvc.perform(get("/api/stores/" + storeA).header(HttpHeaders.AUTHORIZATION, bearer(adminB)))
                .andExpect(status().isNotFound());
        mvc.perform(put("/api/stores/" + storeA).header(HttpHeaders.AUTHORIZATION, bearer(adminB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Hijacked"))))
                .andExpect(status().isNotFound());
        mvc.perform(patch("/api/stores/" + storeA + "/status").header(HttpHeaders.AUTHORIZATION, bearer(adminB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("status", "INACTIVE"))))
                .andExpect(status().isNotFound());

        mvc.perform(get("/api/stores").header(HttpHeaders.AUTHORIZATION, bearer(adminA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1));
    }

    @Test
    void storeCanBeUpdatedAndDeactivated() throws Exception {
        String admin = newEnterpriseAdminToken("Store Test C", uniqueSlug("stc"));
        long id = createStore(admin, "Old Name", "S1");

        mvc.perform(put("/api/stores/" + id).header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "New Name", "address", "1 Long Street, Cape Town"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("New Name"))
                .andExpect(jsonPath("$.storeCode").value("S1"));

        mvc.perform(patch("/api/stores/" + id + "/status").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("status", "INACTIVE"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("INACTIVE"));
    }

    @Test
    void managerSeesOnlyAssignedStoresAndCannotManageStoresOrUsers() throws Exception {
        String slug = uniqueSlug("stm");
        String admin = newEnterpriseAdminToken("Store Test D", slug);
        long store1 = createStore(admin, "Branch One", "B1");
        long store2 = createStore(admin, "Branch Two", "B2");

        String managerEmail = "manager@" + slug + ".example.com";
        long managerId = createUser(admin, managerEmail, "STORE_MANAGER");

        mvc.perform(post("/api/stores/" + store1 + "/users").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("userId", managerId))))
                .andExpect(status().isCreated());

        String manager = login(managerEmail, PASSWORD);

        mvc.perform(get("/api/stores").header(HttpHeaders.AUTHORIZATION, bearer(manager)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].storeCode").value("B1"));
        mvc.perform(get("/api/stores/" + store1).header(HttpHeaders.AUTHORIZATION, bearer(manager)))
                .andExpect(status().isOk());
        mvc.perform(get("/api/stores/" + store2).header(HttpHeaders.AUTHORIZATION, bearer(manager)))
                .andExpect(status().isNotFound());

        mvc.perform(get("/api/auth/me").header(HttpHeaders.AUTHORIZATION, bearer(manager)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.allStores").value(false))
                .andExpect(jsonPath("$.storeIds[0]").value(store1));

        // Managers have view-only access to stores and no access to user management.
        mvc.perform(post("/api/stores").header(HttpHeaders.AUTHORIZATION, bearer(manager))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Nope", "storeCode", "NOPE"))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/users").header(HttpHeaders.AUTHORIZATION, bearer(manager)))
                .andExpect(status().isForbidden());

        // Unassigning removes access immediately.
        mvc.perform(delete("/api/stores/" + store1 + "/users/" + managerId).header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/stores/" + store1).header(HttpHeaders.AUTHORIZATION, bearer(manager)))
                .andExpect(status().isNotFound());
    }

    @Test
    void assignmentRulesAreEnforced() throws Exception {
        String slugA = uniqueSlug("sta2");
        String adminA = newEnterpriseAdminToken("Store Test E", slugA);
        String adminB = newEnterpriseAdminToken("Store Test F", uniqueSlug("stb2"));

        long store = createStore(adminA, "Branch", "BR");
        long staffId = createUser(adminA, "staff@" + slugA + ".example.com", "STAFF");
        long foreignUserId = createUser(adminB, "staff@" + uniqueSlug("other") + ".example.com", "STAFF");
        long adminAId = ((Number) com.jayway.jsonpath.JsonPath.read(
                mvc.perform(get("/api/auth/me").header(HttpHeaders.AUTHORIZATION, bearer(adminA)))
                        .andReturn().getResponse().getContentAsString(), "$.user.id")).longValue();

        // Assign once: created. Assign again: conflict.
        String body = json.writeValueAsString(Map.of("userId", staffId));
        mvc.perform(post("/api/stores/" + store + "/users").header(HttpHeaders.AUTHORIZATION, bearer(adminA))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/stores/" + store + "/users").header(HttpHeaders.AUTHORIZATION, bearer(adminA))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict());

        // A user from another enterprise cannot be assigned, and looks non-existent.
        mvc.perform(post("/api/stores/" + store + "/users").header(HttpHeaders.AUTHORIZATION, bearer(adminA))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("userId", foreignUserId))))
                .andExpect(status().isNotFound());

        // Enterprise administrators already see every store, so assigning them is rejected.
        mvc.perform(post("/api/stores/" + store + "/users").header(HttpHeaders.AUTHORIZATION, bearer(adminA))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("userId", adminAId))))
                .andExpect(status().isBadRequest());

        mvc.perform(get("/api/stores/" + store + "/users").header(HttpHeaders.AUTHORIZATION, bearer(adminA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(staffId));
    }

    @Test
    void staffCanReadTheirAssignedStoresButChangeNothing() throws Exception {
        String slug = uniqueSlug("sts");
        String admin = newEnterpriseAdminToken("Store Test S", slug);
        long store1 = createStore(admin, "Branch One", "B1");
        createStore(admin, "Branch Two", "B2");
        long staffId = createUser(admin, "staff@" + slug + ".example.com", "STAFF");
       assignUserToStore(admin, store1, staffId);
        String staff = login("staff@" + slug + ".example.com", PASSWORD);

        mvc.perform(get("/api/stores").header(HttpHeaders.AUTHORIZATION, bearer(staff)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].storeCode").value("B1"));
        mvc.perform(get("/api/stores/" + store1).header(HttpHeaders.AUTHORIZATION, bearer(staff)))
                .andExpect(status().isOk());

        // Read-only: no creating or changing stores, and no user management.
        mvc.perform(post("/api/stores").header(HttpHeaders.AUTHORIZATION, bearer(staff))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Nope", "storeCode", "NOPE"))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/users").header(HttpHeaders.AUTHORIZATION, bearer(staff))).andExpect(status().isForbidden());
    }
}
