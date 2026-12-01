package com.storeanalytics.forecast;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.storeanalytics.AbstractIntegrationTest;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;

/**
 * History used here: one sale per day for the last N days in store MAIN, selling (1 + weekday number) units of a
 * 100.00 product, with Monday = 1. So net revenue is 200 on Mondays, 300 on Tuesdays ... 800 on Sundays, every week.
 * A model that follows the weekly rhythm must therefore forecast exactly that.
 */
class ForecastTest extends AbstractIntegrationTest {

    private static final ZoneId ZONE = ZoneId.of("Africa/Johannesburg");

    @Autowired JdbcTemplate jdbc;

    // ---------- helpers ----------

    private static int unitsOn(LocalDate day) {
        return 1 + day.getDayOfWeek().getValue();
    }

    private static BigDecimal revenueOn(LocalDate day) {
        return BigDecimal.valueOf(100L * unitsOn(day)).setScale(2);
    }

    private void importHistory(String admin, int days) throws Exception {
        LocalDate today = LocalDate.now(ZONE);
        StringBuilder csv = new StringBuilder("sale_ref,sold_at,store_code,sku,quantity,unit_price,unit_cost,payment_method\n");
        for (int i = 1; i <= days; i++) {
            LocalDate day = today.minusDays(i);
            csv.append("D").append(i).append(',').append(day).append("T12:00:00Z,MAIN,P-1,").append(unitsOn(day)).append(",,,CASH\n");
        }
        MockMultipartFile file = new MockMultipartFile("file", "history.csv", "text/csv", csv.toString().getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart("/api/imports/sales").file(file).param("affectStock", "false")
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.salesCreated").value(days));
    }

    private long setUp(String admin, int historyDays) throws Exception {
        long store = createStore(admin, "Main", "MAIN");
        long category = postForId("/api/categories", admin, Map.of("name", "General"));
        postForId("/api/products", admin, Map.of("sku", "P-1", "name", "Product", "categoryId", category,
                "sellingPrice", 100.0, "costPrice", 60.0));
        if (historyDays > 0) {
            importHistory(admin, historyDays);
        }
        return store;
    }

    private ResultActions generate(String token, Object body) throws Exception {
        return mvc.perform(post("/api/forecasts/generate").header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private ResultActions ok(String token, String url) throws Exception {
        return mvc.perform(get(url).header(HttpHeaders.AUTHORIZATION, bearer(token))).andExpect(status().isOk());
    }

    private void assign(String admin, long storeId, long userId) throws Exception {
        mvc.perform(post("/api/stores/" + storeId + "/users").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("userId", userId))))
                .andExpect(status().isCreated());
    }

    // ---------- generating ----------

    @Test
    void forecastFollowsTheWeeklyRhythmAndIsStoredWithItsTrainingPeriod() throws Exception {
        String admin = newEnterpriseAdminToken("Forecast A", uniqueSlug("fca"));
        long store = setUp(admin, 70);
        LocalDate today = LocalDate.now(ZONE);

        String body = generate(admin, Map.of("storeId", store, "horizonDays", 7))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.storeId").value(store))
                .andExpect(jsonPath("$.modelName").value("WEEKDAY_AVERAGE_8W"))
                .andExpect(jsonPath("$.historyDays").value(70))
                .andExpect(jsonPath("$.trainingStartDate").value(today.minusDays(70).toString()))
                .andExpect(jsonPath("$.trainingEndDate").value(today.minusDays(1).toString()))
                .andExpect(jsonPath("$.backtestMapePercent").value(0.0))        // a perfect weekly pattern is forecast perfectly
                .andExpect(jsonPath("$.intervalConfidencePercent").value(80))
                .andExpect(jsonPath("$.forecasts.length()").value(7))
                .andExpect(jsonPath("$.forecasts[0].forecastDate").value(today.toString()))   // the forecast starts today
                .andExpect(jsonPath("$.forecasts[0].storeCode").value("MAIN"))
                .andReturn().getResponse().getContentAsString();

        List<Double> predicted = JsonPath.read(body, "$.forecasts[*].predictedRevenue");
        List<Double> lower = JsonPath.read(body, "$.forecasts[*].lowerBound");
        List<Double> upper = JsonPath.read(body, "$.forecasts[*].upperBound");
        for (int h = 0; h < 7; h++) {
            double expected = revenueOn(today.plusDays(h)).doubleValue();
            assertThat(predicted.get(h)).isEqualTo(expected);
            assertThat(lower.get(h)).isEqualTo(expected);     // no past error, so no uncertainty band
            assertThat(upper.get(h)).isEqualTo(expected);
        }
    }

    @Test
    void latestForecastWinsPerDateWhileOlderOnesAreKept() throws Exception {
        String admin = newEnterpriseAdminToken("Forecast B", uniqueSlug("fcb"));
        long store = setUp(admin, 70);
        LocalDate today = LocalDate.now(ZONE);

        generate(admin, Map.of("storeId", store, "horizonDays", 7)).andExpect(status().isCreated());
        String first = ok(admin, "/api/forecasts?storeId=" + store).andExpect(jsonPath("$.length()").value(7))
                .andReturn().getResponse().getContentAsString();

        generate(admin, Map.of("storeId", store)).andExpect(status().isCreated())            // default horizon: 14 days
                .andExpect(jsonPath("$.forecasts.length()").value(14));
        String second = ok(admin, "/api/forecasts?storeId=" + store).andExpect(jsonPath("$.length()").value(14))
                .andReturn().getResponse().getContentAsString();

        // The first date now comes from the newer run, and nothing was deleted.
        Instant firstRun = Instant.parse(JsonPath.read(first, "$[0].generatedAt"));
        Instant secondRun = Instant.parse(JsonPath.read(second, "$[0].generatedAt"));
        assertThat(secondRun).isAfter(firstRun);
        Integer stored = jdbc.queryForObject("SELECT COUNT(*) FROM sales_forecasts WHERE store_id = ?", Integer.class, store);
        assertThat(stored).isEqualTo(21);

        ok(admin, "/api/forecasts?storeId=" + store + "&from=" + today.plusDays(2) + "&to=" + today.plusDays(3))
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].forecastDate").value(today.plusDays(2).toString()));
        ok(admin, "/api/forecasts?storeId=" + store + "&from=" + today.plusDays(60) + "&to=" + today.plusDays(61))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/forecasts?from=2026-02-01&to=2026-01-01").header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void aForecastNeedsEightWeeksOfHistoryAndAValidRequest() throws Exception {
        String admin = newEnterpriseAdminToken("Forecast C", uniqueSlug("fcc"));
        long emptyStore = setUp(admin, 0);
        generate(admin, Map.of("storeId", emptyStore)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("no sales")));

        String admin2 = newEnterpriseAdminToken("Forecast D", uniqueSlug("fcd"));
        long shortStore = setUp(admin2, 20);
        generate(admin2, Map.of("storeId", shortStore)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("Not enough history")));

        generate(admin, Map.of("storeId", emptyStore, "horizonDays", 0)).andExpect(status().isBadRequest());
        generate(admin, Map.of("storeId", emptyStore, "horizonDays", 31)).andExpect(status().isBadRequest());
        generate(admin, Map.of("storeId", 999999L)).andExpect(status().isNotFound());
        generate(admin, Map.of("horizonDays", 7)).andExpect(status().isBadRequest());
    }

    // ---------- accuracy ----------

    @Test
    void accuracyComparesPastForecastsWithWhatReallySold() throws Exception {
        String admin = newEnterpriseAdminToken("Forecast E", uniqueSlug("fce"));
        long store = setUp(admin, 70);
        LocalDate today = LocalDate.now(ZONE);
        LocalDate yesterday = today.minusDays(1);
        LocalDate dayBefore = today.minusDays(2);
        Long enterpriseId = jdbc.queryForObject("SELECT enterprise_id FROM stores WHERE id = ?", Long.class, store);

        // Two past forecasts are planted: one 10% too high with the real figure inside its band, one 20% too low
        // with the real figure outside its band.
        BigDecimal actualY = revenueOn(yesterday);
        BigDecimal actualD = revenueOn(dayBefore);
        plant(enterpriseId, store, yesterday, actualY.multiply(new BigDecimal("1.1")), actualY.multiply(new BigDecimal("0.5")), actualY.multiply(new BigDecimal("1.5")));
        plant(enterpriseId, store, dayBefore, actualD.multiply(new BigDecimal("0.8")), actualD.multiply(new BigDecimal("0.7")), actualD.multiply(new BigDecimal("0.9")));

        ok(admin, "/api/forecasts/accuracy?storeId=" + store + "&days=7")
                .andExpect(jsonPath("$.daysCompared").value(2))
                .andExpect(jsonPath("$.mapePercent").value(15.0))                 // (20% + 10%) / 2
                .andExpect(jsonPath("$.withinRangePercent").value(50.0))
                .andExpect(jsonPath("$.points[0].date").value(dayBefore.toString()))
                .andExpect(jsonPath("$.points[0].actual").value(actualD.doubleValue()))
                .andExpect(jsonPath("$.points[0].absolutePercentError").value(20.0))
                .andExpect(jsonPath("$.points[0].withinRange").value(false))
                .andExpect(jsonPath("$.points[1].date").value(yesterday.toString()))
                .andExpect(jsonPath("$.points[1].absolutePercentError").value(10.0))
                .andExpect(jsonPath("$.points[1].withinRange").value(true));

        mvc.perform(get("/api/forecasts/accuracy?storeId=" + store + "&days=0").header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/forecasts/accuracy").header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isBadRequest());
    }

    private void plant(Long enterpriseId, long storeId, LocalDate date, BigDecimal predicted, BigDecimal lower, BigDecimal upper) {
        jdbc.update("INSERT INTO sales_forecasts (enterprise_id, store_id, forecast_date, predicted_revenue, lower_bound, upper_bound, model_name) "
                + "VALUES (?, ?, ?, ?, ?, ?, 'TEST')", enterpriseId, storeId, date, predicted, lower, upper);
    }

    // ---------- permissions and isolation ----------

    @Test
    void rolesAndStoreAssignmentsControlForecasts() throws Exception {
        String slug = uniqueSlug("fcf");
        String admin = newEnterpriseAdminToken("Forecast F", slug);
        long store = setUp(admin, 70);
        long otherStore = createStore(admin, "Other", "OTHER");

        long managerId = createUser(admin, "manager@" + slug + ".example.com", "STORE_MANAGER");
        long analystId = createUser(admin, "analyst@" + slug + ".example.com", "BUSINESS_ANALYST");
        createUser(admin, "analyst2@" + slug + ".example.com", "BUSINESS_ANALYST");
        createUser(admin, "staff@" + slug + ".example.com", "STAFF");
        assign(admin, store, managerId);
        assign(admin, store, analystId);
        String manager = login("manager@" + slug + ".example.com", PASSWORD);
        String analyst = login("analyst@" + slug + ".example.com", PASSWORD);
        String unassignedAnalyst = login("analyst2@" + slug + ".example.com", PASSWORD);
        String staff = login("staff@" + slug + ".example.com", PASSWORD);

        // Analysts may generate for their stores; managers may only read.
        generate(analyst, Map.of("storeId", store, "horizonDays", 7)).andExpect(status().isCreated());
        generate(manager, Map.of("storeId", store)).andExpect(status().isForbidden());
        generate(unassignedAnalyst, Map.of("storeId", store)).andExpect(status().isNotFound());
        generate(staff, Map.of("storeId", store)).andExpect(status().isForbidden());

        ok(manager, "/api/forecasts?storeId=" + store).andExpect(jsonPath("$.length()").value(7));
        ok(manager, "/api/forecasts").andExpect(jsonPath("$.length()").value(7));
        mvc.perform(get("/api/forecasts?storeId=" + otherStore).header(HttpHeaders.AUTHORIZATION, bearer(manager)))
                .andExpect(status().isNotFound());
        ok(unassignedAnalyst, "/api/forecasts").andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/forecasts").header(HttpHeaders.AUTHORIZATION, bearer(staff))).andExpect(status().isForbidden());
        mvc.perform(get("/api/forecasts").header(HttpHeaders.AUTHORIZATION, bearer(platformToken()))).andExpect(status().isForbidden());
        mvc.perform(get("/api/forecasts")).andExpect(status().isUnauthorized());
    }

    @Test
    void otherEnterprisesCannotGenerateOrReadForecasts() throws Exception {
        String adminA = newEnterpriseAdminToken("Forecast G", uniqueSlug("fcg"));
        String adminB = newEnterpriseAdminToken("Forecast H", uniqueSlug("fch"));
        long storeA = setUp(adminA, 70);
        generate(adminA, Map.of("storeId", storeA, "horizonDays", 3)).andExpect(status().isCreated());

        generate(adminB, Map.of("storeId", storeA)).andExpect(status().isNotFound());
        ok(adminB, "/api/forecasts").andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/forecasts?storeId=" + storeA).header(HttpHeaders.AUTHORIZATION, bearer(adminB)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/forecasts/accuracy?storeId=" + storeA).header(HttpHeaders.AUTHORIZATION, bearer(adminB)))
                .andExpect(status().isNotFound());
    }
}
