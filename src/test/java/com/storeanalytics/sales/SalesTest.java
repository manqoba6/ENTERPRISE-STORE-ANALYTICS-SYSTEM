package com.storeanalytics.sales;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.storeanalytics.AbstractIntegrationTest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

class SalesTest extends AbstractIntegrationTest {

    // ---------- helpers ----------

    private long createProduct(String admin, String sku, double price, double cost) throws Exception {
        long category = postForId("/api/categories", admin, Map.of("name", "Cat " + sku));
        return postForId("/api/products", admin,
                Map.of("sku", sku, "name", "Product " + sku, "categoryId", category, "sellingPrice", price, "costPrice", cost));
    }

    private void restock(String token, long storeId, long productId, int quantity) throws Exception {
        mvc.perform(post("/api/inventory/adjustments").header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("storeId", storeId, "productId", productId,
                                "movementType", "RESTOCK", "quantityDelta", quantity))))
                .andExpect(status().isCreated());
    }

    private static Map<String, Object> line(long productId, int quantity) {
        return Map.of("productId", productId, "quantity", quantity);
    }

    private ResultActions sellWith(String token, Map<String, Object> body) throws Exception {
        return mvc.perform(post("/api/sales").header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    @SafeVarargs
    private ResultActions sell(String token, long storeId, Map<String, Object>... lines) throws Exception {
        return sellWith(token, Map.of("storeId", storeId, "paymentMethod", "CASH", "items", List.of(lines)));
    }

    private ResultActions getOk(String token, String url) throws Exception {
        return mvc.perform(get(url).header(HttpHeaders.AUTHORIZATION, bearer(token))).andExpect(status().isOk());
    }

    private int onHand(String admin, long storeId, long productId) throws Exception {
        String body = getOk(admin, "/api/inventory?storeId=" + storeId + "&productId=" + productId)
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.content[0].quantityOnHand")).intValue();
    }

    private void assign(String admin, long storeId, long userId) throws Exception {
        mvc.perform(post("/api/stores/" + storeId + "/users").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("userId", userId))))
                .andExpect(status().isCreated());
    }

    // ---------- recording a sale ----------

    @Test
    void saleUsesServerPricesComputesTotalsAndReducesStock() throws Exception {
        String admin = newEnterpriseAdminToken("Sales A", uniqueSlug("sla"));
        long store = createStore(admin, "Main", "MAIN");
        long p1 = createProduct(admin, "P-100", 100.00, 60.00);
        long p2 = createProduct(admin, "P-050", 50.00, 30.00);
        restock(admin, store, p1, 10);
        restock(admin, store, p2, 10);

        // 2 x 100.00 + 1 x 50.00 = 250.00; discount 10.00; tax 15% of 240.00 = 36.00; total 276.00.
        // The client-supplied "unitPrice" is ignored: prices always come from the product.
        Map<String, Object> cheat = Map.of("productId", p1, "quantity", 2, "unitPrice", 0.01);
        String body = sellWith(admin, Map.of("storeId", store, "paymentMethod", "CARD", "discountAmount", 10.00,
                        "items", List.of(cheat, line(p2, 1))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.saleNumber").value("MAIN-000001"))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.currencyCode").value("ZAR"))
                .andExpect(jsonPath("$.subtotal").value(250.0))
                .andExpect(jsonPath("$.discountAmount").value(10.0))
                .andExpect(jsonPath("$.taxAmount").value(36.0))
                .andExpect(jsonPath("$.totalAmount").value(276.0))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].unitPrice").value(100.0))
                .andExpect(jsonPath("$.items[0].unitCost").value(60.0))
                .andExpect(jsonPath("$.items[0].lineTotal").value(200.0))
                .andReturn().getResponse().getContentAsString();
        long saleId = ((Number) JsonPath.read(body, "$.id")).longValue();

        assertThat(onHand(admin, store, p1)).isEqualTo(8);
        assertThat(onHand(admin, store, p2)).isEqualTo(9);

        // The stock movement is linked to the sale.
        getOk(admin, "/api/stock-movements?storeId=" + store + "&type=SALE&productId=" + p1)
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].quantityDelta").value(-2))
                .andExpect(jsonPath("$.content[0].relatedSaleId").value(saleId));

        // Receipt numbers increase per store.
        sell(admin, store, line(p2, 1)).andExpect(status().isCreated()).andExpect(jsonPath("$.saleNumber").value("MAIN-000002"));

        // Price snapshots: changing the product price later does not alter the recorded sale.
        long category = postForId("/api/categories", admin, Map.of("name", "Another"));
        mvc.perform(put("/api/products/" + p1).header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Product P-100", "categoryId", category,
                                "sellingPrice", 999.0, "costPrice", 1.0, "active", true))))
                .andExpect(status().isOk());
        getOk(admin, "/api/sales/" + saleId)
                .andExpect(jsonPath("$.items[0].unitPrice").value(100.0))
                .andExpect(jsonPath("$.totalAmount").value(276.0));
    }

    @Test
    void duplicateProductLinesAreMerged() throws Exception {
        String admin = newEnterpriseAdminToken("Sales B", uniqueSlug("slb"));
        long store = createStore(admin, "Main", "MAIN");
        long p = createProduct(admin, "DUP-1", 10.00, 4.00);
        restock(admin, store, p, 10);

        sell(admin, store, line(p, 1), line(p, 2))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].quantity").value(3));
        assertThat(onHand(admin, store, p)).isEqualTo(7);
    }

    @Test
    void insufficientStockRollsBackTheWholeSaleIncludingTheReceiptNumber() throws Exception {
        String admin = newEnterpriseAdminToken("Sales C", uniqueSlug("slc"));
        long store = createStore(admin, "Main", "MAIN");
        long p1 = createProduct(admin, "ROLL-1", 10.00, 4.00);
        long p2 = createProduct(admin, "ROLL-2", 20.00, 8.00);
        restock(admin, store, p1, 5);
        restock(admin, store, p2, 1);

        // Line 1 would succeed, line 2 lacks stock: nothing may change.
        sell(admin, store, line(p1, 2), line(p2, 3)).andExpect(status().isConflict());

        assertThat(onHand(admin, store, p1)).isEqualTo(5);
        assertThat(onHand(admin, store, p2)).isEqualTo(1);
        getOk(admin, "/api/sales").andExpect(jsonPath("$.totalElements").value(0));

        // The failed attempt did not consume receipt number 1.
        sell(admin, store, line(p1, 1)).andExpect(status().isCreated()).andExpect(jsonPath("$.saleNumber").value("MAIN-000001"));
    }

    @Test
    void invalidSalesAreRejected() throws Exception {
        String admin = newEnterpriseAdminToken("Sales D", uniqueSlug("sld"));
        long store = createStore(admin, "Main", "MAIN");
        long inactiveStore = createStore(admin, "Closed", "OLD");
        long p = createProduct(admin, "VAL-1", 10.00, 4.00);
        long retired = createProduct(admin, "VAL-OLD", 10.00, 4.00);
        restock(admin, store, p, 10);
        restock(admin, store, retired, 10);

        sellWith(admin, Map.of("storeId", store, "paymentMethod", "CASH", "items", List.of())).andExpect(status().isBadRequest());
        sell(admin, store, line(p, 0)).andExpect(status().isBadRequest());
        sell(admin, store, line(999999L, 1)).andExpect(status().isBadRequest());                       // unknown product
        sellWith(admin, Map.of("storeId", store, "paymentMethod", "BITCOIN", "items", List.of(line(p, 1))))
                .andExpect(status().isBadRequest());                                                  // unknown payment method
        sellWith(admin, Map.of("storeId", store, "paymentMethod", "CASH", "discountAmount", 11.00, "items", List.of(line(p, 1))))
                .andExpect(status().isBadRequest());                                                  // discount above subtotal
        sellWith(admin, Map.of("storeId", store, "paymentMethod", "CASH", "soldAt", "2999-01-01T00:00:00Z", "items", List.of(line(p, 1))))
                .andExpect(status().isBadRequest());                                                  // future sale time
        sell(admin, 999999L, line(p, 1)).andExpect(status().isNotFound());

        mvc.perform(put("/api/products/" + retired).header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Retired", "categoryId", postForId("/api/categories", admin, Map.of("name", "Old")),
                                "sellingPrice", 10.0, "costPrice", 4.0, "active", false))))
                .andExpect(status().isOk());
        sell(admin, store, line(retired, 1)).andExpect(status().isBadRequest());                       // inactive product

        mvc.perform(patch("/api/stores/" + inactiveStore + "/status").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("status", "INACTIVE"))))
                .andExpect(status().isOk());
        sell(admin, inactiveStore, line(p, 1)).andExpect(status().isBadRequest());                     // inactive store

        // Nothing above created a sale or moved stock.
        getOk(admin, "/api/sales").andExpect(jsonPath("$.totalElements").value(0));
        assertThat(onHand(admin, store, p)).isEqualTo(10);
    }

    // ---------- voiding ----------

    @Test
    void voidingReturnsStockOnceAndKeepsTheRecord() throws Exception {
        String admin = newEnterpriseAdminToken("Sales E", uniqueSlug("sle"));
        long store = createStore(admin, "Main", "MAIN");
        long p = createProduct(admin, "VOID-1", 10.00, 4.00);
        restock(admin, store, p, 10);

        String body = sell(admin, store, line(p, 3)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long saleId = ((Number) JsonPath.read(body, "$.id")).longValue();
        assertThat(onHand(admin, store, p)).isEqualTo(7);

        // A reason is mandatory.
        mvc.perform(post("/api/sales/" + saleId + "/void").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("reason", " "))))
                .andExpect(status().isBadRequest());

        mvc.perform(post("/api/sales/" + saleId + "/void").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("reason", "Customer changed their mind"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("VOIDED"))
                .andExpect(jsonPath("$.voidReason").value("Customer changed their mind"))
                .andExpect(jsonPath("$.voidedAt").exists());
        assertThat(onHand(admin, store, p)).isEqualTo(10);

        getOk(admin, "/api/stock-movements?storeId=" + store + "&type=RETURN")
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].relatedSaleId").value(saleId))
                .andExpect(jsonPath("$.content[0].quantityDelta").value(3));

        // Voiding twice is refused and does not return stock twice.
        mvc.perform(post("/api/sales/" + saleId + "/void").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("reason", "again"))))
                .andExpect(status().isConflict());
        assertThat(onHand(admin, store, p)).isEqualTo(10);

        // The sale is kept, filterable by status, and still retrievable.
        getOk(admin, "/api/sales?status=VOIDED").andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].currencyCode").value("ZAR"));
        getOk(admin, "/api/sales?status=COMPLETED").andExpect(jsonPath("$.totalElements").value(0));
        getOk(admin, "/api/sales/" + saleId).andExpect(jsonPath("$.status").value("VOIDED"));
    }

    // ---------- permissions ----------

    @Test
    void rolesAndStoreAssignmentsControlWhoCanSellViewAndVoid() throws Exception {
        String slug = uniqueSlug("slf");
        String admin = newEnterpriseAdminToken("Sales F", slug);
        long store1 = createStore(admin, "One", "S1");
        long store2 = createStore(admin, "Two", "S2");
        long p = createProduct(admin, "ROLE-1", 10.00, 4.00);
        restock(admin, store1, p, 20);
        restock(admin, store2, p, 20);

        long managerId = createUser(admin, "manager@" + slug + ".example.com", "STORE_MANAGER");
        long staffId = createUser(admin, "staff@" + slug + ".example.com", "STAFF");
        long analystId = createUser(admin, "analyst@" + slug + ".example.com", "BUSINESS_ANALYST");
        assign(admin, store1, managerId);
        assign(admin, store1, staffId);
        assign(admin, store1, analystId);
        assign(admin, store2, analystId);
        String manager = login("manager@" + slug + ".example.com", PASSWORD);
        String staff = login("staff@" + slug + ".example.com", PASSWORD);
        String analyst = login("analyst@" + slug + ".example.com", PASSWORD);

        // Sales only in assigned stores.
        sell(manager, store1, line(p, 1)).andExpect(status().isCreated());
        sell(manager, store2, line(p, 1)).andExpect(status().isNotFound());
        String staffSale = sell(staff, store1, line(p, 1)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.items[0].unitCost").doesNotExist())        // margin data hidden from staff
                .andReturn().getResponse().getContentAsString();
        long staffSaleId = ((Number) JsonPath.read(staffSale, "$.id")).longValue();
        String adminSale = sell(admin, store2, line(p, 1)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long adminSaleId = ((Number) JsonPath.read(adminSale, "$.id")).longValue();

        // Staff may not back-date sales.
        sellWith(staff, Map.of("storeId", store1, "paymentMethod", "CASH", "soldAt", "2026-01-01T00:00:00Z", "items", List.of(line(p, 1))))
                .andExpect(status().isBadRequest());

        // Visibility is limited to assigned stores; other stores' sales look non-existent.
        getOk(manager, "/api/sales").andExpect(jsonPath("$.totalElements").value(2));
        getOk(admin, "/api/sales").andExpect(jsonPath("$.totalElements").value(3));
        mvc.perform(get("/api/sales/" + adminSaleId).header(HttpHeaders.AUTHORIZATION, bearer(manager))).andExpect(status().isNotFound());
        mvc.perform(get("/api/sales?storeId=" + store2).header(HttpHeaders.AUTHORIZATION, bearer(manager))).andExpect(status().isNotFound());

        // Analysts read sales of their assigned stores (with cost) but cannot record or void them.
        getOk(analyst, "/api/sales").andExpect(jsonPath("$.totalElements").value(3));
        getOk(analyst, "/api/sales/" + staffSaleId).andExpect(jsonPath("$.items[0].unitCost").value(4.0));
        sell(analyst, store1, line(p, 1)).andExpect(status().isForbidden());
        mvc.perform(post("/api/sales/" + staffSaleId + "/void").header(HttpHeaders.AUTHORIZATION, bearer(analyst))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("reason", "x"))))
                .andExpect(status().isForbidden());

        // Staff cannot void; a manager can void sales in their own store but not another store's.
        mvc.perform(post("/api/sales/" + staffSaleId + "/void").header(HttpHeaders.AUTHORIZATION, bearer(staff))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("reason", "x"))))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/sales/" + adminSaleId + "/void").header(HttpHeaders.AUTHORIZATION, bearer(manager))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("reason", "x"))))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/sales/" + staffSaleId + "/void").header(HttpHeaders.AUTHORIZATION, bearer(manager))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("reason", "Wrong item"))))
                .andExpect(status().isOk());

        mvc.perform(get("/api/sales").header(HttpHeaders.AUTHORIZATION, bearer(platformToken()))).andExpect(status().isForbidden());
    }

    @Test
    void otherEnterprisesCannotSeeSellOrVoid() throws Exception {
        String adminA = newEnterpriseAdminToken("Sales G", uniqueSlug("slg"));
        String adminB = newEnterpriseAdminToken("Sales H", uniqueSlug("slh"));
        long storeA = createStore(adminA, "A", "A1");
        long productA = createProduct(adminA, "ISO-1", 10.00, 4.00);
        restock(adminA, storeA, productA, 5);
        String body = sell(adminA, storeA, line(productA, 1)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long saleA = ((Number) JsonPath.read(body, "$.id")).longValue();

        mvc.perform(get("/api/sales/" + saleA).header(HttpHeaders.AUTHORIZATION, bearer(adminB))).andExpect(status().isNotFound());
        mvc.perform(post("/api/sales/" + saleA + "/void").header(HttpHeaders.AUTHORIZATION, bearer(adminB))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("reason", "x"))))
                .andExpect(status().isNotFound());
        sell(adminB, storeA, line(productA, 1)).andExpect(status().isNotFound());                      // foreign store
        getOk(adminB, "/api/sales").andExpect(jsonPath("$.totalElements").value(0));
    }

    // ---------- concurrency ----------

    @Test
    void simultaneousSalesNeverOversellAndReceiptNumbersStayUniqueAndGapFree() throws Exception {
        String admin = newEnterpriseAdminToken("Sales I", uniqueSlug("sli"));
        long store = createStore(admin, "Busy", "BUSY");
        long p = createProduct(admin, "RACE-1", 10.00, 4.00);
        restock(admin, store, p, 5);

        // 10 tills each sell the last items at the same moment, but only 5 units exist.
        ExecutorService pool = Executors.newFixedThreadPool(10);
        List<Callable<Integer>> tasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tasks.add(() -> sell(admin, store, line(p, 1)).andReturn().getResponse().getStatus());
        }
        List<Future<Integer>> results = pool.invokeAll(tasks);
        pool.shutdown();

        int created = 0;
        int conflicts = 0;
        for (Future<Integer> result : results) {
            int code = result.get();
            if (code == 201) {
                created++;
            } else if (code == 409) {
                conflicts++;
            } else {
                fail("Unexpected status " + code);
            }
        }
        assertThat(created).isEqualTo(5);
        assertThat(conflicts).isEqualTo(5);
        assertThat(onHand(admin, store, p)).isZero();

        String body = getOk(admin, "/api/sales?storeId=" + store + "&size=50").andReturn().getResponse().getContentAsString();
        List<String> numbers = JsonPath.read(body, "$.content[*].saleNumber");
        Set<String> expected = new HashSet<>(List.of("BUSY-000001", "BUSY-000002", "BUSY-000003", "BUSY-000004", "BUSY-000005"));
        assertThat(new HashSet<>(numbers)).isEqualTo(expected);
    }
}
