package com.storeanalytics.reports;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.storeanalytics.AbstractIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;

/** Same fixed data set as the analytics tests (2025 sales imported with explicit dates). Johannesburg is UTC+2. */
class ReportTest extends AbstractIntegrationTest {

    // Local 1 March 00:00 to 1 April 00:00, so S4 (1 April) is outside the report.
    private static final String MARCH = "from=2025-02-28T22:00:00Z&to=2025-03-31T22:00:00Z";

    private static final String CSV = "sale_ref,sold_at,store_code,sku,quantity,unit_price,unit_cost,payment_method\n"
            + "S1,2025-03-03T08:00:00Z,MAIN,P-1,2,,,CASH\n"
            + "S1,2025-03-03T08:00:00Z,MAIN,P-2,1,,,CASH\n"
            + "S2,2025-03-04T09:00:00Z,MAIN,P-1,1,,,CARD\n"
            + "S3,2025-03-10T10:00:00Z,MAIN,P-2,4,,,CASH\n"
            + "S4,2025-04-01T10:00:00Z,MAIN,P-1,1,,,EFT\n"
            + "S5,2025-03-05T10:00:00Z,SEC,P-2,2,40.00,,CASH\n";

    private record Seed(long main, long sec) {
    }

    // ---------- helpers ----------

    private Seed seed(String admin) throws Exception {
        long main = createStore(admin, "Main", "MAIN");
        long sec = createStore(admin, "Second", "SEC");
        for (String[] p : new String[][] {{"P-1", "100.00", "60.00"}, {"P-2", "50.00", "20.00"}}) {
            long category = postForId("/api/categories", admin, Map.of("name", "Cat " + p[0]));
            postForId("/api/products", admin, Map.of("sku", p[0], "name", "Product " + p[0], "categoryId", category,
                    "sellingPrice", Double.parseDouble(p[1]), "costPrice", Double.parseDouble(p[2])));
        }
        MockMultipartFile file = new MockMultipartFile("file", "seed.csv", "text/csv", CSV.getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart("/api/imports/sales").file(file).param("affectStock", "false")
                        .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.salesCreated").value(5));
        return new Seed(main, sec);
    }

    private MockHttpServletResponse download(String token, String query) throws Exception {
        return mvc.perform(get("/api/reports/sales?" + query).header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk()).andReturn().getResponse();
    }

    private static String[] lines(MockHttpServletResponse response) throws Exception {
        return response.getContentAsString(StandardCharsets.UTF_8).split("\r\n");
    }

    private void assign(String admin, long storeId, long userId) throws Exception {
        mvc.perform(post("/api/stores/" + storeId + "/users").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("userId", userId))))
                .andExpect(status().isCreated());
    }

    // ---------- CSV ----------

    @Test
    void csvListsEverySaleOfThePeriodInLocalTimeOldestFirst() throws Exception {
        String admin = newEnterpriseAdminToken("Report A", uniqueSlug("rpa"));
        seed(admin);

        MockHttpServletResponse response = download(admin, MARCH + "&format=CSV");
        assertThat(response.getContentType()).startsWith("text/csv");
        assertThat(response.getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .contains("attachment").contains("sales-report-2025-03-01_to_2025-03-31.csv");

        String[] lines = lines(response);
        assertThat(lines).hasSize(5);   // header + S1, S2, S5, S3 (S4 is in April)
        assertThat(lines[0]).isEqualTo("\uFEFFsale_number,sold_at,store_code,status,payment_method,cashier,subtotal,discount,tax,total");
        assertThat(lines[1]).startsWith("MAIN-000001,2025-03-03 10:00:00,MAIN,COMPLETED,CASH,").endsWith(",250.00,0.00,37.50,287.50");
        assertThat(lines[2]).startsWith("MAIN-000002,2025-03-04 11:00:00,MAIN,COMPLETED,CARD,").endsWith(",100.00,0.00,15.00,115.00");
        assertThat(lines[3]).startsWith("SEC-000001,2025-03-05 12:00:00,SEC,COMPLETED,CASH,").endsWith(",80.00,0.00,12.00,92.00");
        assertThat(lines[4]).startsWith("MAIN-000003,2025-03-10 12:00:00,MAIN,COMPLETED,CASH,").endsWith(",200.00,0.00,30.00,230.00");
    }

    @Test
    void csvCanBeLimitedToOneStoreAndIncludesVoidedSalesWithTheirStatus() throws Exception {
        String admin = newEnterpriseAdminToken("Report B", uniqueSlug("rpb"));
        Seed seed = seed(admin);

        String[] sec = lines(download(admin, MARCH + "&format=CSV&storeId=" + seed.sec));
        assertThat(sec).hasSize(2);
        assertThat(sec[1]).startsWith("SEC-000001,");

        // Void S5 and it still appears in the list, marked VOIDED, so the list matches the sales ledger.
        String sales = mvc.perform(get("/api/sales?storeId=" + seed.sec).header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andReturn().getResponse().getContentAsString();
        long saleId = ((Number) com.jayway.jsonpath.JsonPath.read(sales, "$.content[0].id")).longValue();
        mvc.perform(post("/api/sales/" + saleId + "/void").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("reason", "test"))))
                .andExpect(status().isOk());
        assertThat(lines(download(admin, MARCH + "&format=CSV&storeId=" + seed.sec))[1]).contains(",SEC,VOIDED,");
    }

    // ---------- PDF ----------

    @Test
    void pdfReportIsAPdfDocument() throws Exception {
        String admin = newEnterpriseAdminToken("Report C", uniqueSlug("rpc"));
        seed(admin);

        MockHttpServletResponse response = download(admin, MARCH + "&format=PDF");
        assertThat(response.getContentType()).isEqualTo("application/pdf");
        assertThat(response.getHeader(HttpHeaders.CONTENT_DISPOSITION)).contains("sales-report-2025-03-01_to_2025-03-31.pdf");
        byte[] pdf = response.getContentAsByteArray();
        assertThat(new String(pdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        assertThat(pdf.length).isGreaterThan(1500);
        assertThat(new String(pdf, StandardCharsets.ISO_8859_1)).contains("%%EOF");

        // An empty period still produces a valid report.
        MockHttpServletResponse empty = download(admin, "from=2020-01-01T00:00:00Z&to=2020-02-01T00:00:00Z&format=PDF");
        assertThat(new String(empty.getContentAsByteArray(), 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
    }

    // ---------- permissions and isolation ----------

    @Test
    void reportsFollowStoreAssignments() throws Exception {
        String slug = uniqueSlug("rpd");
        String admin = newEnterpriseAdminToken("Report D", slug);
        Seed seed = seed(admin);
        long managerId = createUser(admin, "manager@" + slug + ".example.com", "STORE_MANAGER");
        createUser(admin, "nostore@" + slug + ".example.com", "STORE_MANAGER");
        createUser(admin, "staff@" + slug + ".example.com", "STAFF");
        assign(admin, seed.sec, managerId);
        String manager = login("manager@" + slug + ".example.com", PASSWORD);
        String noStore = login("nostore@" + slug + ".example.com", PASSWORD);
        String staff = login("staff@" + slug + ".example.com", PASSWORD);

        // The manager of SEC only gets SEC, in both formats; other stores look non-existent.
        String[] lines = lines(download(manager, MARCH + "&format=CSV"));
        assertThat(lines).hasSize(2);
        assertThat(lines[1]).startsWith("SEC-000001,");
        assertThat(download(manager, MARCH + "&format=PDF").getContentAsByteArray()).isNotEmpty();
        mvc.perform(get("/api/reports/sales?" + MARCH + "&storeId=" + seed.main).header(HttpHeaders.AUTHORIZATION, bearer(manager)))
                .andExpect(status().isNotFound());

        // No assigned store: an empty report, never someone else's sales.
        assertThat(lines(download(noStore, MARCH + "&format=CSV"))).hasSize(1);

        mvc.perform(get("/api/reports/sales").header(HttpHeaders.AUTHORIZATION, bearer(staff))).andExpect(status().isForbidden());
        mvc.perform(get("/api/reports/sales").header(HttpHeaders.AUTHORIZATION, bearer(platformToken()))).andExpect(status().isForbidden());
        mvc.perform(get("/api/reports/sales")).andExpect(status().isUnauthorized());
    }

    @Test
    void invalidRequestsAndOtherEnterprisesAreRejected() throws Exception {
        String adminA = newEnterpriseAdminToken("Report E", uniqueSlug("rpe"));
        String adminB = newEnterpriseAdminToken("Report F", uniqueSlug("rpf"));
        Seed seed = seed(adminA);

        mvc.perform(get("/api/reports/sales?format=XLS").header(HttpHeaders.AUTHORIZATION, bearer(adminA))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/reports/sales?from=2025-04-01T00:00:00Z&to=2025-03-01T00:00:00Z").header(HttpHeaders.AUTHORIZATION, bearer(adminA)))
                .andExpect(status().isBadRequest());

        assertThat(lines(download(adminB, MARCH + "&format=CSV"))).hasSize(1);
        mvc.perform(get("/api/reports/sales?" + MARCH + "&storeId=" + seed.main).header(HttpHeaders.AUTHORIZATION, bearer(adminB)))
                .andExpect(status().isNotFound());
    }
}
