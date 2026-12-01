package com.storeanalytics.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.storeanalytics.AbstractIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Uses a small fixed data set (imported with explicit 2025 dates) so every expected number can be checked by hand.
 * Prices: P-1 sells at 100.00 (cost 60.00), P-2 at 50.00 (cost 20.00). Tax is 15% on top. Business time zone: Johannesburg (UTC+2).
 *
 *   S1  2025-03-03  MAIN  2 x P-1 + 1 x P-2      net 250.00   cost 140.00
 *   S2  2025-03-04  MAIN  1 x P-1                net 100.00   cost  60.00
 *   S3  2025-03-10  MAIN  4 x P-2                net 200.00   cost  80.00
 *   S4  2025-04-01  MAIN  1 x P-1                net 100.00   cost  60.00
 *   S5  2025-03-05  SEC   2 x P-2 at 40.00       net  80.00   cost  40.00
 */
class AnalyticsTest extends AbstractIntegrationTest {

    private static final String MARCH = "from=2025-03-01T00:00:00Z&to=2025-04-01T00:00:00Z";

    private static final String CSV = "sale_ref,sold_at,store_code,sku,quantity,unit_price,unit_cost,payment_method\n"
            + "S1,2025-03-03T08:00:00Z,MAIN,P-1,2,,,CASH\n"
            + "S1,2025-03-03T08:00:00Z,MAIN,P-2,1,,,CASH\n"
            + "S2,2025-03-04T09:00:00Z,MAIN,P-1,1,,,CARD\n"
            + "S3,2025-03-10T10:00:00Z,MAIN,P-2,4,,,CASH\n"
            + "S4,2025-04-01T10:00:00Z,MAIN,P-1,1,,,EFT\n"
            + "S5,2025-03-05T10:00:00Z,SEC,P-2,2,40.00,,CASH\n";

    private record Seed(long main, long sec, long third, long p1, long p2) {
    }

    // ---------- helpers ----------

    private long createProduct(String admin, String sku, double price, double cost) throws Exception {
        long category = postForId("/api/categories", admin, Map.of("name", "Cat " + sku));
        return postForId("/api/products", admin,
                Map.of("sku", sku, "name", "Product " + sku, "categoryId", category, "sellingPrice", price, "costPrice", cost));
    }

    private Seed seed(String admin) throws Exception {
        long main = createStore(admin, "Main", "MAIN");
        long sec = createStore(admin, "Second", "SEC");
        long third = createStore(admin, "Third", "THIRD");
        long p1 = createProduct(admin, "P-1", 100.00, 60.00);
        long p2 = createProduct(admin, "P-2", 50.00, 20.00);

        MockMultipartFile file = new MockMultipartFile("file", "seed.csv", "text/csv", CSV.getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart("/api/imports/sales").file(file).param("affectStock", "false")
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.salesCreated").value(5));
        return new Seed(main, sec, third, p1, p2);
    }

    private ResultActions ok(String token, String url) throws Exception {
        return mvc.perform(get(url).header(HttpHeaders.AUTHORIZATION, bearer(token))).andExpect(status().isOk());
    }

    private void restock(String token, long storeId, long productId, int quantity) throws Exception {
        mvc.perform(post("/api/inventory/adjustments").header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("storeId", storeId, "productId", productId,
                                "movementType", "RESTOCK", "quantityDelta", quantity))))
                .andExpect(status().isCreated());
    }

    private void assign(String admin, long storeId, long userId) throws Exception {
        mvc.perform(post("/api/stores/" + storeId + "/users").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("userId", userId))))
                .andExpect(status().isCreated());
    }

    // ---------- summary ----------

    @Test
    void summaryReportsNetAndGrossRevenueTaxProfitAndAverages() throws Exception {
        String admin = newEnterpriseAdminToken("Analytics A", uniqueSlug("ana"));
        Seed seed = seed(admin);

        // March: S1 + S2 + S3 + S5 -> 4 sales, 10 units. Net 630.00, tax 94.50, gross 724.50. Cost 320.00, profit 310.00.
        ok(admin, "/api/analytics/summary?" + MARCH)
                .andExpect(jsonPath("$.currencyCode").value("ZAR"))
                .andExpect(jsonPath("$.period.timeZone").value("Africa/Johannesburg"))
                .andExpect(jsonPath("$.current.salesCount").value(4))
                .andExpect(jsonPath("$.current.unitsSold").value(10))
                .andExpect(jsonPath("$.current.netRevenue").value(630.0))
                .andExpect(jsonPath("$.current.taxCollected").value(94.5))
                .andExpect(jsonPath("$.current.grossRevenue").value(724.5))
                .andExpect(jsonPath("$.current.discountTotal").value(0.0))
                .andExpect(jsonPath("$.current.costOfGoodsSold").value(320.0))
                .andExpect(jsonPath("$.current.grossProfit").value(310.0))
                .andExpect(jsonPath("$.current.grossMarginPercent").value(49.21))
                .andExpect(jsonPath("$.current.averageNetTransactionValue").value(157.5))
                .andExpect(jsonPath("$.current.averageGrossTransactionValue").value(181.13))
                .andExpect(jsonPath("$.previous.salesCount").value(0))
                .andExpect(jsonPath("$.netRevenueChangePercent").doesNotExist());   // nothing to compare with

        // April: only S4 (net 100). The previous 30 days hold S1, S2, S3 and S5 (net 630): a fall of 84.13%.
        ok(admin, "/api/analytics/summary?from=2025-04-01T00:00:00Z&to=2025-05-01T00:00:00Z")
                .andExpect(jsonPath("$.current.netRevenue").value(100.0))
                .andExpect(jsonPath("$.previous.netRevenue").value(630.0))
                .andExpect(jsonPath("$.netRevenueChangePercent").value(-84.13))
                .andExpect(jsonPath("$.grossRevenueChangePercent").value(-84.13));

        // A single store: SEC only has S5 (net 80.00, tax 12.00, gross 92.00, cost 40.00).
        ok(admin, "/api/analytics/summary?" + MARCH + "&storeId=" + seed.sec)
                .andExpect(jsonPath("$.storeId").value(seed.sec))
                .andExpect(jsonPath("$.current.netRevenue").value(80.0))
                .andExpect(jsonPath("$.current.grossRevenue").value(92.0))
                .andExpect(jsonPath("$.current.grossProfit").value(40.0));
        ok(admin, "/api/analytics/summary?" + MARCH + "&storeId=" + seed.third)
                .andExpect(jsonPath("$.current.salesCount").value(0));
    }

    @Test
    void discountsReduceNetRevenueButVoidedSalesAreExcluded() throws Exception {
        String admin = newEnterpriseAdminToken("Analytics B", uniqueSlug("anb"));
        long store = createStore(admin, "Main", "MAIN");
        long p1 = createProduct(admin, "P-1", 100.00, 60.00);
        long p2 = createProduct(admin, "P-2", 50.00, 20.00);
        restock(admin, store, p1, 10);
        restock(admin, store, p2, 10);

        // Subtotal 250.00, discount 10.00 -> net 240.00, tax 36.00, gross 276.00, cost 140.00, profit 100.00.
        String sale = mvc.perform(post("/api/sales").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("storeId", store, "paymentMethod", "CASH", "discountAmount", 10.00,
                                "items", List.of(Map.of("productId", p1, "quantity", 2), Map.of("productId", p2, "quantity", 1))))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long saleId = ((Number) JsonPath.read(sale, "$.id")).longValue();

        String window = "from=" + Instant.now().minus(1, ChronoUnit.DAYS) + "&to=" + Instant.now().plus(1, ChronoUnit.DAYS);
        ok(admin, "/api/analytics/summary?" + window)
                .andExpect(jsonPath("$.current.salesCount").value(1))
                .andExpect(jsonPath("$.current.discountTotal").value(10.0))
                .andExpect(jsonPath("$.current.netRevenue").value(240.0))
                .andExpect(jsonPath("$.current.taxCollected").value(36.0))
                .andExpect(jsonPath("$.current.grossRevenue").value(276.0))
                .andExpect(jsonPath("$.current.grossProfit").value(100.0))
                .andExpect(jsonPath("$.current.grossMarginPercent").value(41.67));

        mvc.perform(post("/api/sales/" + saleId + "/void").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("reason", "test"))))
                .andExpect(status().isOk());
        ok(admin, "/api/analytics/summary?" + window)
                .andExpect(jsonPath("$.current.salesCount").value(0))
                .andExpect(jsonPath("$.current.netRevenue").value(0.0))
                .andExpect(jsonPath("$.current.grossMarginPercent").doesNotExist())
                .andExpect(jsonPath("$.current.averageNetTransactionValue").doesNotExist());
    }

    // ---------- trends ----------

    @Test
    void trendsGroupSalesByLocalDayWeekAndMonthWithoutGaps() throws Exception {
        String admin = newEnterpriseAdminToken("Analytics C", uniqueSlug("anc"));
        seed(admin);

        // Days: 1 to 12 March (the last bucket is the local date of the final instant, 12 March 01:59 Johannesburg time).
        String days = ok(admin, "/api/analytics/trends?from=2025-03-01T00:00:00Z&to=2025-03-12T00:00:00Z")
                .andExpect(jsonPath("$.granularity").value("DAY"))
                .andExpect(jsonPath("$.points.length()").value(12))
                .andExpect(jsonPath("$.points[0].periodStart").value("2025-03-01"))
                .andExpect(jsonPath("$.points[0].netRevenue").value(0.0))              // no sales: zero, not missing
                .andExpect(jsonPath("$.points[2].periodStart").value("2025-03-03"))
                .andExpect(jsonPath("$.points[2].salesCount").value(1))
                .andExpect(jsonPath("$.points[2].unitsSold").value(3))
                .andExpect(jsonPath("$.points[2].netRevenue").value(250.0))
                .andExpect(jsonPath("$.points[2].grossRevenue").value(287.5))
                .andExpect(jsonPath("$.points[2].grossProfit").value(110.0))
                .andExpect(jsonPath("$.points[3].netRevenue").value(100.0))
                .andExpect(jsonPath("$.points[4].netRevenue").value(80.0))              // S5 in the other store
                .andExpect(jsonPath("$.points[9].netRevenue").value(200.0))
                .andReturn().getResponse().getContentAsString();
        assertThat(days).contains("\"periodStart\":\"2025-03-12\"");

        // Weeks start on Monday: week of 3 March holds S1, S2 and S5 (net 430); week of 10 March holds S3.
        String weeks = ok(admin, "/api/analytics/trends?from=2025-03-01T00:00:00Z&to=2025-04-08T00:00:00Z&granularity=WEEK")
                .andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<Double>>read(weeks, "$.points[?(@.periodStart == '2025-03-03')].netRevenue")).containsExactly(430.0);
        assertThat(JsonPath.<List<Double>>read(weeks, "$.points[?(@.periodStart == '2025-03-10')].netRevenue")).containsExactly(200.0);
        assertThat(JsonPath.<List<Double>>read(weeks, "$.points[?(@.periodStart == '2025-03-31')].netRevenue")).containsExactly(100.0);
        assertThat(JsonPath.<List<Double>>read(weeks, "$.points[?(@.periodStart == '2025-03-17')].netRevenue")).containsExactly(0.0);

        String months = ok(admin, "/api/analytics/trends?from=2025-03-01T00:00:00Z&to=2025-05-01T00:00:00Z&granularity=MONTH")
                .andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<Double>>read(months, "$.points[?(@.periodStart == '2025-03-01')].netRevenue")).containsExactly(630.0);
        assertThat(JsonPath.<List<Double>>read(months, "$.points[?(@.periodStart == '2025-04-01')].netRevenue")).containsExactly(100.0);
    }

    @Test
    void invalidRangesAndOversizedTrendsAreRejected() throws Exception {
        String admin = newEnterpriseAdminToken("Analytics D", uniqueSlug("and"));

        mvc.perform(get("/api/analytics/summary?from=2025-04-01T00:00:00Z&to=2025-03-01T00:00:00Z")
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/analytics/summary?from=2015-01-01T00:00:00Z&to=2025-01-01T00:00:00Z")
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isBadRequest());                                    // longer than five years
        mvc.perform(get("/api/analytics/trends?from=2020-01-01T00:00:00Z&to=2025-01-01T00:00:00Z&granularity=DAY")
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isBadRequest());                                    // too many daily buckets
        mvc.perform(get("/api/analytics/trends?granularity=HOURLY").header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isBadRequest());
        ok(admin, "/api/analytics/trends?from=2020-01-01T00:00:00Z&to=2025-01-01T00:00:00Z&granularity=MONTH");   // fine by month
    }

    // ---------- stores, products, categories ----------

    @Test
    void storeComparisonListsEveryVisibleStoreBestFirst() throws Exception {
        String admin = newEnterpriseAdminToken("Analytics E", uniqueSlug("ane"));
        seed(admin);

        ok(admin, "/api/analytics/stores?" + MARCH)
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].storeCode").value("MAIN"))
                .andExpect(jsonPath("$[0].salesCount").value(3))
                .andExpect(jsonPath("$[0].unitsSold").value(8))
                .andExpect(jsonPath("$[0].netRevenue").value(550.0))
                .andExpect(jsonPath("$[0].grossRevenue").value(632.5))
                .andExpect(jsonPath("$[0].grossProfit").value(270.0))
                .andExpect(jsonPath("$[0].grossMarginPercent").value(49.09))
                .andExpect(jsonPath("$[1].storeCode").value("SEC"))
                .andExpect(jsonPath("$[1].netRevenue").value(80.0))
                .andExpect(jsonPath("$[1].grossMarginPercent").value(50.0))
                .andExpect(jsonPath("$[1].averageNetTransactionValue").value(80.0))
                .andExpect(jsonPath("$[2].storeCode").value("THIRD"))                  // no sales: still listed
                .andExpect(jsonPath("$[2].salesCount").value(0))
                .andExpect(jsonPath("$[2].grossMarginPercent").doesNotExist());
    }

    @Test
    void topAndLowProductsRankByRevenueOrUnits() throws Exception {
        String admin = newEnterpriseAdminToken("Analytics F", uniqueSlug("anf"));
        Seed seed = seed(admin);

        // March: P-2 sold 7 units for 330.00 (cost 140.00); P-1 sold 3 units for 300.00 (cost 180.00).
        ok(admin, "/api/analytics/products?" + MARCH)
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].sku").value("P-2"))
                .andExpect(jsonPath("$[0].unitsSold").value(7))
                .andExpect(jsonPath("$[0].revenue").value(330.0))
                .andExpect(jsonPath("$[0].grossProfit").value(190.0))
                .andExpect(jsonPath("$[0].grossMarginPercent").value(57.58))
                .andExpect(jsonPath("$[0].category").value("Cat P-2"))
                .andExpect(jsonPath("$[1].sku").value("P-1"))
                .andExpect(jsonPath("$[1].grossMarginPercent").value(40.0));
        ok(admin, "/api/analytics/products?" + MARCH + "&rankBy=UNITS&limit=1")
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].sku").value("P-2"));
        ok(admin, "/api/analytics/products?" + MARCH + "&storeId=" + seed.sec)
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].revenue").value(80.0));

        // LOW: only active products that are in stock, including ones that never sold. P-2 has no stock, so it is left out.
        long p4 = createProduct(admin, "P-4", 10.00, 4.00);
        restock(admin, seed.main, seed.p1, 5);
        restock(admin, seed.main, p4, 7);
        ok(admin, "/api/analytics/products?" + MARCH + "&direction=LOW")
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].sku").value("P-4"))
                .andExpect(jsonPath("$[0].unitsSold").value(0))
                .andExpect(jsonPath("$[0].revenue").value(0.0))
                .andExpect(jsonPath("$[0].grossMarginPercent").doesNotExist())
                .andExpect(jsonPath("$[1].sku").value("P-1"));
        ok(admin, "/api/analytics/products?" + MARCH + "&direction=LOW&storeId=" + seed.sec)
                .andExpect(jsonPath("$.length()").value(0));                            // nothing stocked in SEC

        mvc.perform(get("/api/analytics/products?limit=0").header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void categoryContributionSharesAddUpToTheTotal() throws Exception {
        String admin = newEnterpriseAdminToken("Analytics G", uniqueSlug("ang"));
        seed(admin);

        // Revenue 330.00 (P-2) and 300.00 (P-1) of 630.00.
        ok(admin, "/api/analytics/categories?" + MARCH)
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].name").value("Cat P-2"))
                .andExpect(jsonPath("$[0].revenue").value(330.0))
                .andExpect(jsonPath("$[0].sharePercent").value(52.38))
                .andExpect(jsonPath("$[0].grossProfit").value(190.0))
                .andExpect(jsonPath("$[1].name").value("Cat P-1"))
                .andExpect(jsonPath("$[1].sharePercent").value(47.62));
    }

    // ---------- inventory insights ----------

    @Test
    void inventoryInsightsCountLowAndOutOfStockItemsAndValueTheStock() throws Exception {
        String admin = newEnterpriseAdminToken("Analytics H", uniqueSlug("anh"));
        long main = createStore(admin, "Main", "MAIN");
        long other = createStore(admin, "Other", "OTHER");
        long p1 = createProduct(admin, "P-1", 100.00, 60.00);
        long p4 = createProduct(admin, "P-4", 10.00, 4.00);
        long p5 = createProduct(admin, "P-5", 10.00, 4.00);

        restock(admin, main, p1, 5);
        mvc.perform(put("/api/inventory/reorder-level").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("storeId", main, "productId", p1, "reorderLevel", 5))))
                .andExpect(status().isOk());                                            // 5 on hand, reorder at 5: low
        restock(admin, main, p4, 20);
        mvc.perform(put("/api/inventory/reorder-level").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("storeId", main, "productId", p4, "reorderLevel", 5))))
                .andExpect(status().isOk());                                            // 20 on hand: fine
        restock(admin, main, p5, 3);
        mvc.perform(post("/api/inventory/adjustments").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("storeId", main, "productId", p5, "movementType", "ADJUSTMENT",
                                "quantityDelta", -3, "note", "sold out"))))
                .andExpect(status().isCreated());                                       // 0 on hand: out of stock

        String body = ok(admin, "/api/analytics/inventory")
                .andExpect(jsonPath("$.trackedItems").value(3))
                .andExpect(jsonPath("$.unitsOnHand").value(25))
                .andExpect(jsonPath("$.lowStockCount").value(2))
                .andExpect(jsonPath("$.outOfStockCount").value(1))
                .andExpect(jsonPath("$.stockValueAtCost").value(380.0))                 // 5 x 60 + 20 x 4
                .andExpect(jsonPath("$.stockValueAtRetail").value(700.0))               // 5 x 100 + 20 x 10
                .andExpect(jsonPath("$.lowStockItems.length()").value(2))
                .andReturn().getResponse().getContentAsString();
        List<String> lowSkus = JsonPath.read(body, "$.lowStockItems[*].sku");
        assertThat(lowSkus).containsExactlyInAnyOrder("P-1", "P-5");

        ok(admin, "/api/analytics/inventory?storeId=" + other).andExpect(jsonPath("$.trackedItems").value(0));
        ok(admin, "/api/analytics/inventory?storeId=" + main + "&limit=1").andExpect(jsonPath("$.lowStockItems.length()").value(1));
    }

    // ---------- permissions and isolation ----------

    @Test
    void managersAndAnalystsSeeOnlyTheirAssignedStores() throws Exception {
        String slug = uniqueSlug("ani");
        String admin = newEnterpriseAdminToken("Analytics I", slug);
        Seed seed = seed(admin);

        long managerId = createUser(admin, "manager@" + slug + ".example.com", "STORE_MANAGER");
        long analystId = createUser(admin, "analyst@" + slug + ".example.com", "BUSINESS_ANALYST");
        createUser(admin, "nostore@" + slug + ".example.com", "STORE_MANAGER");
        createUser(admin, "staff@" + slug + ".example.com", "STAFF");
        assign(admin, seed.sec, managerId);
        assign(admin, seed.main, analystId);
        assign(admin, seed.sec, analystId);
        String manager = login("manager@" + slug + ".example.com", PASSWORD);
        String analyst = login("analyst@" + slug + ".example.com", PASSWORD);
        String noStore = login("nostore@" + slug + ".example.com", PASSWORD);
        String staff = login("staff@" + slug + ".example.com", PASSWORD);

        // The manager of SEC only ever sees SEC.
        ok(manager, "/api/analytics/summary?" + MARCH).andExpect(jsonPath("$.current.netRevenue").value(80.0));
        ok(manager, "/api/analytics/stores?" + MARCH).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].storeCode").value("SEC"));
        ok(manager, "/api/analytics/trends?from=2025-03-01T00:00:00Z&to=2025-03-12T00:00:00Z")
                .andExpect(jsonPath("$.points[4].netRevenue").value(80.0))
                .andExpect(jsonPath("$.points[2].netRevenue").value(0.0));
        mvc.perform(get("/api/analytics/summary?" + MARCH + "&storeId=" + seed.main).header(HttpHeaders.AUTHORIZATION, bearer(manager)))
                .andExpect(status().isNotFound());

        // The analyst is assigned to both stores.
        ok(analyst, "/api/analytics/summary?" + MARCH).andExpect(jsonPath("$.current.netRevenue").value(630.0));
        ok(analyst, "/api/analytics/stores?" + MARCH).andExpect(jsonPath("$.length()").value(2));

        // A manager with no assigned store gets empty results, not other people's data.
        ok(noStore, "/api/analytics/summary?" + MARCH).andExpect(jsonPath("$.current.salesCount").value(0));
        ok(noStore, "/api/analytics/stores?" + MARCH).andExpect(jsonPath("$.length()").value(0));
        ok(noStore, "/api/analytics/products?" + MARCH).andExpect(jsonPath("$.length()").value(0));
        ok(noStore, "/api/analytics/inventory").andExpect(jsonPath("$.trackedItems").value(0));

        // Staff and platform administrators have no access to analytics.
        mvc.perform(get("/api/analytics/summary").header(HttpHeaders.AUTHORIZATION, bearer(staff))).andExpect(status().isForbidden());
        mvc.perform(get("/api/analytics/summary").header(HttpHeaders.AUTHORIZATION, bearer(platformToken()))).andExpect(status().isForbidden());
        mvc.perform(get("/api/analytics/summary")).andExpect(status().isUnauthorized());
    }

    @Test
    void otherEnterprisesNeverSeeAnotherEnterprisesNumbers() throws Exception {
        String adminA = newEnterpriseAdminToken("Analytics J", uniqueSlug("anj"));
        String adminB = newEnterpriseAdminToken("Analytics K", uniqueSlug("ank"));
        Seed seed = seed(adminA);

        ok(adminA, "/api/analytics/summary?" + MARCH).andExpect(jsonPath("$.current.netRevenue").value(630.0));
        ok(adminB, "/api/analytics/summary?" + MARCH).andExpect(jsonPath("$.current.salesCount").value(0))
                .andExpect(jsonPath("$.current.netRevenue").value(0.0));
        ok(adminB, "/api/analytics/stores?" + MARCH).andExpect(jsonPath("$.length()").value(0));
        ok(adminB, "/api/analytics/products?" + MARCH).andExpect(jsonPath("$.length()").value(0));
        ok(adminB, "/api/analytics/categories?" + MARCH).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/analytics/summary?" + MARCH + "&storeId=" + seed.main).header(HttpHeaders.AUTHORIZATION, bearer(adminB)))
                .andExpect(status().isNotFound());
    }
}
