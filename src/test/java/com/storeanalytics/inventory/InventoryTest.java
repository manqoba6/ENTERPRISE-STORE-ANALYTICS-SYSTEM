package com.storeanalytics.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.storeanalytics.AbstractIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

class InventoryTest extends AbstractIntegrationTest {

    // ---------- helpers ----------

    private long createProduct(String admin, String sku, String name) throws Exception {
        long category = postForId("/api/categories", admin, Map.of("name", "Cat " + sku));
        return postForId("/api/products", admin,
                Map.of("sku", sku, "name", name, "categoryId", category, "sellingPrice", 10.0, "costPrice", 5.0));
    }

    private ResultActions adjust(String token, long storeId, long productId, String type, int delta, String note) throws Exception {
        Map<String, Object> body = note == null
                ? Map.of("storeId", storeId, "productId", productId, "movementType", type, "quantityDelta", delta)
                : Map.of("storeId", storeId, "productId", productId, "movementType", type, "quantityDelta", delta, "note", note);
        return mvc.perform(post("/api/inventory/adjustments").header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private void assign(String admin, long storeId, long userId) throws Exception {
        mvc.perform(post("/api/stores/" + storeId + "/users").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("userId", userId))))
                .andExpect(status().isCreated());
    }

    private ResultActions getOk(String token, String url) throws Exception {
        return mvc.perform(get(url).header(HttpHeaders.AUTHORIZATION, bearer(token))).andExpect(status().isOk());
    }

    // ---------- balances and history ----------

    @Test
    void restocksAndAdjustmentsUpdateTheBalanceAndAreRecordedInHistory() throws Exception {
        String admin = newEnterpriseAdminToken("Inv A", uniqueSlug("iva"));
        long store = createStore(admin, "Main", "MAIN");
        long product = createProduct(admin, "COLA-1", "Cola 500ml");

        adjust(admin, store, product, "RESTOCK", 20, null)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.quantityDelta").value(20))
                .andExpect(jsonPath("$.quantityAfter").value(20))
                .andExpect(jsonPath("$.sku").value("COLA-1"));
        adjust(admin, store, product, "ADJUSTMENT", -5, "Damaged in transit")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.quantityAfter").value(15));

        getOk(admin, "/api/inventory?storeId=" + store)
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].quantityOnHand").value(15))
                .andExpect(jsonPath("$.content[0].storeCode").value("MAIN"))
                .andExpect(jsonPath("$.content[0].lowStock").value(false));

        // Reorder level at or above the balance flags the row as low stock.
        mvc.perform(put("/api/inventory/reorder-level").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("storeId", store, "productId", product, "reorderLevel", 15))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lowStock").value(true))
                .andExpect(jsonPath("$.quantityOnHand").value(15));
        getOk(admin, "/api/inventory?storeId=" + store + "&lowStock=true").andExpect(jsonPath("$.totalElements").value(1));
        getOk(admin, "/api/inventory?storeId=" + store + "&lowStock=false").andExpect(jsonPath("$.totalElements").value(0));
        getOk(admin, "/api/inventory?q=cola").andExpect(jsonPath("$.totalElements").value(1));
        getOk(admin, "/api/inventory?q=nothing-like-this").andExpect(jsonPath("$.totalElements").value(0));

        // History is newest first and every row records the balance after the change.
        getOk(admin, "/api/stock-movements?storeId=" + store + "&productId=" + product)
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content[0].movementType").value("ADJUSTMENT"))
                .andExpect(jsonPath("$.content[0].quantityDelta").value(-5))
                .andExpect(jsonPath("$.content[0].quantityAfter").value(15))
                .andExpect(jsonPath("$.content[0].note").value("Damaged in transit"))
                .andExpect(jsonPath("$.content[1].movementType").value("RESTOCK"))
                .andExpect(jsonPath("$.content[1].quantityAfter").value(20));
        getOk(admin, "/api/stock-movements?type=RESTOCK").andExpect(jsonPath("$.totalElements").value(1));
        getOk(admin, "/api/stock-movements?from=2999-01-01T00:00:00Z").andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test
    void invalidMovementsAreRejectedAndNeverChangeTheBalance() throws Exception {
        String admin = newEnterpriseAdminToken("Inv B", uniqueSlug("ivb"));
        long store = createStore(admin, "Main", "MAIN");
        long product = createProduct(admin, "ITEM-1", "Item");
        adjust(admin, store, product, "RESTOCK", 10, null).andExpect(status().isCreated());

        adjust(admin, store, product, "RESTOCK", -3, null).andExpect(status().isBadRequest());      // restock must be positive
        adjust(admin, store, product, "RETURN", -3, null).andExpect(status().isBadRequest());       // return must be positive
        adjust(admin, store, product, "ADJUSTMENT", -3, null).andExpect(status().isBadRequest());   // note required
        adjust(admin, store, product, "ADJUSTMENT", 0, "no change").andExpect(status().isBadRequest());
        adjust(admin, store, product, "SALE", -1, "manual").andExpect(status().isBadRequest());     // reserved for sales
        adjust(admin, store, product, "ADJUSTMENT", -11, "too many").andExpect(status().isConflict()); // would go negative
        adjust(admin, 999999L, product, "RESTOCK", 1, null).andExpect(status().isNotFound());
        adjust(admin, store, 999999L, "RESTOCK", 1, null).andExpect(status().isNotFound());

        getOk(admin, "/api/inventory?storeId=" + store)
                .andExpect(jsonPath("$.content[0].quantityOnHand").value(10));
        getOk(admin, "/api/stock-movements?storeId=" + store).andExpect(jsonPath("$.totalElements").value(1));
    }

    // ---------- permissions and scoping ----------

    @Test
    void managersWorkOnlyInAssignedStoresAndStaffCanOnlyViewStock() throws Exception {
        String slug = uniqueSlug("ivc");
        String admin = newEnterpriseAdminToken("Inv C", slug);
        long store1 = createStore(admin, "One", "S1");
        long store2 = createStore(admin, "Two", "S2");
        long product = createProduct(admin, "ITEM-C", "Item C");

        long managerId = createUser(admin, "manager@" + slug + ".example.com", "STORE_MANAGER");
        long staffId = createUser(admin, "staff@" + slug + ".example.com", "STAFF");
        createUser(admin, "analyst@" + slug + ".example.com", "BUSINESS_ANALYST");
        assign(admin, store1, managerId);
        assign(admin, store1, staffId);
        String manager = login("manager@" + slug + ".example.com", PASSWORD);
        String staff = login("staff@" + slug + ".example.com", PASSWORD);
        String analyst = login("analyst@" + slug + ".example.com", PASSWORD);

        adjust(admin, store2, product, "RESTOCK", 7, null).andExpect(status().isCreated());

        // The manager can restock their own store, but store 2 does not exist for them.
        adjust(manager, store1, product, "RESTOCK", 5, null).andExpect(status().isCreated());
        adjust(manager, store2, product, "RESTOCK", 5, null).andExpect(status().isNotFound());

        // Listings only contain assigned stores; asking for another store is a 404.
        getOk(manager, "/api/inventory").andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].storeCode").value("S1"));
        mvc.perform(get("/api/inventory?storeId=" + store2).header(HttpHeaders.AUTHORIZATION, bearer(manager)))
                .andExpect(status().isNotFound());
        getOk(manager, "/api/stock-movements").andExpect(jsonPath("$.totalElements").value(1));
        getOk(admin, "/api/inventory").andExpect(jsonPath("$.totalElements").value(2));

        // Staff may view stock in their stores but cannot change it or read the movement history.
        getOk(staff, "/api/inventory").andExpect(jsonPath("$.totalElements").value(1));
        adjust(staff, store1, product, "RESTOCK", 1, null).andExpect(status().isForbidden());
        mvc.perform(put("/api/inventory/reorder-level").header(HttpHeaders.AUTHORIZATION, bearer(staff))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("storeId", store1, "productId", product, "reorderLevel", 1))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/stock-movements").header(HttpHeaders.AUTHORIZATION, bearer(staff)))
                .andExpect(status().isForbidden());

        // Per the permission matrix, analysts get stock insight through analytics (Phase 7), not these endpoints.
        mvc.perform(get("/api/inventory").header(HttpHeaders.AUTHORIZATION, bearer(analyst))).andExpect(status().isForbidden());
        mvc.perform(get("/api/inventory").header(HttpHeaders.AUTHORIZATION, bearer(platformToken()))).andExpect(status().isForbidden());
    }

    @Test
    void otherEnterprisesCannotSeeOrChangeStock() throws Exception {
        String adminA = newEnterpriseAdminToken("Inv D", uniqueSlug("ivd"));
        String adminB = newEnterpriseAdminToken("Inv E", uniqueSlug("ive"));
        long storeA = createStore(adminA, "A Store", "A1");
        long productA = createProduct(adminA, "ITEM-D", "Item D");
        long storeB = createStore(adminB, "B Store", "B1");
        adjust(adminA, storeA, productA, "RESTOCK", 9, null).andExpect(status().isCreated());

        adjust(adminB, storeA, productA, "RESTOCK", 1, null).andExpect(status().isNotFound());   // foreign store
        adjust(adminB, storeB, productA, "RESTOCK", 1, null).andExpect(status().isNotFound());   // foreign product in own store
        getOk(adminB, "/api/inventory").andExpect(jsonPath("$.totalElements").value(0));
        getOk(adminB, "/api/stock-movements").andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(get("/api/inventory?storeId=" + storeA).header(HttpHeaders.AUTHORIZATION, bearer(adminB)))
                .andExpect(status().isNotFound());
    }

    // ---------- concurrency ----------

    @Test
    void simultaneousRemovalsNeverOversellAndTheBalanceEqualsTheSumOfMovements() throws Exception {
        String admin = newEnterpriseAdminToken("Inv F", uniqueSlug("ivf"));
        long store = createStore(admin, "Busy", "BUSY");
        long product = createProduct(admin, "HOT-1", "Hot item");
        adjust(admin, store, product, "RESTOCK", 8, null).andExpect(status().isCreated());

        // 12 people try to remove one unit each at the same moment, but only 8 units exist.
        ExecutorService pool = Executors.newFixedThreadPool(12);
        List<Callable<Integer>> tasks = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            tasks.add(() -> adjust(admin, store, product, "ADJUSTMENT", -1, "concurrent test")
                    .andReturn().getResponse().getStatus());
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
        assertThat(created).isEqualTo(8);
        assertThat(conflicts).isEqualTo(4);

        getOk(admin, "/api/inventory?storeId=" + store)
                .andExpect(jsonPath("$.content[0].quantityOnHand").value(0));

        String body = getOk(admin, "/api/stock-movements?storeId=" + store + "&productId=" + product + "&size=100")
                .andReturn().getResponse().getContentAsString();
        List<Integer> deltas = JsonPath.read(body, "$.content[*].quantityDelta");
        assertThat(deltas).hasSize(9);
        assertThat(deltas.stream().mapToInt(Integer::intValue).sum()).isZero();
    }
}
