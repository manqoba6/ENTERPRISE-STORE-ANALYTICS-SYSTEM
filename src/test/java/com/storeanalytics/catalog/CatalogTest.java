package com.storeanalytics.catalog;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.storeanalytics.AbstractIntegrationTest;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

class CatalogTest extends AbstractIntegrationTest {

    // ---------- helpers ----------

    private long createCategory(String token, String name) throws Exception {
        return postForId("/api/categories", token, Map.of("name", name));
    }

    private long createProduct(String token, String sku, String name, long categoryId, double price, double cost) throws Exception {
        return postForId("/api/products", token,
                Map.of("sku", sku, "name", name, "categoryId", categoryId, "sellingPrice", price, "costPrice", cost));
    }

    // ---------- categories ----------

    @Test
    void categoriesAreTenantScopedAndNamesAreUniqueIgnoringCase() throws Exception {
        String adminA = newEnterpriseAdminToken("Catalog A", uniqueSlug("caa"));
        String adminB = newEnterpriseAdminToken("Catalog B", uniqueSlug("cab"));

        long drinks = createCategory(adminA, "Beverages");
        createCategory(adminA, "Bakery");

        // Same name in another case is a duplicate inside the enterprise, but fine in another enterprise.
        mvc.perform(post("/api/categories").header(HttpHeaders.AUTHORIZATION, bearer(adminA))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("name", "beverages"))))
                .andExpect(status().isConflict());
        createCategory(adminB, "Beverages");

        // Renaming onto an existing name conflicts.
        mvc.perform(put("/api/categories/" + drinks).header(HttpHeaders.AUTHORIZATION, bearer(adminA))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("name", "BAKERY"))))
                .andExpect(status().isConflict());

        // Other tenants cannot read, change or delete it: 404.
        mvc.perform(get("/api/categories/" + drinks).header(HttpHeaders.AUTHORIZATION, bearer(adminB)))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/categories/" + drinks).header(HttpHeaders.AUTHORIZATION, bearer(adminB)))
                .andExpect(status().isNotFound());

        mvc.perform(get("/api/categories").header(HttpHeaders.AUTHORIZATION, bearer(adminA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content[0].name").value("Bakery")); // default sort: name
    }

    @Test
    void categoryWithProductsCannotBeDeleted() throws Exception {
        String admin = newEnterpriseAdminToken("Catalog C", uniqueSlug("cac"));
        long used = createCategory(admin, "Used");
        long empty = createCategory(admin, "Empty");
        createProduct(admin, "ITEM-1", "Item", used, 10.0, 5.0);

        mvc.perform(delete("/api/categories/" + used).header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isConflict());
        mvc.perform(delete("/api/categories/" + empty).header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/categories/" + empty).header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isNotFound());
    }

    // ---------- products ----------

    @Test
    void skusAreUniquePerEnterpriseAndCategoriesMustBelongToTheSameEnterprise() throws Exception {
        String adminA = newEnterpriseAdminToken("Catalog D", uniqueSlug("cad"));
        String adminB = newEnterpriseAdminToken("Catalog E", uniqueSlug("cae"));
        long catA = createCategory(adminA, "Drinks");
        long catB = createCategory(adminB, "Drinks");

        long productA = createProduct(adminA, "abc-1", "Cola 500ml", catA, 12.5, 7.0);

        mvc.perform(get("/api/products/" + productA).header(HttpHeaders.AUTHORIZATION, bearer(adminA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sku").value("ABC-1"))          // stored upper-case
                .andExpect(jsonPath("$.categoryName").value("Drinks"))
                .andExpect(jsonPath("$.sellingPrice").value(12.5))
                .andExpect(jsonPath("$.active").value(true));

        // Duplicate SKU (case-insensitive) inside the enterprise: conflict. Same SKU elsewhere: fine.
        mvc.perform(post("/api/products").header(HttpHeaders.AUTHORIZATION, bearer(adminA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("sku", "ABC-1", "name", "Dup", "categoryId", catA, "sellingPrice", 1.0, "costPrice", 1.0))))
                .andExpect(status().isConflict());
        createProduct(adminB, "ABC-1", "Cola", catB, 12.5, 7.0);

        // A category from another enterprise is rejected.
        mvc.perform(post("/api/products").header(HttpHeaders.AUTHORIZATION, bearer(adminB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("sku", "NEW-1", "name", "Sneaky", "categoryId", catA, "sellingPrice", 1.0, "costPrice", 1.0))))
                .andExpect(status().isBadRequest());

        // Other tenants cannot read or edit the product.
        mvc.perform(get("/api/products/" + productA).header(HttpHeaders.AUTHORIZATION, bearer(adminB)))
                .andExpect(status().isNotFound());
        mvc.perform(put("/api/products/" + productA).header(HttpHeaders.AUTHORIZATION, bearer(adminB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "X", "categoryId", catB, "sellingPrice", 1.0, "costPrice", 1.0, "active", true))))
                .andExpect(status().isNotFound());
    }

    @Test
    void priceAndFieldValidationReturnsFieldErrors() throws Exception {
        String admin = newEnterpriseAdminToken("Catalog F", uniqueSlug("caf"));
        long cat = createCategory(admin, "Misc");

        mvc.perform(post("/api/products").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("sku", "bad sku!", "name", "", "categoryId", cat, "sellingPrice", -1.0, "costPrice", 1.234))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.sku").exists())
                .andExpect(jsonPath("$.errors.name").exists())
                .andExpect(jsonPath("$.errors.sellingPrice").exists())
                .andExpect(jsonPath("$.errors.costPrice").exists());
    }

    @Test
    void productCanBeUpdatedAndDeactivatedAndSkuIsPermanent() throws Exception {
        String admin = newEnterpriseAdminToken("Catalog G", uniqueSlug("cag"));
        long cat1 = createCategory(admin, "One");
        long cat2 = createCategory(admin, "Two");
        long id = createProduct(admin, "KEEP-ME", "Old name", cat1, 10.0, 4.0);

        mvc.perform(put("/api/products/" + id).header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "New name", "categoryId", cat2, "sellingPrice", 11.0, "costPrice", 4.5, "active", false))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sku").value("KEEP-ME"))
                .andExpect(jsonPath("$.name").value("New name"))
                .andExpect(jsonPath("$.categoryName").value("Two"))
                .andExpect(jsonPath("$.active").value(false));
    }

    // ---------- search ----------

    @Test
    void searchFiltersByTextCategoryAndActiveFlag() throws Exception {
        String admin = newEnterpriseAdminToken("Catalog H", uniqueSlug("cah"));
        long drinks = createCategory(admin, "Drinks");
        long bakery = createCategory(admin, "Bakery");
        createProduct(admin, "COKE-500", "Coca-Cola 500ml", drinks, 15.0, 9.0);
        createProduct(admin, "JUICE-1L", "Orange Juice 1L", drinks, 30.0, 20.0);
        long bread = createProduct(admin, "BREAD-1", "White Bread", bakery, 18.0, 10.0);

        search(admin, "?q=cola").andExpect(jsonPath("$.totalElements").value(1));
        search(admin, "?q=juice-1l").andExpect(jsonPath("$.totalElements").value(1)); // matches SKU too
        search(admin, "?categoryId=" + drinks).andExpect(jsonPath("$.totalElements").value(2));
        search(admin, "?q=bread&categoryId=" + drinks).andExpect(jsonPath("$.totalElements").value(0));
        search(admin, "").andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.content[0].name").value("Coca-Cola 500ml")); // default sort: name

        // Wildcard characters in the search text are treated literally.
        search(admin, "?q=%25").andExpect(jsonPath("$.totalElements").value(0));

        mvc.perform(put("/api/products/" + bread).header(HttpHeaders.AUTHORIZATION, bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "White Bread", "categoryId", bakery, "sellingPrice", 18.0, "costPrice", 10.0, "active", false))))
                .andExpect(status().isOk());
        search(admin, "?active=false").andExpect(jsonPath("$.totalElements").value(1));
        search(admin, "?active=true").andExpect(jsonPath("$.totalElements").value(2));

        // Paging and sorting work; unknown sort fields are a 400, not a 500.
        search(admin, "?size=2&page=1&sort=name,asc")
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.totalPages").value(2));
        mvc.perform(get("/api/products?sort=doesNotExist").header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void searchNeverReturnsOtherEnterprisesProducts() throws Exception {
        String adminA = newEnterpriseAdminToken("Catalog I", uniqueSlug("cai"));
        String adminB = newEnterpriseAdminToken("Catalog J", uniqueSlug("caj"));
        createProduct(adminA, "SHARED-1", "Shared Name", createCategory(adminA, "Cat"), 5.0, 2.0);

        search(adminB, "?q=shared").andExpect(jsonPath("$.totalElements").value(0));
        search(adminA, "?q=shared").andExpect(jsonPath("$.totalElements").value(1));
    }

    // ---------- roles ----------

    @Test
    void rolesFollowThePermissionMatrixAndStaffCannotSeeCostPrices() throws Exception {
        String slug = uniqueSlug("car");
        String admin = newEnterpriseAdminToken("Catalog K", slug);
        long cat = createCategory(admin, "Roles");
        long product = createProduct(admin, "ROLE-1", "Role Test", cat, 20.0, 8.0);

        createUser(admin, "staff@" + slug + ".example.com", "STAFF");
        createUser(admin, "manager@" + slug + ".example.com", "STORE_MANAGER");
        createUser(admin, "analyst@" + slug + ".example.com", "BUSINESS_ANALYST");
        String staff = login("staff@" + slug + ".example.com", PASSWORD);
        String manager = login("manager@" + slug + ".example.com", PASSWORD);
        String analyst = login("analyst@" + slug + ".example.com", PASSWORD);

        // Everyone in the enterprise can read the catalogue; managers and analysts see cost, staff do not.
        mvc.perform(get("/api/products/" + product).header(HttpHeaders.AUTHORIZATION, bearer(staff)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sellingPrice").value(20.0))
                .andExpect(jsonPath("$.costPrice").doesNotExist());
        mvc.perform(get("/api/products/" + product).header(HttpHeaders.AUTHORIZATION, bearer(manager)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.costPrice").value(8.0));
        mvc.perform(get("/api/products").header(HttpHeaders.AUTHORIZATION, bearer(analyst)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].costPrice").value(8.0));
        mvc.perform(get("/api/categories").header(HttpHeaders.AUTHORIZATION, bearer(staff)))
                .andExpect(status().isOk());

        // Only enterprise administrators may change the catalogue.
        for (String token : new String[] {staff, manager, analyst}) {
            mvc.perform(post("/api/categories").header(HttpHeaders.AUTHORIZATION, bearer(token))
                            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("name", "Nope"))))
                    .andExpect(status().isForbidden());
            mvc.perform(post("/api/products").header(HttpHeaders.AUTHORIZATION, bearer(token))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of("sku", "NOPE", "name", "Nope", "categoryId", cat, "sellingPrice", 1.0, "costPrice", 1.0))))
                    .andExpect(status().isForbidden());
            mvc.perform(put("/api/products/" + product).header(HttpHeaders.AUTHORIZATION, bearer(token))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of("name", "Nope", "categoryId", cat, "sellingPrice", 1.0, "costPrice", 1.0, "active", true))))
                    .andExpect(status().isForbidden());
        }

        // Platform administrators have no access to tenant catalogues.
        mvc.perform(get("/api/products").header(HttpHeaders.AUTHORIZATION, bearer(platformToken())))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/categories").header(HttpHeaders.AUTHORIZATION, bearer(platformToken())))
                .andExpect(status().isForbidden());
    }

    private org.springframework.test.web.servlet.ResultActions search(String token, String query) throws Exception {
        return mvc.perform(get("/api/products" + query).header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk());
    }
}
