package store.lupinwear.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MvcResult;
import store.lupinwear.catalog.api.CatalogDtos.CategoryRequest;
import store.lupinwear.catalog.api.CatalogDtos.ColorRequest;
import store.lupinwear.catalog.api.CatalogDtos.ImageRequest;
import store.lupinwear.catalog.api.CatalogDtos.InitialVariantStock;
import store.lupinwear.catalog.api.CatalogDtos.ProductRequest;
import store.lupinwear.support.IntegrationTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CatalogIT extends IntegrationTest {

    @Autowired
    JdbcClient jdbc;

    Cookie owner;
    String category;

    @BeforeEach
    void setUp() throws Exception {
        owner = ownerCookie();
        setDepartment("men", "ACTIVE");
        String name = "Cat " + UUID.randomUUID().toString().substring(0, 8);
        MvcResult created = mvc.perform(jsonPost("/api/v1/admin/categories",
                        new CategoryRequest("men", null, name, "فئة")).cookie(owner))
                .andExpect(status().isCreated()).andReturn();
        category = body(created).get("slug").asText();
    }

    @Test
    void draftIsHiddenUntilPublishedThenListedWithColoursAndStock() throws Exception {
        JsonNode created = create(request("Night Bomber", "2750.00", "2200.00", 3));
        String slug = created.get("slug").asText();
        long id = created.get("id").asLong();
        assertThat(created.get("variantIds")).hasSize(6); // 2 colours × 3 sizes

        mvc.perform(get("/api/v1/catalog/products/" + slug)).andExpect(status().isNotFound());

        publish(id);
        mvc.perform(get("/api/v1/catalog/products").param("department", "men").param("category", category))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].slug").value(slug))
                .andExpect(jsonPath("$.items[0].price").value(2750.00))
                .andExpect(jsonPath("$.items[0].salePrice").value(2200.00))
                .andExpect(jsonPath("$.items[0].discountPercent").value(20))
                .andExpect(jsonPath("$.items[0].inStock").value(true))
                .andExpect(jsonPath("$.items[0].lastPiece").value(false))
                .andExpect(jsonPath("$.items[0].colors.length()").value(2))
                .andExpect(jsonPath("$.items[0].colors[0].nameEn").value("Black"));

        // One piece left across every colour and size: the card says so.
        List<Long> variantIds = new java.util.ArrayList<>();
        created.get("variantIds").forEach(v -> variantIds.add(v.asLong()));
        jdbc.sql("update inventory set on_hand = 0 where variant_id in (:v)").param("v", variantIds).update();
        jdbc.sql("update inventory set on_hand = 1 where variant_id = :v").param("v", variantIds.get(0)).update();
        mvc.perform(get("/api/v1/catalog/products").param("department", "men").param("category", category))
                .andExpect(jsonPath("$.items[0].lastPiece").value(true));
        jdbc.sql("update inventory set on_hand = 3 where variant_id in (:v)").param("v", variantIds).update();

        mvc.perform(get("/api/v1/catalog/products/" + slug))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.colors[0].main").value(true))
                .andExpect(jsonPath("$.colors[0].images.length()").value(2))
                .andExpect(jsonPath("$.colors[0].variants.length()").value(3))
                .andExpect(jsonPath("$.colors[0].variants[0].sizeCode").value("S"))
                .andExpect(jsonPath("$.colors[0].variants[0].available").value(true))
                .andExpect(jsonPath("$.colors[0].variants[0].maxQuantity").value(3))
                .andExpect(jsonPath("$.category.slug").value(category));
    }

    @Test
    void oversizedFiltersAreRefusedAndOddPagingIsHarmless() throws Exception {
        String many = String.join(",", java.util.Collections.nCopies(21, "M"));
        mvc.perform(get("/api/v1/catalog/products").param("size", many))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_FILTER"));
        mvc.perform(get("/api/v1/catalog/products").param("color", "x".repeat(41)))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/catalog/products").param("page", "-5").param("pageSize", "100000"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/catalog/products").param("q", "' or 1=1; drop table products; --"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(0));
    }

    @Test
    void hidingTheDepartmentHidesItsProducts() throws Exception {
        JsonNode created = create(request("Hidden Dept Jacket", "1000.00", null, 1));
        publish(created.get("id").asLong());
        setDepartment("men", "COMING_SOON");

        mvc.perform(get("/api/v1/catalog/products/" + created.get("slug").asText())).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/catalog/departments"))
                .andExpect(jsonPath("$[?(@.slug=='men')].status").value("COMING_SOON"))
                .andExpect(jsonPath("$[?(@.slug=='men')].productCount").value(0));
    }

    @Test
    void aColourCanBeDeletedButNeverTheMainOneOneHeldForOrdersOrTheLast() throws Exception {
        JsonNode created = create(request("Colour Delete Jacket", "1500.00", null, 3));
        long id = created.get("id").asLong();
        String slug = created.get("slug").asText();
        publish(id);
        JsonNode colors = body(mvc.perform(get("/api/v1/admin/products/" + id).cookie(owner)).andReturn()).get("colors");
        long main = colors.get(0).get("id").asLong();
        long second = colors.get(1).get("id").asLong();
        String base = "/api/v1/admin/products/" + id + "/colors/";

        mvc.perform(delete(base + main).with(csrf()).cookie(owner))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MAIN_COLOR"));

        // Stock held for an order that has not shipped blocks the delete.
        long variant = jdbc.sql("select id from product_variants where color_id = :c limit 1").param("c", second)
                .query(Long.class).single();
        jdbc.sql("update inventory set reserved = 1 where variant_id = :v").param("v", variant).update();
        mvc.perform(delete(base + second).with(csrf()).cookie(owner))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COLOR_RESERVED"));
        jdbc.sql("update inventory set reserved = 0 where variant_id = :v").param("v", variant).update();

        mvc.perform(delete(base + second).with(csrf()).cookie(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.photos").isArray());
        mvc.perform(get("/api/v1/catalog/products/" + slug)).andExpect(jsonPath("$.colors.length()").value(1));
        assertThat(jdbc.sql("select count(*) from product_variants where color_id = :c").param("c", second)
                .query(Long.class).single()).isZero();

        mvc.perform(delete(base + main).with(csrf()).cookie(owner))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("LAST_COLOR"));
    }

    @Test
    void aColourCanBeRenamedReshadedAndMadeTheMainOne() throws Exception {
        JsonNode created = create(request("Colour Edit Jacket", "1500.00", null, 2));
        long id = created.get("id").asLong();
        String slug = created.get("slug").asText();
        publish(id);
        JsonNode colors = body(mvc.perform(get("/api/v1/admin/products/" + id).cookie(owner)).andReturn()).get("colors");
        assertThat(colors.get(0).get("main").asBoolean()).isTrue();
        long second = colors.get(1).get("id").asLong();
        String firstName = colors.get(0).get("nameEn").asText();

        mvc.perform(put("/api/v1/admin/products/" + id + "/colors/" + second).with(csrf()).cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nameEn\":\"Midnight\",\"nameAr\":\"كحلي غامق\",\"hex\":\"#191970\",\"main\":true}"))
                .andExpect(status().isNoContent());
        // The main colour is listed first for shoppers; exactly one colour is main.
        mvc.perform(get("/api/v1/catalog/products/" + slug))
                .andExpect(jsonPath("$.colors[0].nameEn").value("Midnight"))
                .andExpect(jsonPath("$.colors[0].hex").value("#191970"))
                .andExpect(jsonPath("$.colors[0].main").value(true))
                .andExpect(jsonPath("$.colors[1].main").value(false));

        mvc.perform(put("/api/v1/admin/products/" + id + "/colors/" + second).with(csrf()).cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nameEn\":\"" + firstName.toUpperCase() + "\",\"nameAr\":\"س\",\"hex\":\"#000000\",\"main\":false}"))
                .andExpect(status().isConflict());
        long other = create(request("Other Colour Jacket", "1000.00", null, 1)).get("id").asLong();
        mvc.perform(put("/api/v1/admin/products/" + other + "/colors/" + second).with(csrf()).cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nameEn\":\"Stolen\",\"nameAr\":\"س\",\"hex\":\"#000000\",\"main\":false}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void aColourCanBeAddedToAProductAlreadyOnSale() throws Exception {
        JsonNode created = create(request("Colour Later Jacket", "1500.00", null, 2));
        long id = created.get("id").asLong();
        String slug = created.get("slug").asText();
        publish(id);
        mvc.perform(get("/api/v1/admin/products/" + id).cookie(owner))
                .andExpect(jsonPath("$.sizes[0]").value("S"))
                .andExpect(jsonPath("$.sizes.length()").value(3));

        String body = "{\"nameEn\":\"Olive\",\"nameAr\":\"زيتي\",\"hex\":\"#556B2F\","
                + "\"images\":[{\"publicId\":\"lupin/test/olive\",\"url\":\"https://res.cloudinary.com/demo/olive.jpg\",\"altEn\":\"\",\"altAr\":\"\"}],"
                + "\"stockBySize\":{\"M\":4}}";
        mvc.perform(post("/api/v1/admin/products/" + id + "/colors").with(csrf()).cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.variantIds.length()").value(3));

        // Shoppers see the new colour straight away, with only the size that has stock available.
        mvc.perform(get("/api/v1/catalog/products/" + slug))
                .andExpect(jsonPath("$.colors.length()").value(3))
                .andExpect(jsonPath("$.colors[2].nameEn").value("Olive"))
                .andExpect(jsonPath("$.colors[2].main").value(false))
                .andExpect(jsonPath("$.colors[2].images.length()").value(1))
                .andExpect(jsonPath("$.colors[2].variants[?(@.sizeCode=='M')].maxQuantity").value(4))
                .andExpect(jsonPath("$.colors[2].variants[?(@.sizeCode=='S')].available").value(false));

        mvc.perform(post("/api/v1/admin/products/" + id + "/colors").with(csrf()).cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON).content(body.replace("Olive", "olive")))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/v1/admin/products/" + id + "/colors").with(csrf()).cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nameEn\":\"Sand\",\"nameAr\":\"رملي\",\"hex\":\"#C2B280\",\"stockBySize\":{\"XXL\":1}}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void aSizeCanBeAddedToAProductAlreadyOnSaleAndStockIsShownWhileEditing() throws Exception {
        JsonNode created = create(request("Size Later Hoodie", "900.00", null, 2));
        long id = created.get("id").asLong();
        String slug = created.get("slug").asText();
        publish(id);
        JsonNode detail = body(mvc.perform(get("/api/v1/admin/products/" + id).cookie(owner))
                .andExpect(jsonPath("$.variants.length()").value(6))
                .andExpect(jsonPath("$.variants[0].color").value("Black"))
                .andExpect(jsonPath("$.variants[0].sizeCode").value("S"))
                .andExpect(jsonPath("$.variants[0].onHand").value(2))
                .andReturn());
        long navy = detail.get("colors").get(1).get("id").asLong();

        mvc.perform(post("/api/v1/admin/products/" + id + "/sizes").with(csrf()).cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sizeCode\":\"xl\",\"stockByColor\":{\"" + navy + "\":3}}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.variantIds.length()").value(2));

        assertThat(stockFor(id, "Navy", "XL")).isEqualTo(3);
        assertThat(stockFor(id, "Black", "XL")).isZero();
        mvc.perform(get("/api/v1/admin/products/" + id).cookie(owner))
                .andExpect(jsonPath("$.sizes.length()").value(4))
                .andExpect(jsonPath("$.sizes[3]").value("XL"))
                .andExpect(jsonPath("$.variants.length()").value(8));
        // Shoppers see the new size straight away, available only where there is stock.
        mvc.perform(get("/api/v1/catalog/products/" + slug))
                .andExpect(jsonPath("$.colors[1].variants[?(@.sizeCode=='XL')].available").value(true))
                .andExpect(jsonPath("$.colors[0].variants[?(@.sizeCode=='XL')].available").value(false));

        mvc.perform(post("/api/v1/admin/products/" + id + "/sizes").with(csrf()).cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"sizeCode\":\"XL\"}"))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/v1/admin/products/" + id + "/sizes").with(csrf()).cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"sizeCode\":\"8-9Y\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/admin/products/" + id + "/sizes").with(csrf()).cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sizeCode\":\"XXL\",\"stockByColor\":{\"999999\":1}}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void staffArrangeTheShopAndSoldOutPiecesComeLast() throws Exception {
        long first = create(request("Arrange A", "900.00", null, 2)).get("id").asLong();
        long second = create(request("Arrange B", "900.00", null, 2)).get("id").asLong();
        long soldOut = create(request("Arrange C", "900.00", null, 0)).get("id").asLong();
        long fresh = create(request("Arrange D", "900.00", null, 2)).get("id").asLong();
        for (long id : List.of(first, second, soldOut, fresh)) {
            publish(id);
        }

        // Staff put C first, then B, then A; D is new and not arranged yet.
        mvc.perform(put("/api/v1/admin/products/order").with(csrf()).cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"productIds\":[" + soldOut + "," + second + "," + first + "]}"))
                .andExpect(status().isNoContent());

        // New pieces come first, then the arranged order; the sold-out piece drops to the end anyway.
        mvc.perform(get("/api/v1/catalog/products").param("department", "men").param("category", category))
                .andExpect(jsonPath("$.items[*].nameEn").value(org.hamcrest.Matchers.contains(
                        "Arrange D", "Arrange B", "Arrange A", "Arrange C")));

        mvc.perform(put("/api/v1/admin/products/order").with(csrf()).cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"productIds\":[" + first + "," + first + "]}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void aCategoryCanBeRenamedAndDeletedOnlyOnceItIsEmpty() throws Exception {
        String path = "/api/v1/admin/departments/men/categories/" + category;
        mvc.perform(put(path).with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nameEn\":\"Renamed\",\"nameAr\":\"اسم جديد\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/catalog/departments"))
                .andExpect(jsonPath("$[?(@.slug=='men')].categories[?(@.slug=='" + category + "')].nameEn").value("Renamed"));

        long product = create(request("Category Keeper", "1000.00", null, 1)).get("id").asLong();
        mvc.perform(delete(path).with(csrf()).cookie(owner))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATEGORY_NOT_EMPTY"));

        mvc.perform(delete("/api/v1/admin/products/" + product).with(csrf()).cookie(owner)).andExpect(status().isNoContent());
        mvc.perform(delete(path).with(csrf()).cookie(owner)).andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/catalog/departments"))
                .andExpect(jsonPath("$[?(@.slug=='men')].categories[?(@.slug=='" + category + "')]").isEmpty());
        mvc.perform(delete(path).with(csrf()).cookie(owner)).andExpect(status().isNotFound());
    }

    @Test
    void aHiddenDepartmentLeavesTheStoreButStaysInTheDashboard() throws Exception {
        setDepartment("kids", "HIDDEN");
        try {
            mvc.perform(get("/api/v1/catalog/departments"))
                    .andExpect(jsonPath("$[?(@.slug=='kids')]").isEmpty());
            mvc.perform(get("/api/v1/admin/departments").cookie(owner))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[?(@.slug=='kids')].status").value("HIDDEN"));
            mvc.perform(get("/api/v1/admin/departments")).andExpect(status().isUnauthorized());
        } finally {
            setDepartment("kids", "COMING_SOON");
        }
    }

    @Test
    void filtersBySaleSizeStockPriceAndSearch() throws Exception {
        long onSale = create(request("Filter Alpha", "2000.00", "1500.00", 2)).get("id").asLong();
        long fullPrice = create(request("Filter Beta", "3000.00", null, 0)).get("id").asLong();
        publish(onSale);
        publish(fullPrice);

        assertThat(total("sale", "true")).isEqualTo(1);
        assertThat(total("inStock", "true")).isEqualTo(1);
        assertThat(total("size", "M")).isEqualTo(1);         // only products with M actually in stock
        assertThat(total("minPrice", "2500")).isEqualTo(1);
        assertThat(total("maxPrice", "1600")).isEqualTo(1);
        assertThat(total("q", "beta")).isEqualTo(1);
        assertThat(total("q", "100%")).isZero();              // wildcards are escaped, not interpreted
        assertThat(total("color", "navy")).isEqualTo(2);

        MvcResult sorted = mvc.perform(get("/api/v1/catalog/products").param("category", category)
                .param("sort", "price_desc")).andReturn();
        assertThat(body(sorted).get("items").get(0).get("nameEn").asText()).isEqualTo("Filter Beta");
    }

    @Test
    void soldOutVariantIsReportedUnavailable() throws Exception {
        JsonNode created = create(request("Sold Out Size", "900.00", null, 1));
        publish(created.get("id").asLong());
        long variant = created.get("variantIds").get(0).asLong();

        mvc.perform(jsonPost("/api/v1/admin/inventory/" + variant + "/adjust", Map.of("delta", -1)).cookie(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.available").value(0));
        mvc.perform(get("/api/v1/catalog/products/" + created.get("slug").asText()))
                .andExpect(jsonPath("$.colors[0].variants[0].available").value(false))
                .andExpect(jsonPath("$.colors[0].variants[0].maxQuantity").value(0))
                .andExpect(jsonPath("$.colors[0].variants[1].available").value(true));
    }

    @Test
    void variantLookupReturnsServerPriceAndOmitsUnpublished() throws Exception {
        JsonNode live = create(request("Lookup Live", "2000.00", "1500.00", 30));
        JsonNode draft = create(request("Lookup Draft", "999.00", null, 5));
        publish(live.get("id").asLong());
        long liveVariant = live.get("variantIds").get(1).asLong();
        long draftVariant = draft.get("variantIds").get(0).asLong();

        mvc.perform(get("/api/v1/catalog/variants").param("ids", liveVariant + "," + draftVariant + ",999999999"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].variantId").value(liveVariant))
                .andExpect(jsonPath("$[0].unitPrice").value(1500.00))
                .andExpect(jsonPath("$[0].sizeCode").value("M"))
                .andExpect(jsonPath("$[0].colorEn").value("Black"))
                .andExpect(jsonPath("$[0].maxQuantity").value(10)); // capped: exact stock is not revealed
    }

    @Test
    void variantLookupRefusesMoreIdsThanABagCanHold() throws Exception {
        String fifty = java.util.stream.LongStream.rangeClosed(1, 50).mapToObj(Long::toString)
                .collect(java.util.stream.Collectors.joining(","));
        mvc.perform(get("/api/v1/catalog/variants").param("ids", fifty)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/catalog/variants").param("ids", fifty + ",51"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("TOO_MANY_IDS"));
    }

    @Test
    void stockCannotGoBelowReservedOrBelowZero() throws Exception {
        JsonNode created = create(request("Reserved Stock", "900.00", null, 5));
        long variant = created.get("variantIds").get(0).asLong();
        jdbc.sql("update inventory set reserved = 4 where variant_id = :v").param("v", variant).update();

        mvc.perform(jsonPost("/api/v1/admin/inventory/" + variant + "/adjust", Map.of("delta", -2)).cookie(owner))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("STOCK_BELOW_RESERVED"));
        mvc.perform(jsonPost("/api/v1/admin/inventory/" + variant + "/adjust", Map.of("delta", -1)).cookie(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.onHand").value(4));

        long movements = jdbc.sql("select count(*) from inventory_movements where variant_id = :v")
                .param("v", variant).query(Long.class).single();
        assertThat(movements).isEqualTo(2); // initial receive + one accepted adjustment
    }

    @Test
    void invalidProductsAreRejected() throws Exception {
        mvc.perform(jsonPost("/api/v1/admin/products", request("Bad Sale", "1000.00", "1000.00", 1)).cookie(owner))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("SALE_PRICE_TOO_HIGH"));

        List<ImageRequest> eleven = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            eleven.add(new ImageRequest("lupin/test/" + i, "https://res.cloudinary.com/demo/" + i + ".jpg", "", ""));
        }
        ProductRequest tooManyPhotos = new ProductRequest("Too Many Photos", "صور كثيرة", "men", category, "", "", "",
                "", "", "", null, null, new BigDecimal("1000.00"), null, "ADULT", List.of("M"),
                List.of(new ColorRequest("Black", "أسود", "#0B0B0C", true, eleven)), 1);
        mvc.perform(jsonPost("/api/v1/admin/products", tooManyPhotos).cookie(owner))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        ProductRequest noMain = new ProductRequest("No Main", "بدون", "men", category, "", "", "", "", "", "", null,
                null, new BigDecimal("1000.00"), null, "ADULT", List.of("M"),
                List.of(new ColorRequest("Black", "أسود", "#0B0B0C", false, List.of())), 1);
        mvc.perform(jsonPost("/api/v1/admin/products", noMain).cookie(owner))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MAIN_COLOUR_REQUIRED"));
    }

    @Test
    void productAcceptsPhotosUploadedToSameOriginMediaPath() throws Exception {
        String publicId = UUID.randomUUID() + ".webp";
        ProductRequest base = request("R2 Photo Product", "1000.00", null, 1);
        List<ColorRequest> colors = List.of(new ColorRequest("Black", "أسود", "#0B0B0C", true,
                List.of(new ImageRequest(publicId, "/media/" + publicId, "Front", "أمام"))));
        ProductRequest withUploadedPhoto = new ProductRequest(base.nameEn(), base.nameAr(), base.departmentSlug(),
                base.categorySlug(), base.descriptionEn(), base.descriptionAr(), base.fabricEn(), base.fabricAr(),
                base.fitEn(), base.fitAr(), base.brand(), base.badge(), base.price(), base.salePrice(), base.sizeGroup(),
                List.of("M"), colors, base.initialStockPerVariant());

        JsonNode created = create(withUploadedPhoto);
        String savedUrl = jdbc.sql("select url from product_images where public_id = :id")
                .param("id", publicId).query(String.class).single();

        assertThat(savedUrl).isEqualTo("/media/" + publicId);
        assertThat(created.path("id").asLong()).isPositive();
    }

    @Test
    void productStartsWithIndependentStockForEveryColorAndSize() throws Exception {
        ProductRequest base = request("Size Stock Product", "1000.00", null, 0);
        List<InitialVariantStock> stock = List.of(
                new InitialVariantStock(0, "S", 4), new InitialVariantStock(0, "M", 2),
                new InitialVariantStock(0, "L", 0), new InitialVariantStock(1, "S", 3),
                new InitialVariantStock(1, "M", 5), new InitialVariantStock(1, "L", 1));
        ProductRequest withStock = new ProductRequest(base.nameEn(), base.nameAr(), base.departmentSlug(),
                base.categorySlug(), base.descriptionEn(), base.descriptionAr(), base.fabricEn(), base.fabricAr(),
                base.fitEn(), base.fitAr(), base.brand(), base.badge(), null, null, base.price(), base.salePrice(),
                base.sizeGroup(), base.sizes(), base.colors(), 0, stock);

        long productId = create(withStock).path("id").asLong();

        assertThat(stockFor(productId, "Black", "S")).isEqualTo(4);
        assertThat(stockFor(productId, "Black", "M")).isEqualTo(2);
        assertThat(stockFor(productId, "Black", "L")).isZero();
        assertThat(stockFor(productId, "Navy", "S")).isEqualTo(3);
        assertThat(stockFor(productId, "Navy", "M")).isEqualTo(5);
        assertThat(stockFor(productId, "Navy", "L")).isEqualTo(1);
    }

    @Test
    void ownerCanWriteHisOwnLabelInBothLanguages() throws Exception {
        ProductRequest base = request("Custom Label Product", "1100.00", "800.00", 1);
        ProductRequest custom = new ProductRequest(base.nameEn(), base.nameAr(), base.departmentSlug(),
                base.categorySlug(), base.descriptionEn(), base.descriptionAr(), base.fabricEn(), base.fabricAr(),
                base.fitEn(), base.fitAr(), base.brand(), "CUSTOM", " Last pieces ", "آخر قطع", base.price(),
                base.salePrice(), base.sizeGroup(), base.sizes(), base.colors(), 1, List.of());
        long id = create(custom).path("id").asLong();
        String saved = jdbc.sql("select badge || '|' || badge_en || '|' || badge_ar from products where id = :id")
                .param("id", id).query(String.class).single();
        assertThat(saved).isEqualTo("CUSTOM|Last pieces|آخر قطع");

        ProductRequest missingArabic = new ProductRequest("No Arabic Label", "منتج", "men", category, "", "", "",
                "", "", "", null, "CUSTOM", "Hot", " ", new BigDecimal("1000.00"), null, "ADULT", List.of("M"),
                base.colors(), 1, List.of());
        mvc.perform(jsonPost("/api/v1/admin/products", missingArabic).cookie(owner))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("BADGE_TEXT_REQUIRED"));

        ProductRequest sale = new ProductRequest("Sale Label Product", "منتج", "men", category, "", "", "", "", "",
                "", null, "SALE", "ignored", "ignored", new BigDecimal("1000.00"), null, "ADULT", List.of("M"),
                base.colors(), 1, List.of());
        long saleId = create(sale).path("id").asLong();
        String saleRow = jdbc.sql("select badge || '|' || coalesce(badge_en, '-') from products where id = :id")
                .param("id", saleId).query(String.class).single();
        assertThat(saleRow).isEqualTo("SALE|-");
    }

    @Test
    void sameNameGetsAUniqueSlugAndWritesAnAuditRow() throws Exception {
        String a = create(request("Twin Jacket", "1000.00", null, 1)).get("slug").asText();
        String b = create(request("Twin Jacket", "1000.00", null, 1)).get("slug").asText();
        assertThat(a).isNotEqualTo(b);
        long audits = jdbc.sql("select count(*) from audit_logs where action = 'PRODUCT_CREATE' and detail->>'slug' in (:a, :b)")
                .param("a", a).param("b", b).query(Long.class).single();
        assertThat(audits).isEqualTo(2);
    }

    @Test
    void staffSetASizeChartThatCustomersSeeOnTheProduct() throws Exception {
        JsonNode created = create(request("Chart Hoodie", "900.00", null, 2));
        long id = created.get("id").asLong();
        String slug = created.get("slug").asText();
        publish(id);
        Map<String, Object> chart = Map.of("kind", "BODY", "noteEn", "Runs one size large.", "noteAr", "بييجي أكبر بمقاس.",
                "rows", List.of(Map.of("labelEn", "Chest", "labelAr", "الصدر",
                        "values", Map.of("S", "86-94", "M", "94-102", "L", "102-110"))));

        Cookie customer = cookie(register(uniqueEmail()), store.lupinwear.security.AuthCookies.ACCESS);
        mvc.perform(put("/api/v1/admin/products/" + id + "/size-guide").with(csrf()).cookie(customer)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(chart)))
                .andExpect(status().isForbidden());

        // A size the product is not sold in is refused.
        Map<String, Object> wrong = Map.of("kind", "BODY", "rows", List.of(Map.of("labelEn", "Chest",
                "labelAr", "الصدر", "values", Map.of("XXL", "118-126"))));
        mvc.perform(put("/api/v1/admin/products/" + id + "/size-guide").with(csrf()).cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(wrong)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("SIZE_NOT_SOLD"));

        mvc.perform(put("/api/v1/admin/products/" + id + "/size-guide").with(csrf()).cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(chart)))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/catalog/products/" + slug))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sizeGuide.kind").value("BODY"))
                .andExpect(jsonPath("$.sizeGuide.rows[0].labelAr").value("الصدر"))
                .andExpect(jsonPath("$.sizeGuide.rows[0].values.M").value("94-102"))
                .andExpect(jsonPath("$.sizeGuide.noteEn").value("Runs one size large."));
        mvc.perform(get("/api/v1/admin/products/" + id).cookie(owner))
                .andExpect(jsonPath("$.sizeGuide.rows[0].values.L").value("102-110"));

        mvc.perform(delete("/api/v1/admin/products/" + id + "/size-guide").with(csrf()).cookie(owner))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/catalog/products/" + slug)).andExpect(jsonPath("$.sizeGuide").doesNotExist());
    }

    private ProductRequest request(String name, String price, String salePrice, int stock) {
        List<ImageRequest> photos = List.of(
                new ImageRequest("lupin/test/a", "https://res.cloudinary.com/demo/a.jpg", "Front", "أمام"),
                new ImageRequest("lupin/test/b", "https://res.cloudinary.com/demo/b.jpg", "Back", "خلف"));
        return new ProductRequest(name, "منتج تجريبي", "men", category, "Description", "وصف", "Nylon", "نايلون",
                "Regular", "عادي", null, null, new BigDecimal(price), salePrice == null ? null : new BigDecimal(salePrice),
                "ADULT", List.of("S", "M", "L"),
                List.of(new ColorRequest("Black", "أسود", "#0B0B0C", true, photos),
                        new ColorRequest("Navy", "كحلي", "#16213A", false, List.of())),
                stock);
    }

    private JsonNode create(ProductRequest request) throws Exception {
        return body(mvc.perform(jsonPost("/api/v1/admin/products", request).cookie(owner))
                .andExpect(status().isCreated()).andReturn());
    }

    private int stockFor(long productId, String color, String size) {
        return jdbc.sql("""
                select i.on_hand from inventory i
                join product_variants v on v.id = i.variant_id
                join product_colors c on c.id = v.color_id
                join sizes s on s.id = v.size_id
                where v.product_id = :product and c.name_en = :color and s.code = :size
                """).param("product", productId).param("color", color).param("size", size)
                .query(Integer.class).single();
    }

    private void publish(long id) throws Exception {
        mvc.perform(patch("/api/v1/admin/products/" + id + "/status").with(csrf()).cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ACTIVE\"}"))
                .andExpect(status().isNoContent());
    }

    private void setDepartment(String slug, String status) throws Exception {
        mvc.perform(patch("/api/v1/admin/departments/" + slug).with(csrf()).cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"" + status + "\"}"))
                .andExpect(status().isNoContent());
    }

    private long total(String param, String value) throws Exception {
        MvcResult result = mvc.perform(get("/api/v1/catalog/products").param("category", category).param(param, value))
                .andExpect(status().isOk()).andReturn();
        return body(result).get("total").asLong();
    }
}
