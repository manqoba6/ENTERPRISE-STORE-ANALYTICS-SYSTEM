package com.storeanalytics.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.storeanalytics.AbstractIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;

class AuditTest extends AbstractIntegrationTest {

    @Autowired JdbcTemplate jdbc;

    private ResultActions audit(String token, String query) throws Exception {
        return mvc.perform(get("/api/audit-logs" + query).header(HttpHeaders.AUTHORIZATION, bearer(token))).andExpect(status().isOk());
    }

    private ResultActions send(String method, String token, String url, Object body) throws Exception {
        var builder = method.equals("PUT") ? put(url) : post(url);
        return mvc.perform(builder.header(HttpHeaders.AUTHORIZATION, bearer(token)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body)));
    }

    @Test
    void importantActionsAreRecordedWithWhoWhatAndFromWhere() throws Exception {
        String slug = uniqueSlug("aua");
        String admin = newEnterpriseAdminToken("Audit A", slug);

        long store = createStore(admin, "Main", "MAIN");
        long staffId = createUser(admin, "staff@" + slug + ".example.com", "STAFF");
        long category = postForId("/api/categories", admin, Map.of("name", "General"));
        long product = postForId("/api/products", admin, Map.of("sku", "P-1", "name", "Product", "categoryId", category,
                "sellingPrice", 100.0, "costPrice", 60.0));
        send("PUT", admin, "/api/products/" + product, Map.of("name", "Product", "categoryId", category,
                "sellingPrice", 120.0, "costPrice", 60.0, "active", true)).andExpect(status().isOk());
        send("POST", admin, "/api/inventory/adjustments", Map.of("storeId", store, "productId", product,
                "movementType", "RESTOCK", "quantityDelta", 10)).andExpect(status().isCreated());
        String sale = send("POST", admin, "/api/sales", Map.of("storeId", store, "paymentMethod", "CASH",
                "items", List.of(Map.of("productId", product, "quantity", 1)))).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long saleId = ((Number) JsonPath.read(sale, "$.id")).longValue();
        send("POST", admin, "/api/sales/" + saleId + "/void", Map.of("reason", "Customer returned it")).andExpect(status().isOk());

        // A failed sign-in for a known user is recorded against that user's enterprise.
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", "staff@" + slug + ".example.com", "password", "wrong-password"))))
                .andExpect(status().isUnauthorized());

        audit(admin, "?action=STORE_CREATED").andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].entityId").value(store))
                .andExpect(jsonPath("$.content[0].actorEmail").value("admin@" + slug + ".example.com"));
        audit(admin, "?action=USER_CREATED").andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].entityId").value(staffId));
        audit(admin, "?action=PRODUCT_UPDATED").andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].details").value(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("before: price=100.00"),
                        org.hamcrest.Matchers.containsString("after: price=120.0"))));
        audit(admin, "?action=STOCK_ADJUSTED").andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].details").value(org.hamcrest.Matchers.containsString("balance=10")));
        audit(admin, "?action=SALE_VOIDED").andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].details").value(org.hamcrest.Matchers.containsString("Customer returned it")));
        audit(admin, "?action=LOGIN_FAILED").andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].actorEmail").value("staff@" + slug + ".example.com"));
        audit(admin, "?action=login_success").andExpect(jsonPath("$.totalElements").value(1))       // action filter ignores case
                .andExpect(jsonPath("$.content[0].ipAddress").value("127.0.0.1"));

        // Newest first, and the log never contains passwords or tokens.
        String all = audit(admin, "?size=100").andReturn().getResponse().getContentAsString();
        assertThat(all).doesNotContain("wrong-password").doesNotContain("AdminPassw0rd!");
        List<String> times = JsonPath.read(all, "$.content[*].createdAt");
        assertThat(times.stream().map(java.time.Instant::parse).toList()).isSortedAccordingTo(java.util.Comparator.reverseOrder());
    }

    @Test
    void reportsAndImportsAreAuditedEvenThoughTheyReadOrBatchData() throws Exception {
        String admin = newEnterpriseAdminToken("Audit B", uniqueSlug("aub"));
        createStore(admin, "Main", "MAIN");
        long category = postForId("/api/categories", admin, Map.of("name", "General"));
        postForId("/api/products", admin, Map.of("sku", "P-1", "name", "Product", "categoryId", category, "sellingPrice", 10.0, "costPrice", 4.0));

        String csv = "sale_ref,sold_at,store_code,sku,quantity\nR1,2025-03-03T08:00:00Z,MAIN,P-1,1\n";
        mvc.perform(multipart("/api/imports/sales").file(new MockMultipartFile("file", "audit.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)))
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk());
        mvc.perform(get("/api/reports/sales?format=CSV").header(HttpHeaders.AUTHORIZATION, bearer(admin))).andExpect(status().isOk());

        audit(admin, "?action=SALES_IMPORTED").andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].details").value(org.hamcrest.Matchers.containsString("file=audit.csv")))
                .andExpect(jsonPath("$.content[0].details").value(org.hamcrest.Matchers.containsString("salesCreated=1")));
        audit(admin, "?action=REPORT_EXPORTED").andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].details").value(org.hamcrest.Matchers.containsString("format=CSV")));
    }

    @Test
    void auditLogsAreVisibleOnlyToTheRightPeople() throws Exception {
        String slugA = uniqueSlug("auc");
        String adminA = newEnterpriseAdminToken("Audit C", slugA);
        String adminB = newEnterpriseAdminToken("Audit D", uniqueSlug("aud"));
        createStore(adminA, "Main", "MAIN");
        createUser(adminA, "manager@" + slugA + ".example.com", "STORE_MANAGER");
        createUser(adminA, "staff@" + slugA + ".example.com", "STAFF");
        createUser(adminA, "analyst@" + slugA + ".example.com", "BUSINESS_ANALYST");

        // Another enterprise sees none of it.
        audit(adminB, "?action=STORE_CREATED").andExpect(jsonPath("$.totalElements").value(0));
        audit(adminB, "?action=USER_CREATED").andExpect(jsonPath("$.totalElements").value(0));

        // Platform administrators see platform events only: enterprise management, never tenant activity.
        String platform = platformToken();
        audit(platform, "?action=ENTERPRISE_CREATED&size=100").andExpect(jsonPath("$.totalElements").isNumber());
        String created = audit(platform, "?action=ENTERPRISE_CREATED&size=100").andReturn().getResponse().getContentAsString();
        assertThat(((Number) JsonPath.read(created, "$.totalElements")).intValue()).isGreaterThanOrEqualTo(2);
        audit(platform, "?action=STORE_CREATED").andExpect(jsonPath("$.totalElements").value(0));
        audit(platform, "?action=USER_CREATED").andExpect(jsonPath("$.totalElements").value(0));

        for (String email : new String[] {"manager", "staff", "analyst"}) {
            String token = login(email + "@" + slugA + ".example.com", PASSWORD);
            mvc.perform(get("/api/audit-logs").header(HttpHeaders.AUTHORIZATION, bearer(token))).andExpect(status().isForbidden());
        }
        mvc.perform(get("/api/audit-logs")).andExpect(status().isUnauthorized());
    }

    @Test
    void reusingARefreshTokenIsRecordedAsASecurityEvent() throws Exception {
        String slug = uniqueSlug("aue");
        String admin = newEnterpriseAdminToken("Audit E", slug);
        String email = "admin@" + slug + ".example.com";
        String body = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", PASSWORD))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String stolen = JsonPath.read(body, "$.refreshToken");

        mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("refreshToken", stolen))))
                .andExpect(status().isOk());
        mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("refreshToken", stolen))))
                .andExpect(status().isUnauthorized());

        audit(admin, "?action=TOKEN_REUSE_DETECTED").andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].actorEmail").value(email));
    }

    @Test
    void theAuditTrailCannotBeChangedOrDeleted() throws Exception {
        String admin = newEnterpriseAdminToken("Audit F", uniqueSlug("auf"));
        createStore(admin, "Main", "MAIN");
        Long id = jdbc.queryForObject("SELECT MAX(id) FROM audit_logs", Long.class);
        assertThat(id).isNotNull();

        assertThatThrownBy(() -> jdbc.update("UPDATE audit_logs SET details = 'tampered' WHERE id = ?", id))
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM audit_logs WHERE id = ?", id))
                .hasMessageContaining("append-only");
    }
}
