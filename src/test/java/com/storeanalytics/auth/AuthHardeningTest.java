package com.storeanalytics.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.storeanalytics.AbstractIntegrationTest;
import com.storeanalytics.support.TestSupportConfig.CapturingNotifier;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

class AuthHardeningTest extends AbstractIntegrationTest {

    private static final String NEW_PASSWORD = "NewPassw0rd!!";

    @Autowired CapturingNotifier notifier;

    // ---------- helpers ----------

    private record Session(String accessToken, String refreshToken) {
    }

    private ResultActions rawLogin(String email, String password) throws Exception {
        return mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", email, "password", password))));
    }

    private Session session(String email, String password) throws Exception {
        return readSession(rawLogin(email, password).andExpect(status().isOk()));
    }

    private Session readSession(ResultActions result) throws Exception {
        String body = result.andReturn().getResponse().getContentAsString();
        return new Session(JsonPath.read(body, "$.accessToken"), JsonPath.read(body, "$.refreshToken"));
    }

    private ResultActions refresh(String refreshToken) throws Exception {
        return mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("refreshToken", refreshToken))));
    }

    private ResultActions logout(String refreshToken) throws Exception {
        return mvc.perform(post("/api/auth/logout").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("refreshToken", refreshToken))));
    }

    private ResultActions me(String accessToken) throws Exception {
        return mvc.perform(get("/api/auth/me").header(HttpHeaders.AUTHORIZATION, bearer(accessToken)));
    }

    private ResultActions forgot(String email) throws Exception {
        return mvc.perform(post("/api/auth/forgot-password").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", email))));
    }

    private ResultActions reset(String token, String newPassword) throws Exception {
        return mvc.perform(post("/api/auth/reset-password").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("token", token, "newPassword", newPassword))));
    }

    private ResultActions changePassword(String accessToken, String current, String next) throws Exception {
        return mvc.perform(post("/api/auth/change-password").header(HttpHeaders.AUTHORIZATION, bearer(accessToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("currentPassword", current, "newPassword", next))));
    }

    /** Creates an enterprise and a staff user; returns the staff user's email. The admin is admin@{slug}.example.com. */
    private String staffUser(String slug, String adminToken, String name) throws Exception {
        String email = name + "@" + slug + ".example.com";
        createUser(adminToken, email, "STAFF");
        return email;
    }

    // ---------- refresh tokens ----------

    @Test
    void refreshTokensAreSingleUseAndReusingOneEndsAllSessions() throws Exception {
        String slug = uniqueSlug("aha");
        newEnterpriseAdminToken("Auth A", slug);
        String email = "admin@" + slug + ".example.com";

        Session first = session(email, PASSWORD);
        Session second = readSession(refresh(first.refreshToken()).andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer")));
        assertThat(second.refreshToken()).isNotEqualTo(first.refreshToken());
        me(second.accessToken()).andExpect(status().isOk());

        // The first token was already used: presenting it again is treated as theft and kills the new one too.
        refresh(first.refreshToken()).andExpect(status().isUnauthorized());
        refresh(second.refreshToken()).andExpect(status().isUnauthorized());

        refresh("not-a-real-token").andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
    }

    @Test
    void logoutEndsTheSessionAndIsHarmlessToRepeat() throws Exception {
        String slug = uniqueSlug("ahb");
        newEnterpriseAdminToken("Auth B", slug);
        Session s = session("admin@" + slug + ".example.com", PASSWORD);

        logout(s.refreshToken()).andExpect(status().isNoContent());
        refresh(s.refreshToken()).andExpect(status().isUnauthorized());
        logout(s.refreshToken()).andExpect(status().isNoContent());     // again: still fine
        logout("garbage").andExpect(status().isNoContent());            // unknown token: nothing to reveal
    }

    // ---------- passwords ----------

    @Test
    void changingYourPasswordEndsEverySession() throws Exception {
        String slug = uniqueSlug("ahc");
        newEnterpriseAdminToken("Auth C", slug);
        String email = "admin@" + slug + ".example.com";
        Session s = session(email, PASSWORD);
        Session other = session(email, PASSWORD);     // a second device

        changePassword(s.accessToken(), "wrong-current", NEW_PASSWORD).andExpect(status().isBadRequest());
        changePassword(s.accessToken(), PASSWORD, PASSWORD).andExpect(status().isBadRequest());     // must differ
        changePassword(s.accessToken(), PASSWORD, "short").andExpect(status().isBadRequest());
        mvc.perform(post("/api/auth/change-password").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("currentPassword", PASSWORD, "newPassword", NEW_PASSWORD))))
                .andExpect(status().isUnauthorized());                                              // needs a signed-in user

        changePassword(s.accessToken(), PASSWORD, NEW_PASSWORD).andExpect(status().isNoContent());

        // Both devices are signed out at once: access tokens and refresh tokens alike.
        me(s.accessToken()).andExpect(status().isUnauthorized());
        me(other.accessToken()).andExpect(status().isUnauthorized());
        refresh(s.refreshToken()).andExpect(status().isUnauthorized());
        refresh(other.refreshToken()).andExpect(status().isUnauthorized());

        rawLogin(email, PASSWORD).andExpect(status().isUnauthorized());
        Session fresh = session(email, NEW_PASSWORD);
        me(fresh.accessToken()).andExpect(status().isOk());
    }

    @Test
    void anAdministratorResettingOrDeactivatingAUserEndsThatUsersSessions() throws Exception {
        String slug = uniqueSlug("ahd");
        String admin = newEnterpriseAdminToken("Auth D", slug);
        String reset = staffUser(slug, admin, "reset");
        String deactivated = staffUser(slug, admin, "deactivated");

        Session resetSession = session(reset, PASSWORD);
        Session deactivatedSession = session(deactivated, PASSWORD);
        long resetId = JsonPath.<Number>read(me(resetSession.accessToken()).andReturn().getResponse().getContentAsString(), "$.user.id").longValue();
        long deactivatedId = JsonPath.<Number>read(me(deactivatedSession.accessToken()).andReturn().getResponse().getContentAsString(), "$.user.id").longValue();

        mvc.perform(post("/api/users/" + resetId + "/reset-password").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("newPassword", NEW_PASSWORD))))
                .andExpect(status().isNoContent());
        me(resetSession.accessToken()).andExpect(status().isUnauthorized());
        refresh(resetSession.refreshToken()).andExpect(status().isUnauthorized());
        session(reset, NEW_PASSWORD);

        mvc.perform(put("/api/users/" + deactivatedId).header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("fullName", "Gone", "role", "STAFF", "active", false))))
                .andExpect(status().isOk());
        me(deactivatedSession.accessToken()).andExpect(status().isUnauthorized());
        refresh(deactivatedSession.refreshToken()).andExpect(status().isUnauthorized());
        rawLogin(deactivated, PASSWORD).andExpect(status().isUnauthorized());
    }

    // ---------- forgotten password ----------

    @Test
    void forgottenPasswordFlowWorksOnceAndLeaksNothingAboutAccounts() throws Exception {
        String slug = uniqueSlug("ahe");
        String admin = newEnterpriseAdminToken("Auth E", slug);
        String email = staffUser(slug, admin, "forgetful");
        Session oldSession = session(email, PASSWORD);

        // Unknown and known addresses get the same answer; only the known one is sent a token.
        String unknown = "nobody-" + slug + "@example.com";
        forgot(unknown).andExpect(status().isAccepted());
        assertThat(notifier.tokenFor(unknown)).isNull();
        forgot(email).andExpect(status().isAccepted());
        String first = notifier.tokenFor(email);
        assertThat(first).isNotBlank();

        // A newer request replaces the older link.
        forgot(email).andExpect(status().isAccepted());
        String second = notifier.tokenFor(email);
        assertThat(second).isNotEqualTo(first);
        reset(first, NEW_PASSWORD).andExpect(status().isBadRequest());

        reset("not-a-token", NEW_PASSWORD).andExpect(status().isBadRequest());
        reset(second, "short").andExpect(status().isBadRequest());
        reset(second, NEW_PASSWORD).andExpect(status().isNoContent());
        reset(second, "AnotherPassw0rd!").andExpect(status().isBadRequest());           // single use

        rawLogin(email, PASSWORD).andExpect(status().isUnauthorized());
        session(email, NEW_PASSWORD);
        me(oldSession.accessToken()).andExpect(status().isUnauthorized());              // earlier sessions ended
        refresh(oldSession.refreshToken()).andExpect(status().isUnauthorized());
    }

    @Test
    void deactivatedUsersGetNoResetLink() throws Exception {
        String slug = uniqueSlug("ahf");
        String admin = newEnterpriseAdminToken("Auth F", slug);
        String email = staffUser(slug, admin, "inactive");
        Session s = session(email, PASSWORD);
        long id = JsonPath.<Number>read(me(s.accessToken()).andReturn().getResponse().getContentAsString(), "$.user.id").longValue();
        mvc.perform(put("/api/users/" + id).header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("fullName", "Off", "role", "STAFF", "active", false))))
                .andExpect(status().isOk());

        forgot(email).andExpect(status().isAccepted());
        assertThat(notifier.tokenFor(email)).isNull();
    }

    // ---------- rate limiting ----------

    @Test
    void repeatedFailedLoginsAreBlockedForKnownAndUnknownEmailsAlike() throws Exception {
        String slug = uniqueSlug("ahg");
        String admin = newEnterpriseAdminToken("Auth G", slug);
        String known = staffUser(slug, admin, "guessed");
        String unknown = "ghost-" + slug + "@example.com";

        for (int i = 0; i < 5; i++) {
            rawLogin(known, "wrong-password-" + i).andExpect(status().isUnauthorized());
            rawLogin(unknown, "wrong-password-" + i).andExpect(status().isUnauthorized());
        }
        // The sixth attempt is refused even with the right password, and an unknown address is refused identically.
        rawLogin(known, PASSWORD).andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
        rawLogin(unknown, "anything").andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));

        // Other accounts are unaffected.
        session("admin@" + slug + ".example.com", PASSWORD);
    }

    @Test
    void aSuccessfulLoginClearsTheFailureCount() throws Exception {
        String slug = uniqueSlug("ahh");
        String admin = newEnterpriseAdminToken("Auth H", slug);
        String email = staffUser(slug, admin, "careful");

        for (int i = 0; i < 4; i++) {
            rawLogin(email, "wrong-" + i).andExpect(status().isUnauthorized());
        }
        session(email, PASSWORD);
        for (int i = 0; i < 4; i++) {
            rawLogin(email, "wrong-again-" + i).andExpect(status().isUnauthorized());      // not blocked: the count restarted
        }
        session(email, PASSWORD);
    }

    @Test
    void passwordResetRequestsAreRateLimitedToo() throws Exception {
        String email = "flood-" + uniqueSlug("ahi") + "@example.com";
        for (int i = 0; i < 5; i++) {
            forgot(email).andExpect(status().isAccepted());
        }
        forgot(email).andExpect(status().isTooManyRequests()).andExpect(header().exists(HttpHeaders.RETRY_AFTER));
    }

    // ---------- CORS ----------

    @Test
    void onlyConfiguredBrowserOriginsMayCallTheApi() throws Exception {
        String allowed = "http://localhost:5173";

        mvc.perform(options("/api/auth/login").header(HttpHeaders.ORIGIN, allowed)
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization,content-type"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, allowed));

        mvc.perform(options("/api/auth/login").header(HttpHeaders.ORIGIN, "https://evil.example.com")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
                .andExpect(status().isForbidden());

        // A real call from the allowed origin exposes the headers a download or rate-limit handler needs.
        rawLoginFrom(allowed, "nobody@example.com", "wrong-password")
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, allowed));
        rawLoginFrom("https://evil.example.com", "nobody@example.com", "wrong-password").andExpect(status().isForbidden());
    }

    private ResultActions rawLoginFrom(String origin, String email, String password) throws Exception {
        return mvc.perform(post("/api/auth/login").header(HttpHeaders.ORIGIN, origin).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", email, "password", password))));
    }
}
