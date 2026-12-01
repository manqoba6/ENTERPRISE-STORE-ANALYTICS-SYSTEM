package com.storeanalytics;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.JsonPath;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import com.storeanalytics.support.TestSupportConfig;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Base for integration tests. One PostgreSQL container is started once for the whole test run and shared by
 * every test class, so Spring can reuse a single application context. Requires Docker.
 * Each test creates its own enterprises with random names, so tests never interfere with each other.
 */
@SpringBootTest(properties = {
        "app.jwt.secret=integration-test-secret-0123456789-abcdefghijklmnop",
        "app.bootstrap.platform-admin.email=root@test.local",
        "app.bootstrap.platform-admin.password=RootPassw0rd!",
        "app.security.cors.allowed-origins=http://localhost:5173",
        // All tests call from the same address, so the per-IP limit is lifted; the per-email limit stays active.
        "app.security.login.max-failures-per-ip=100000"
})
@Import(TestSupportConfig.class)
@AutoConfigureMockMvc
public abstract class AbstractIntegrationTest {

    protected static final String PASSWORD = "AdminPassw0rd!";

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired protected MockMvc mvc;
    @Autowired protected ObjectMapper json;

    protected static String bearer(String token) {
        return "Bearer " + token;
    }

    protected static String uniqueSlug(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    protected String platformToken() throws Exception {
        return login("root@test.local", "RootPassw0rd!");
    }

    protected String login(String email, String password) throws Exception {
        String body = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", password))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.accessToken");
    }

    protected Map<String, Object> createBody(String name, String slug, String adminLocalPart) {
        return Map.of(
                "name", name,
                "email", "info@" + slug + ".example.com",
                "currencyCode", "ZAR",
                "admin", Map.of("fullName", name + " Admin", "email", adminLocalPart + "@" + slug + ".example.com", "password", PASSWORD));
    }

    /** Creates an enterprise whose administrator is admin@{slug}.example.com and returns the enterprise id. */
    protected long createEnterprise(String platformToken, String name, String slug) throws Exception {
        String body = mvc.perform(post("/api/enterprises").header(HttpHeaders.AUTHORIZATION, bearer(platformToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(createBody(name, slug, "admin"))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }

    /** Creates an enterprise and returns its administrator's access token. */
    protected String newEnterpriseAdminToken(String name, String slug) throws Exception {
        createEnterprise(platformToken(), name, slug);
        return login("admin@" + slug + ".example.com", PASSWORD);
    }

    protected long postForId(String url, String token, Object body) throws Exception {
        String response = mvc.perform(post(url).header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(response, "$.id")).longValue();
    }

    protected long createStore(String token, String name, String code) throws Exception {
        return postForId("/api/stores", token, Map.of("name", name, "storeCode", code));
    }

    protected long createUser(String token, String email, String role) throws Exception {
        return postForId("/api/users", token, Map.of("fullName", "Test " + role, "email", email, "password", PASSWORD, "role", role));
    }

    protected void assignUserToStore(String token, long storeId, long userId) throws Exception {
    mvc.perform(post("/api/stores/" + storeId + "/users")
                    .header(HttpHeaders.AUTHORIZATION, bearer(token))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsString(Map.of("userId", userId))))
            .andExpect(status().isCreated());
}
}
