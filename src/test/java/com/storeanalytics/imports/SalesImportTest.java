package com.storeanalytics.imports;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.storeanalytics.AbstractIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;

class SalesImportTest extends AbstractIntegrationTest {

    private static final String HEADER = "sale_ref,sold_at,store_code,sku,quantity,unit_price,unit_cost,payment_method\n";

    // ---------- helpers ----------

    private long createProduct(String admin, String sku, double price, double cost) throws Exception {
        long category = postForId("/api/categories", admin, Map.of("name", "Cat " + sku));
        return postForId("/api/products", admin,
                Map.of("sku", sku, "name", "Product " + sku, "categoryId", category, "sellingPrice", price, "costPrice", cost));
    }

    private ResultActions upload(String token, String csv, boolean affectStock) throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "sales.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
        return mvc.perform(multipart("/api/imports/sales").file(file).param("affectStock", String.valueOf(affectStock))
                .header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    private ResultActions getOk(String token, String url) throws Exception {
        return mvc.perform(get(url).header(HttpHeaders.AUTHORIZATION, bearer(token))).andExpect(status().isOk());
    }

    private int onHand(String admin, long storeId, long productId) throws Exception {
        String body = getOk(admin, "/api/inventory?storeId=" + storeId + "&productId=" + productId)
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.content[0].quantityOnHand")).intValue();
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

    // ---------- importing ----------

    @Test
    void validSalesAreImportedAndInvalidRowsAreReportedByRowNumber() throws Exception {
        String admin = newEnterpriseAdminToken("Import A", uniqueSlug("ima"));
        long store = createStore(admin, "Main", "MAIN");
        createProduct(admin, "P-1", 10.00, 4.00);
        createProduct(admin, "P-2", 20.00, 8.00);

        String csv = HEADER
                + "R1,2025-10-01T08:00:00Z,MAIN,P-1,2,,,CASH\n"        // row 2: sale R1, line 1
                + "R1,2025-10-01T08:00:00Z,MAIN,P-2,1,25.00,,CASH\n"   // row 3: sale R1, line 2
                + "R2,2025-10-02,main,P-1,1,,,card\n"                  // row 4  sale R2: date only, lower-case values
                + "R3,2025-10-03T09:00:00Z,NOPE,P-1,1,,,CASH\n"        // row 5  unknown store
                + "R4,2025-10-04T09:00:00Z,MAIN,UNKNOWN,1,,,CASH\n"    // row 6  unknown SKU
                + "R5,2025-10-05T09:00:00Z,MAIN,P-1,0,,,CASH\n"        // row 7  quantity 0
                + "R6,not-a-date,MAIN,P-1,1,,,CASH\n"                  // row 8  bad date
                + "R7,2025-10-07T09:00:00Z,MAIN,P-1,abc,,,CASH\n"      // row 9  bad quantity
                + "\n";                                                // blank line is ignored

        String body = upload(admin, csv, false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PARTIAL"))
                .andExpect(jsonPath("$.totalRows").value(8))
                .andExpect(jsonPath("$.successfulRows").value(3))
                .andExpect(jsonPath("$.failedRows").value(5))
                .andExpect(jsonPath("$.salesCreated").value(2))
                .andExpect(jsonPath("$.errors.length()").value(5))
                .andReturn().getResponse().getContentAsString();
        List<Integer> errorRows = JsonPath.read(body, "$.errors[*].rowNumber");
        assertThat(errorRows).containsExactlyInAnyOrder(5, 6, 7, 8, 9);
        long batchId = ((Number) JsonPath.read(body, "$.id")).longValue();

        // R1: 2 x 10.00 + 1 x 25.00 (price override) = 45.00, tax 6.75, total 51.75. R2: 10.00 + 1.50 = 11.50.
        String sales = getOk(admin, "/api/sales?storeId=" + store).andExpect(jsonPath("$.totalElements").value(2))
                .andReturn().getResponse().getContentAsString();
        List<Double> totals = JsonPath.read(sales, "$.content[*].totalAmount");
        assertThat(totals).containsExactlyInAnyOrder(51.75, 11.50);

        // Historical import with affectStock=false leaves stock untouched.
        getOk(admin, "/api/inventory").andExpect(jsonPath("$.totalElements").value(0));

        // The batch and its error report can be fetched again later.
        getOk(admin, "/api/imports/" + batchId)
                .andExpect(jsonPath("$.status").value("PARTIAL"))
                .andExpect(jsonPath("$.errors.length()").value(5))
                .andExpect(jsonPath("$.errors[0].rowNumber").value(5));
        getOk(admin, "/api/imports").andExpect(jsonPath("$.totalElements").value(1));
    }

    @Test
    void oneBadLineRejectsTheWholeSaleAndLinesMustAgree() throws Exception {
        String admin = newEnterpriseAdminToken("Import B", uniqueSlug("imb"));
        createStore(admin, "Main", "MAIN");
        createStore(admin, "Second", "SEC");
        createProduct(admin, "P-1", 10.00, 4.00);
        createProduct(admin, "P-2", 20.00, 8.00);

        String csv = HEADER
                + "G1,2025-10-01T08:00:00Z,MAIN,P-1,1,,,CASH\n"      // row 2  G1: second line has an unknown SKU
                + "G1,2025-10-01T08:00:00Z,MAIN,NOPE,1,,,CASH\n"     // row 3  -> whole sale rejected
                + "G2,2025-10-01T08:00:00Z,MAIN,P-1,1,,,CASH\n"      // row 4  G2: lines disagree about the store
                + "G2,2025-10-01T08:00:00Z,SEC,P-2,1,,,CASH\n"       // row 5
                + "G3,2025-10-01T08:00:00Z,MAIN,P-1,1,,,CASH\n"      // row 6  G3: same SKU twice
                + "G3,2025-10-01T08:00:00Z,MAIN,p-1,1,,,CASH\n"      // row 7
                + "G4,2025-10-01T08:00:00Z,MAIN,P-2,3,,,EFT\n";      // row 8  G4: fine

        upload(admin, csv, false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PARTIAL"))
                .andExpect(jsonPath("$.salesCreated").value(1))
                .andExpect(jsonPath("$.successfulRows").value(1))
                .andExpect(jsonPath("$.failedRows").value(6));
        getOk(admin, "/api/sales").andExpect(jsonPath("$.totalElements").value(1));
    }

    @Test
    void uploadingTheSameFileTwiceCannotDuplicateSales() throws Exception {
        String admin = newEnterpriseAdminToken("Import C", uniqueSlug("imc"));
        createStore(admin, "Main", "MAIN");
        createProduct(admin, "P-1", 10.00, 4.00);
        String csv = HEADER + "DUP-1,2025-10-01T08:00:00Z,MAIN,P-1,1,,,CASH\n";

        upload(admin, csv, false).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
        upload(admin, csv, false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.salesCreated").value(0))
                .andExpect(jsonPath("$.errors[0].message").value("Sale reference 'DUP-1' has already been imported."));
        getOk(admin, "/api/sales").andExpect(jsonPath("$.totalElements").value(1));
    }

    // ---------- stock behaviour ----------

    @Test
    void affectStockReducesStockAndRejectsSalesThatWouldOversellWhileHistoricalImportsDoNotTouchStock() throws Exception {
        String admin = newEnterpriseAdminToken("Import D", uniqueSlug("imd"));
        long store = createStore(admin, "Main", "MAIN");
        long p = createProduct(admin, "P-1", 10.00, 4.00);
        restock(admin, store, p, 5);

        // A1 takes 3 (stock 2 left); A2 wants 4 and is rejected for lack of stock.
        upload(admin, HEADER
                        + "A1,2025-10-01T08:00:00Z,MAIN,P-1,3,,,CASH\n"
                        + "A2,2025-10-02T08:00:00Z,MAIN,P-1,4,,,CASH\n", true)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PARTIAL"))
                .andExpect(jsonPath("$.salesCreated").value(1))
                .andExpect(jsonPath("$.errors[0].saleRef").value("A2"));
        assertThat(onHand(admin, store, p)).isEqualTo(2);

        // B1 is historical: recorded without touching stock.
        upload(admin, HEADER + "B1,2025-10-03T08:00:00Z,MAIN,P-1,1,,,CASH\n", false)
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
        assertThat(onHand(admin, store, p)).isEqualTo(2);

        // Voiding gives back only stock the sale actually took.
        String sales = getOk(admin, "/api/sales?size=10").andReturn().getResponse().getContentAsString();
        List<Integer> ids = JsonPath.read(sales, "$.content[*].id");          // newest sale (B1) first, then A1
        void_(admin, ids.get(0));
        assertThat(onHand(admin, store, p)).isEqualTo(2);                     // B1 never took stock: unchanged
        void_(admin, ids.get(1));
        assertThat(onHand(admin, store, p)).isEqualTo(5);                     // A1 took 3: returned
    }

    private void void_(String admin, long saleId) throws Exception {
        mvc.perform(post("/api/sales/" + saleId + "/void").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("reason", "test"))))
                .andExpect(status().isOk());
    }

    // ---------- file validation ----------

    @Test
    void unusableFilesAreRejectedBeforeAnythingIsCreated() throws Exception {
        String admin = newEnterpriseAdminToken("Import E", uniqueSlug("ime"));

        upload(admin, "", false).andExpect(status().isBadRequest());
        upload(admin, "sale_ref,sold_at,sku\nR1,2025-10-01,P-1\n", false)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("store_code")));
        upload(admin, "sale_ref,sold_at,store_code,sku,quantity\nR1,2025-10-01,MAIN,\"P-1,1\n", false)
                .andExpect(status().isBadRequest());

        getOk(admin, "/api/imports").andExpect(jsonPath("$.totalElements").value(0));
    }

    // ---------- permissions and isolation ----------

    @Test
    void managersImportIntoAssignedStoresOnlyAndSeeOnlyTheirOwnUploads() throws Exception {
        String slug = uniqueSlug("imf");
        String admin = newEnterpriseAdminToken("Import F", slug);
        long store1 = createStore(admin, "One", "S1");
        createStore(admin, "Two", "S2");
        createProduct(admin, "P-1", 10.00, 4.00);

        long managerId = createUser(admin, "manager@" + slug + ".example.com", "STORE_MANAGER");
        createUser(admin, "staff@" + slug + ".example.com", "STAFF");
        createUser(admin, "analyst@" + slug + ".example.com", "BUSINESS_ANALYST");
        assign(admin, store1, managerId);
        String manager = login("manager@" + slug + ".example.com", PASSWORD);
        String staff = login("staff@" + slug + ".example.com", PASSWORD);
        String analyst = login("analyst@" + slug + ".example.com", PASSWORD);

        String adminBatch = upload(admin, HEADER + "ADM-1,2025-10-01T08:00:00Z,S2,P-1,1,,,CASH\n", false)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        long adminBatchId = ((Number) JsonPath.read(adminBatch, "$.id")).longValue();

        // The manager can import for S1 but S2 is not theirs.
        upload(manager, HEADER
                        + "MGR-1,2025-10-01T08:00:00Z,S1,P-1,1,,,CASH\n"
                        + "MGR-2,2025-10-01T08:00:00Z,S2,P-1,1,,,CASH\n", false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PARTIAL"))
                .andExpect(jsonPath("$.salesCreated").value(1))
                .andExpect(jsonPath("$.errors[0].saleRef").value("MGR-2"));

        // Managers see their own uploads, not the administrator's.
        getOk(manager, "/api/imports").andExpect(jsonPath("$.totalElements").value(1));
        mvc.perform(get("/api/imports/" + adminBatchId).header(HttpHeaders.AUTHORIZATION, bearer(manager)))
                .andExpect(status().isNotFound());
        getOk(admin, "/api/imports").andExpect(jsonPath("$.totalElements").value(2));

        // Staff, analysts and platform administrators cannot import.
        upload(staff, HEADER, false).andExpect(status().isForbidden());
        upload(analyst, HEADER, false).andExpect(status().isForbidden());
        upload(platformToken(), HEADER, false).andExpect(status().isForbidden());
    }

    @Test
    void importsNeverTouchAnotherEnterprisesData() throws Exception {
        String adminA = newEnterpriseAdminToken("Import G", uniqueSlug("img"));
        String adminB = newEnterpriseAdminToken("Import H", uniqueSlug("imh"));
        createStore(adminA, "A Store", "SHARED");
        createProduct(adminA, "ONLY-A", 10.00, 4.00);
        createStore(adminB, "B Store", "BSTORE");
        String batchA = upload(adminA, HEADER + "X1,2025-10-01T08:00:00Z,SHARED,ONLY-A,1,,,CASH\n", false)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        long batchAId = ((Number) JsonPath.read(batchA, "$.id")).longValue();

        // B cannot use A's store code or A's SKU, and cannot read A's batch.
        upload(adminB, HEADER
                        + "Y1,2025-10-01T08:00:00Z,SHARED,ONLY-A,1,,,CASH\n"
                        + "Y2,2025-10-01T08:00:00Z,BSTORE,ONLY-A,1,,,CASH\n", false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.salesCreated").value(0));
        mvc.perform(get("/api/imports/" + batchAId).header(HttpHeaders.AUTHORIZATION, bearer(adminB)))
                .andExpect(status().isNotFound());
        getOk(adminB, "/api/sales").andExpect(jsonPath("$.totalElements").value(0));

        // The same external reference may be used by different enterprises independently.
        createProduct(adminB, "ONLY-A", 12.00, 5.00);
        upload(adminB, HEADER + "X1,2025-10-01T08:00:00Z,BSTORE,ONLY-A,1,,,CASH\n", false)
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
    }
}
