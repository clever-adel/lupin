package store.lupinwear.checkout;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import store.lupinwear.cart.CartService;
import store.lupinwear.catalog.api.CatalogDtos.CategoryRequest;
import store.lupinwear.catalog.api.CatalogDtos.ColorRequest;
import store.lupinwear.catalog.api.CatalogDtos.ProductRequest;
import store.lupinwear.order.OrderService;
import store.lupinwear.order.OrderService.PlaceOrderRequest;
import store.lupinwear.security.AuthCookies;
import store.lupinwear.shared.ApiException;
import store.lupinwear.support.IntegrationTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Cart → quote → order → cancel → undo, against a real PostgreSQL. */
class CheckoutIT extends IntegrationTest {

    static final int CAIRO = 1;
    static final int GIZA = 2;
    static final int ALEXANDRIA = 3;

    @Autowired
    JdbcClient jdbc;
    @Autowired
    OrderService orderService;
    @Autowired
    CartService cartService;

    Cookie owner;
    String category;
    long categoryId;
    int optionId;

    @BeforeEach
    void setUp() throws Exception {
        owner = ownerCookie();
        mvc.perform(patch("/api/v1/admin/departments/men").with(csrf()).cookie(owner)
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ACTIVE\"}"))
                .andExpect(status().isNoContent());
        String name = "Checkout " + UUID.randomUUID().toString().substring(0, 8);
        category = body(mvc.perform(jsonPost("/api/v1/admin/categories",
                new CategoryRequest("men", null, name, "فئة")).cookie(owner))
                .andExpect(status().isCreated()).andReturn()).get("slug").asText();
        categoryId = jdbc.sql("select id from categories where slug = :s").param("s", category)
                .query(Long.class).single();

        // Shared database: start every test from a known pricing state.
        jdbc.sql("update promotions set active = false").update();
        setting("payment_methods", "COD", "true");
        setting("payment_methods", "CARD", "false");
        setting("checkout", "freeDeliveryThreshold", "null");
        setting("checkout", "codMaxTotal", "null");

        // Standard delivery: 60 in Cairo, 85 in Giza, not offered anywhere else.
        optionId = jdbc.sql("""
                insert into delivery_options (code, type, name_en, name_ar, estimate_en, estimate_ar, fee, active)
                values (:code, 'STANDARD', 'Standard', 'عادي', '2-4 days', '٢-٤ أيام', 60, true) returning id
                """).param("code", "std-" + UUID.randomUUID().toString().substring(0, 8))
                .query(Integer.class).single();
        jdbc.sql("insert into delivery_option_governorates values (:o, :g, null), (:o, :g2, 85)")
                .param("o", optionId).param("g", CAIRO).param("g2", GIZA).update();
    }

    @Test
    void automaticBundleMatchesGuestPreviewAndCheckout() throws Exception {
        long hoodie = product("Hoodie", "1000.00", "800.00", 10);
        long other = product("Other", "200.00", null, 10);
        long productId = jdbc.sql("select product_id from product_variants where id = :id")
                .param("id", hoodie).query(Long.class).single();
        mvc.perform(jsonPost("/api/v1/admin/promotions", Map.of(
                "nameEn", "Hoodies", "nameAr", "هوديز", "automatic", true, "active", true,
                "type", "BUY_X_GET_Y", "buyQty", 2, "freeQty", 1,
                "scope", "PRODUCT", "targetIds", List.of(productId))).cookie(owner))
                .andExpect(status().isCreated());
        Customer customer = customer();
        setQuantity(customer, hoodie, 2).andExpect(status().isOk());
        setQuantity(customer, other, 1).andExpect(status().isOk());
        quote(customer, CAIRO, null).andExpect(jsonPath("$.discount").value(0));
        setQuantity(customer, hoodie, 6).andExpect(status().isOk());
        mvc.perform(get("/api/v1/catalog/bag-preview").param("ids", hoodie + "," + other)
                        .param("quantities", "6,1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.discount").value(1600.00));
        quote(customer, CAIRO, null)
                .andExpect(jsonPath("$.discount").value(1600.00))
                .andExpect(jsonPath("$.freeUnits").value(2))
                .andExpect(jsonPath("$.discountLabelEn").value("Hoodies"))
                .andExpect(jsonPath("$.total").value(3460.00));
    }

    @Test
    void timedAutomaticOfferIsAnnouncedAndChargedUntilItEnds() throws Exception {
        long hoodie = product("Flash Hoodie", "900.00", "690.00", 10);
        product("Flash Other", "200.00", null, 10);
        long productId = jdbc.sql("select product_id from product_variants where id = :id")
                .param("id", hoodie).query(Long.class).single();
        String slug = jdbc.sql("select slug from products where id = :id").param("id", productId)
                .query(String.class).single();
        java.time.Instant now = clock.instant();
        Map<String, Object> offer = new java.util.HashMap<>(Map.of(
                "nameEn", "48 hours", "nameAr", "٤٨ ساعة", "automatic", true, "active", true, "type", "PERCENT",
                "value", 10, "scope", "PRODUCT", "targetIds", List.of(productId)));
        offer.put("startsAt", now.minusSeconds(1).toString());
        offer.put("endsAt", now.plus(Duration.ofHours(48)).toString());
        long id = body(mvc.perform(jsonPost("/api/v1/admin/promotions", offer).cookie(owner))
                .andExpect(status().isCreated()).andReturn()).get("id").asLong();
        Customer customer = customer();
        setQuantity(customer, hoodie, 1).andExpect(status().isOk());

        mvc.perform(get("/api/v1/content/site"))
                .andExpect(jsonPath("$.flashOffers[0].nameEn").value("48 hours"))
                .andExpect(jsonPath("$.flashOffers[0].productSlugs.length()").value(1))
                .andExpect(jsonPath("$.flashOffers[0].productSlugs[0]").value(slug));
        quote(customer, CAIRO, null).andExpect(jsonPath("$.discount").value(69.00));

        // An end further away than three days is an ordinary offer: charged, not counted down.
        jdbc.sql("update promotions set ends_at = ends_at + interval '5 days' where id = :id").param("id", id).update();
        mvc.perform(get("/api/v1/content/site")).andExpect(jsonPath("$.flashOffers.length()").value(0));
        quote(customer, CAIRO, null).andExpect(jsonPath("$.discount").value(69.00));

        // Time is up: gone from the store and from the total, with nothing to switch off by hand.
        jdbc.sql("update promotions set ends_at = :now where id = :id")
                .param("now", java.time.OffsetDateTime.ofInstant(now, java.time.ZoneOffset.UTC)).param("id", id).update();
        mvc.perform(get("/api/v1/content/site")).andExpect(jsonPath("$.flashOffers.length()").value(0));
        quote(customer, CAIRO, null).andExpect(jsonPath("$.discount").value(0));
    }

    @Test
    void setPricesAddUpInOneOrderAndBeatASmallerOffer() throws Exception {
        long hoodie = product("Set Hoodie", "900.00", "690.00", 10);
        long crew = product("Set Crew", "700.00", "490.00", 10);
        long pants = product("Set Pants", "900.00", "720.00", 10);
        long jacket = product("Set Jacket", "1500.00", "1200.00", 10);
        String end = clock.instant().plus(Duration.ofHours(48)).toString();
        setOffer("Set A", 1299, end, hoodie, crew, pants);
        setOffer("Set B", 1499, end, jacket, crew);
        mvc.perform(jsonPost("/api/v1/admin/promotions", Map.of("nameEn", "Bad", "nameAr", "خطأ", "automatic", true,
                "active", true, "type", "SET_PRICE", "value", 500, "scope", "ALL")).cookie(owner))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/content/site")).andExpect(jsonPath("$.flashOffers.length()").value(2));

        Customer customer = customer();
        setQuantity(customer, hoodie, 1).andExpect(status().isOk());
        setQuantity(customer, crew, 1).andExpect(status().isOk());
        quote(customer, CAIRO, null).andExpect(jsonPath("$.discount").value(0));
        setQuantity(customer, pants, 1).andExpect(status().isOk());
        quote(customer, CAIRO, null).andExpect(jsonPath("$.discount").value(601.00))
                .andExpect(jsonPath("$.discountLabelEn").value("Set A"))
                .andExpect(jsonPath("$.total").value(1359.00)); // 1299 + 60 delivery

        // The crew is in both sets: one crew completes one set, two complete both.
        setQuantity(customer, jacket, 1).andExpect(status().isOk());
        quote(customer, CAIRO, null).andExpect(jsonPath("$.discount").value(601.00));
        setQuantity(customer, crew, 2).andExpect(status().isOk());
        quote(customer, CAIRO, null).andExpect(jsonPath("$.discount").value(792.00))
                .andExpect(jsonPath("$.discountLabelEn").value("Set A + Set B"));
        mvc.perform(get("/api/v1/catalog/bag-preview")
                        .param("ids", hoodie + "," + crew + "," + pants + "," + jacket).param("quantities", "1,2,1,1"))
                .andExpect(jsonPath("$.discount").value(792.00));
    }

    @Test
    void setWithAPlaceForAnyProductOfACategory() throws Exception {
        long first = product("Choice One", "900.00", "690.00", 10);
        long second = product("Choice Two", "900.00", "690.00", 10);
        long third = product("Choice Three", "1250.00", "1000.00", 10);
        Map<String, Object> offer = new java.util.HashMap<>(Map.of("nameEn", "Any two", "nameAr", "أي اتنين",
                "automatic", true, "active", true, "type", "SET_PRICE", "value", 999, "scope", "ALL",
                "endsAt", clock.instant().plus(Duration.ofHours(48)).toString(),
                "setPieces", List.of(Map.of("categoryId", categoryId), Map.of("categoryId", categoryId))));
        long id = body(mvc.perform(jsonPost("/api/v1/admin/promotions", offer).cookie(owner))
                .andExpect(status().isCreated()).andReturn()).get("id").asLong();
        mvc.perform(get("/api/v1/content/site"))
                .andExpect(jsonPath("$.flashOffers[0].setPieces.length()").value(2))
                .andExpect(jsonPath("$.flashOffers[0].setPieces[0].length()").value(3))
                .andExpect(jsonPath("$.flashOffers[0].productSlugs.length()").value(3));
        mvc.perform(get("/api/v1/admin/promotions").cookie(owner))
                .andExpect(jsonPath("$[?(@.id == " + id + ")].setPieces[1].categoryId").value((int) categoryId));

        Customer customer = customer();
        setQuantity(customer, first, 1).andExpect(status().isOk());
        quote(customer, CAIRO, null).andExpect(jsonPath("$.discount").value(0));
        setQuantity(customer, second, 1).andExpect(status().isOk());
        quote(customer, CAIRO, null).andExpect(jsonPath("$.discount").value(381.00));
        // The dearest pair goes in the set: 1000 + 690 - 999.
        setQuantity(customer, third, 1).andExpect(status().isOk());
        quote(customer, CAIRO, null).andExpect(jsonPath("$.discount").value(691.00));

        offer.put("setPieces", List.of(Map.of("categoryId", categoryId), Map.of("productIds", List.of(999_999_999L))));
        mvc.perform(jsonPost("/api/v1/admin/promotions", offer).cookie(owner)).andExpect(status().isBadRequest());
    }

    private void setOffer(String name, int price, String endsAt, long... variants) throws Exception {
        List<Long> products = java.util.Arrays.stream(variants).mapToObj(v -> jdbc
                .sql("select product_id from product_variants where id = :id").param("id", v).query(Long.class).single())
                .toList();
        mvc.perform(jsonPost("/api/v1/admin/promotions", Map.of("nameEn", name, "nameAr", "طقم", "automatic", true,
                "active", true, "type", "SET_PRICE", "value", price, "scope", "ALL", "setPieces",
                products.stream().map(p -> Map.of("productIds", List.of(p))).toList(),
                "endsAt", endsAt)).cookie(owner)).andExpect(status().isCreated());
    }

    @Test
    void bagUsesServerPricesAndRespectsStock() throws Exception {
        long variant = product("Bag Jacket", "1000.00", "800.00", 3);
        Customer customer = customer();

        setQuantity(customer, variant, 2)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(2))
                .andExpect(jsonPath("$.lines[0].unitPrice").value(800.00))
                .andExpect(jsonPath("$.subtotal").value(1600.00));
        setQuantity(customer, variant, 4)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"));
        setQuantity(customer, variant, 11).andExpect(status().isBadRequest());

        // Guest bag merged after sign-in: quantities add up but never beyond stock; unknown items are dropped.
        mvc.perform(jsonPost("/api/v1/cart/merge", Map.of("items", List.of(
                        Map.of("variantId", variant, "quantity", 5), Map.of("variantId", 999999999, "quantity", 1))))
                        .cookie(customer.cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines.length()").value(1))
                .andExpect(jsonPath("$.lines[0].quantity").value(3));

        mvc.perform(get("/api/v1/cart")).andExpect(status().isUnauthorized());
    }

    @Test
    void quoteAppliesTheBestSingleDiscountAndDeliveryRules() throws Exception {
        long variant = product("Quote Jacket", "1000.00", null, 10);
        Customer customer = customer();
        setQuantity(customer, variant, 2).andExpect(status().isOk());

        quote(customer, CAIRO, null)
                .andExpect(jsonPath("$.subtotal").value(2000.00))
                .andExpect(jsonPath("$.discount").value(0.00))
                .andExpect(jsonPath("$.delivery.fee").value(60.00))
                .andExpect(jsonPath("$.total").value(2060.00))
                .andExpect(jsonPath("$.readyToOrder").value(true));
        quote(customer, GIZA, null).andExpect(jsonPath("$.delivery.fee").value(85.00));
        quote(customer, ALEXANDRIA, null)
                .andExpect(jsonPath("$.issues[0].code").value("DELIVERY_UNAVAILABLE"))
                .andExpect(jsonPath("$.readyToOrder").value(false));

        promotion("Ten percent", true, "PERCENT", "10", null);          // automatic: 200 off
        String big = promotion("Big code", false, "FIXED", "300", 1);    // code: 300 off
        String small = promotion("Small code", false, "FIXED", "100", 1);

        quote(customer, CAIRO, null)
                .andExpect(jsonPath("$.discount").value(200.00))
                .andExpect(jsonPath("$.discountLabelEn").value("Ten percent"))
                .andExpect(jsonPath("$.total").value(1860.00));
        quote(customer, CAIRO, big)
                .andExpect(jsonPath("$.discount").value(300.00))
                .andExpect(jsonPath("$.promo.applied").value(true))
                .andExpect(jsonPath("$.total").value(1760.00));
        quote(customer, CAIRO, small)
                .andExpect(jsonPath("$.discount").value(200.00))
                .andExpect(jsonPath("$.promo.applied").value(false))
                .andExpect(jsonPath("$.promo.reason").value("BETTER_OFFER_APPLIED"));
        quote(customer, CAIRO, "NO-SUCH-CODE")
                .andExpect(jsonPath("$.promo.reason").value("NOT_FOUND"))
                .andExpect(jsonPath("$.total").value(1860.00));

        // Threshold is compared with the subtotal after discount (1800).
        setting("checkout", "freeDeliveryThreshold", "1800");
        quote(customer, CAIRO, null)
                .andExpect(jsonPath("$.delivery.free").value(true))
                .andExpect(jsonPath("$.delivery.listFee").value(60.00))
                .andExpect(jsonPath("$.total").value(1800.00));
        setting("checkout", "freeDeliveryThreshold", "1801");
        quote(customer, CAIRO, null).andExpect(jsonPath("$.delivery.free").value(false));
    }

    @Autowired
    store.lupinwear.support.IntegrationTest.FakeMeta meta;

    @Test
    void tiktokPixelAndGoogleAnalyticsIdsAreSetByTheOwnerAndShownToTheStore() throws Exception {
        // Wrong shapes are refused.
        mvc.perform(put("/api/v1/admin/settings/tracking").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tiktokPixelId\":\"<script>\"}").cookie(owner))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/v1/admin/settings/tracking").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ga4MeasurementId\":\"UA-12345-1\"}").cookie(owner))
                .andExpect(status().isBadRequest());
        // Spaces trimmed and letters upper-cased.
        mvc.perform(put("/api/v1/admin/settings/tracking").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tiktokPixelId\":\" c4abcdef1234567890ab \",\"ga4MeasurementId\":\"g-abc123xyz\"}")
                        .cookie(owner))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/content/site"))
                .andExpect(jsonPath("$.tiktokPixelId").value("C4ABCDEF1234567890AB"))
                .andExpect(jsonPath("$.ga4MeasurementId").value("G-ABC123XYZ"));
        // Empty = off.
        mvc.perform(put("/api/v1/admin/settings/tracking").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tiktokPixelId\":\"\",\"ga4MeasurementId\":\"\"}").cookie(owner))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/content/site"))
                .andExpect(jsonPath("$.tiktokPixelId").doesNotExist())
                .andExpect(jsonPath("$.ga4MeasurementId").doesNotExist());

        // Domain verification codes: only the code itself, shown to the store so it can put them in the page head.
        mvc.perform(put("/api/v1/admin/settings/tracking").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"metaDomainVerification\":\"<meta content=x>\"}").cookie(owner))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/v1/admin/settings/tracking").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"metaDomainVerification\":\" abc123def456ghi789 \",\"googleSiteVerification\":\"Abc_123-xyz7890\"}")
                        .cookie(owner))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/content/site"))
                .andExpect(jsonPath("$.metaDomainVerification").value("abc123def456ghi789"))
                .andExpect(jsonPath("$.googleSiteVerification").value("Abc_123-xyz7890"));
        mvc.perform(put("/api/v1/admin/settings/tracking").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"metaDomainVerification\":\"\",\"googleSiteVerification\":\"\"}").cookie(owner))
                .andExpect(status().isOk());
    }

    @Test
    @SuppressWarnings("unchecked")
    void eachOrderIsSentToMetaAsOnePurchaseWithHashedCustomerDetails() throws Exception {
        long variant = product("Pixel Jacket", "1000.00", null, 5);
        Customer customer = customer();
        meta.sent.clear();
        setting("tracking", "metaPixelId", "\"\"");
        setQuantity(customer, variant, 1).andExpect(status().isOk());
        // No Pixel ID yet: the site shows no Pixel and nothing goes to Meta.
        mvc.perform(get("/api/v1/content/site")).andExpect(jsonPath("$.metaPixelId").doesNotExist());
        place(customer, request(null, "1060.00", "key-" + UUID.randomUUID())).andExpect(status().isCreated());
        Thread.sleep(300);
        assertThat(meta.sent).isEmpty();

        // Only the owner sets it, and only as Meta's number.
        mvc.perform(put("/api/v1/admin/settings/tracking").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"metaPixelId\":\"fbq(1)\"}").cookie(owner))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/v1/admin/settings/tracking").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"metaPixelId\":\" 123456789012345 \"}").cookie(owner))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/content/site")).andExpect(jsonPath("$.metaPixelId").value("123456789012345"));

        setQuantity(customer, variant, 2).andExpect(status().isOk());
        PlaceOrderRequest request = request(null, "2060.00", "key-" + UUID.randomUUID());
        String reference = body(mvc.perform(jsonPost("/api/v1/orders", request)
                        .cookie(customer.cookie, new Cookie("_fbp", "fb.1.1700000000000.123456789"))
                        .header("X-Forwarded-For", "41.33.10.20").header("User-Agent", "TestPhone/1.0"))
                .andExpect(status().isCreated()).andReturn()).get("reference").asText();

        var sent = meta.sent.poll(5, java.util.concurrent.TimeUnit.SECONDS);
        assertThat(sent).isNotNull();
        assertThat(sent.pixelId()).isEqualTo("123456789012345");
        var event = ((List<Map<String, Object>>) sent.payload().get("data")).get(0);
        assertThat(event).containsEntry("event_name", "Purchase").containsEntry("event_id", "purchase-" + reference)
                .containsEntry("action_source", "website");
        var user = (Map<String, Object>) event.get("user_data");
        assertThat(user).containsEntry("ph", sha256("201012345678")).containsEntry("fn", sha256("test"))
                .containsEntry("country", sha256("eg")).containsEntry("client_ip_address", "41.33.10.20")
                .containsEntry("client_user_agent", "TestPhone/1.0").containsEntry("fbp", "fb.1.1700000000000.123456789");
        assertThat(user.get("em")).asString().hasSize(64).doesNotContain("@");
        var custom = (Map<String, Object>) event.get("custom_data");
        assertThat(custom).containsEntry("currency", "EGP").containsEntry("num_items", 2).containsEntry("order_id", reference);
        assertThat((BigDecimal) custom.get("value")).isEqualByComparingTo("2060.00");

        // A retry of the same order repeats the same event id, which Meta counts once.
        place(customer, request).andExpect(status().isCreated());
        var again = meta.sent.poll(5, java.util.concurrent.TimeUnit.SECONDS);
        assertThat(((List<Map<String, Object>>) again.payload().get("data")).get(0)).containsEntry("event_id", "purchase-" + reference);
        setting("tracking", "metaPixelId", "\"\"");
    }

    @Autowired
    store.lupinwear.support.IntegrationTest.FakeTiktok tiktok;

    @Test
    @SuppressWarnings("unchecked")
    void eachOrderIsSentToTiktokAsOneCompletePaymentWithHashedCustomerDetails() throws Exception {
        long variant = product("TikTok Jacket", "1000.00", null, 5);
        Customer customer = customer();
        tiktok.sent.clear();
        setting("tracking", "tiktokPixelId", "\"\"");
        setQuantity(customer, variant, 1).andExpect(status().isOk());
        // No TikTok Pixel ID yet: nothing goes to TikTok.
        place(customer, request(null, "1060.00", "key-" + UUID.randomUUID())).andExpect(status().isCreated());
        Thread.sleep(300);
        assertThat(tiktok.sent).isEmpty();

        setting("tracking", "tiktokPixelId", "\"C4ABCDEF1234567890AB\"");
        setQuantity(customer, variant, 2).andExpect(status().isOk());
        PlaceOrderRequest request = request(null, "2060.00", "key-" + UUID.randomUUID());
        String reference = body(mvc.perform(jsonPost("/api/v1/orders", request)
                        .cookie(customer.cookie, new Cookie("_ttp", "2abcTTP"), new Cookie("ttclid", "E.C.P.click123"))
                        .header("X-Forwarded-For", "41.33.10.20").header("User-Agent", "TestPhone/1.0"))
                .andExpect(status().isCreated()).andReturn()).get("reference").asText();

        var sent = tiktok.sent.poll(5, java.util.concurrent.TimeUnit.SECONDS);
        assertThat(sent).isNotNull();
        assertThat(sent.pixelId()).isEqualTo("C4ABCDEF1234567890AB");
        var event = ((List<Map<String, Object>>) sent.payload().get("data")).get(0);
        assertThat(event).containsEntry("event", "CompletePayment").containsEntry("event_id", "purchase-" + reference);
        var user = (Map<String, Object>) event.get("user");
        assertThat(user).containsEntry("phone", sha256("+201012345678")).containsEntry("ip", "41.33.10.20")
                .containsEntry("user_agent", "TestPhone/1.0").containsEntry("ttp", "2abcTTP")
                .containsEntry("ttclid", "E.C.P.click123");
        assertThat(user.get("email")).asString().hasSize(64).doesNotContain("@");
        var properties = (Map<String, Object>) event.get("properties");
        assertThat(properties).containsEntry("currency", "EGP").containsEntry("order_id", reference);
        assertThat((BigDecimal) properties.get("value")).isEqualByComparingTo("2060.00");
        var contents = (List<Map<String, Object>>) properties.get("contents");
        assertThat(contents).singleElement().satisfies(c -> assertThat(c).containsEntry("quantity", 2));
        setting("tracking", "tiktokPixelId", "\"\"");
    }

    private static String sha256(String value) throws Exception {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    @Test
    void placingAnOrderReservesStockSnapshotsItAndIsSafeToRetry() throws Exception {
        long variant = product("Order Jacket", "1000.00", null, 5);
        Customer customer = customer();
        setQuantity(customer, variant, 2).andExpect(status().isOk());

        // A total the server does not agree with is refused and nothing is reserved.
        place(customer, request(null, "1.00", "key-wrong-total"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PRICE_CHANGED"));
        assertThat(reserved(variant)).isZero();

        PlaceOrderRequest request = request(null, "2060.00", "key-" + UUID.randomUUID());
        JsonNode order = body(place(customer, request).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.paymentStatus").value("PENDING"))
                .andExpect(jsonPath("$.total").value(2060.00))
                .andExpect(jsonPath("$.items[0].productNameEn").value("Order Jacket"))
                .andExpect(jsonPath("$.items[0].quantity").value(2))
                .andExpect(jsonPath("$.governorateEn").value("Cairo"))
                .andExpect(jsonPath("$.canCancel").value(true))
                .andReturn());
        String reference = order.get("reference").asText();
        assertThat(reference).matches("LP-\\d+");
        assertThat(reserved(variant)).isEqualTo(2);

        // The same request again (double click, lost response) returns the same order.
        JsonNode again = body(place(customer, request).andExpect(status().isCreated()).andReturn());
        assertThat(again.get("reference").asText()).isEqualTo(reference);
        assertThat(reserved(variant)).isEqualTo(2);

        mvc.perform(get("/api/v1/cart").cookie(customer.cookie)).andExpect(jsonPath("$.count").value(0));
        mvc.perform(get("/api/v1/orders").cookie(customer.cookie))
                .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].itemCount").value(2));

        // Later price changes do not touch the order; another customer cannot see it.
        jdbc.sql("update products set price = 5000 where id = (select product_id from product_variants where id = :v)")
                .param("v", variant).update();
        mvc.perform(get("/api/v1/orders/" + reference).cookie(customer.cookie))
                .andExpect(jsonPath("$.items[0].unitPrice").value(1000.00));
        mvc.perform(get("/api/v1/orders/" + reference).cookie(customer().cookie)).andExpect(status().isNotFound());
    }

    @Test
    void aGuestChecksOutWithoutAnAccountAndKeepsTheOrdersWhenMakingOne() throws Exception {
        long variant = product("Guest Hoodie", "1000.00", null, 5);
        MvcResult started = mvc.perform(jsonPost("/api/v1/auth/guest", Map.of("lang", "ar")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.guest").value(true))
                .andExpect(jsonPath("$.email").doesNotExist())
                .andExpect(jsonPath("$.roles[0]").value("CUSTOMER"))
                .andReturn();
        UUID guestId = UUID.fromString(body(started).get("id").asText());
        Customer guest = new Customer(guestId, null, cookie(started, AuthCookies.ACCESS));
        mvc.perform(get("/api/v1/auth/me").cookie(guest.cookie))
                .andExpect(jsonPath("$.guest").value(true)).andExpect(jsonPath("$.preferredLang").value("ar"));

        setQuantity(guest, variant, 1).andExpect(status().isOk());
        String reference = body(place(guest, request(null, "1060.00", "key-" + UUID.randomUUID()))
                .andExpect(status().isCreated()).andReturn()).get("reference").asText();
        mvc.perform(get("/api/v1/orders/" + reference).cookie(guest.cookie))
                .andExpect(jsonPath("$.customerName").value("Test Customer"));

        // The dashboard lists the guest under the name on their order; a guest with no order is not listed.
        mvc.perform(jsonPost("/api/v1/auth/guest", Map.of())).andExpect(status().isCreated());
        JsonNode listed = body(mvc.perform(get("/api/v1/admin/customers?pageSize=100").cookie(owner)).andReturn());
        List<String> guests = new ArrayList<>();
        listed.get("items").forEach(row -> {
            if ("GUEST".equals(row.get("signUp").asText())) {
                guests.add(row.get("id").asText() + "|" + row.get("fullName").asText());
            }
        });
        assertThat(guests).contains(guestId + "|Test Customer");
        assertThat(guests).allMatch(g -> !g.endsWith("|Guest"));

        // Making an account while signed in as the guest turns the guest into that account.
        String email = uniqueEmail();
        MvcResult member = mvc.perform(jsonPost("/api/v1/auth/register", Map.of("fullName", "Guest Turned Member",
                        "email", email, "password", "a-long-password-1", "lang", "ar")).cookie(guest.cookie))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.guest").value(false))
                .andExpect(jsonPath("$.id").value(guestId.toString()))
                .andReturn();
        Cookie memberCookie = cookie(member, AuthCookies.ACCESS);
        mvc.perform(get("/api/v1/orders").cookie(memberCookie))
                .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].reference").value(reference));
        // The guest's old sign-in has ended.
        Cookie guestRefresh = cookie(started, AuthCookies.REFRESH);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/auth/refresh")
                .with(csrf()).cookie(guestRefresh)).andExpect(status().isUnauthorized());
    }

    @Test
    void cashOnDeliveryCanBeLimitedToSmallerOrders() throws Exception {
        long variant = product("Limit Jacket", "1000.00", null, 5);
        Customer customer = customer();
        setQuantity(customer, variant, 2).andExpect(status().isOk());

        mvc.perform(put("/api/v1/admin/settings/checkout").with(csrf()).cookie(owner)
                .contentType(MediaType.APPLICATION_JSON).content("{\"codMaxTotal\":-5}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/v1/admin/settings/checkout").with(csrf()).cookie(owner)
                .contentType(MediaType.APPLICATION_JSON).content("{\"codMaxTotal\":1500}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/content/site")).andExpect(jsonPath("$.codMaxTotal").value(1500));

        place(customer, request(null, "2060.00", "key-" + UUID.randomUUID()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("COD_OVER_LIMIT"));
        assertThat(reserved(variant)).isZero();

        setQuantity(customer, variant, 1).andExpect(status().isOk());
        place(customer, request(null, "1060.00", "key-" + UUID.randomUUID())).andExpect(status().isCreated());

        // Empty in the dashboard = no limit again.
        mvc.perform(put("/api/v1/admin/settings/checkout").with(csrf()).cookie(owner)
                .contentType(MediaType.APPLICATION_JSON).content("{\"codMaxTotal\":null}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/content/site")).andExpect(jsonPath("$.codMaxTotal").doesNotExist());
    }

    @Test
    void aPaymentMethodTheOwnerHasNotEnabledIsRefused() throws Exception {
        long variant = product("Payment Jacket", "1000.00", null, 5);
        Customer customer = customer();
        setQuantity(customer, variant, 1).andExpect(status().isOk());

        PlaceOrderRequest card = new PlaceOrderRequest("Test Customer", "01012345678", CAIRO, "Nasr City",
                "12 Example Street", null, optionId, null, "CARD", new BigDecimal("1060.00"), "key-card-0001");
        place(customer, card).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PAYMENT_METHOD_UNAVAILABLE"));

        setting("payment_methods", "COD", "false");
        place(customer, request(null, "1060.00", "key-cod-off-01")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PAYMENT_METHOD_UNAVAILABLE"));
        assertThat(reserved(variant)).isZero();
    }

    @Test
    void cancelReleasesStockAndUndoRestoresItOnlyInsideTheWindow() throws Exception {
        long variant = product("Cancel Jacket", "1000.00", null, 2);
        Customer customer = customer();
        setQuantity(customer, variant, 2).andExpect(status().isOk());
        String reference = body(place(customer, request(null, "2060.00", "key-" + UUID.randomUUID()))
                .andExpect(status().isCreated()).andReturn()).get("reference").asText();

        mvc.perform(jsonPost("/api/v1/orders/" + reference + "/cancel", Map.of()).cookie(customer.cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.canUndo").value(true));
        assertThat(reserved(variant)).isZero();
        mvc.perform(jsonPost("/api/v1/orders/" + reference + "/cancel", Map.of()).cookie(customer.cookie))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CANNOT_CANCEL"));

        mvc.perform(jsonPost("/api/v1/orders/" + reference + "/undo-cancel", Map.of()).cookie(customer.cookie))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"));
        assertThat(reserved(variant)).isEqualTo(2);

        // Cancel again; someone else buys the stock; undo must refuse and leave everything consistent.
        mvc.perform(jsonPost("/api/v1/orders/" + reference + "/cancel", Map.of()).cookie(customer.cookie))
                .andExpect(status().isOk());
        jdbc.sql("update inventory set on_hand = 1 where variant_id = :v").param("v", variant).update();
        mvc.perform(jsonPost("/api/v1/orders/" + reference + "/undo-cancel", Map.of()).cookie(customer.cookie))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OUT_OF_STOCK"));
        assertThat(reserved(variant)).isZero();

        // After the window (30 minutes by default) the order stays cancelled.
        jdbc.sql("update inventory set on_hand = 2 where variant_id = :v").param("v", variant).update();
        clock.advance(Duration.ofMinutes(31));
        Cookie fresh = cookie(login(customer.email, PASSWORD_OK), AuthCookies.ACCESS); // the old access token expired too
        mvc.perform(jsonPost("/api/v1/orders/" + reference + "/undo-cancel", Map.of()).cookie(fresh))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("UNDO_EXPIRED"));

        long statuses = jdbc.sql("select count(*) from order_status_history h join orders o on o.id = h.order_id"
                + " where o.reference = :r").param("r", reference).query(Long.class).single();
        assertThat(statuses).isEqualTo(4); // placed, cancelled, restored, cancelled
    }

    @Test
    void promoCodeIsCountedOncePerCustomerAndGivenBackOnCancel() throws Exception {
        long variant = product("Promo Jacket", "1000.00", null, 10);
        String code = promotion("Welcome", false, "PERCENT", "10", 1);
        Customer customer = customer();

        setQuantity(customer, variant, 1).andExpect(status().isOk());
        String reference = body(place(customer, request(code, "960.00", "key-" + UUID.randomUUID()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.discountTotal").value(100.00))
                .andExpect(jsonPath("$.promoCode").value(code))
                .andReturn()).get("reference").asText();
        assertThat(redeemed(code)).isEqualTo(1);

        setQuantity(customer, variant, 1).andExpect(status().isOk());
        quote(customer, CAIRO, code)
                .andExpect(jsonPath("$.promo.applied").value(false))
                .andExpect(jsonPath("$.promo.reason").value("ALREADY_USED"))
                .andExpect(jsonPath("$.total").value(1060.00));

        mvc.perform(jsonPost("/api/v1/orders/" + reference + "/cancel", Map.of()).cookie(customer.cookie))
                .andExpect(status().isOk());
        assertThat(redeemed(code)).isZero();
        quote(customer, CAIRO, code).andExpect(jsonPath("$.promo.applied").value(true));
    }

    @Test
    void firstOrderCodeWorksOncePerAccountAndPerMobileNumber() throws Exception {
        long variant = product("First Order Hoodie", "1000.00", null, 10);
        String code = promotion("Welcome ten", false, "PERCENT", "10", 100); // a high per-customer limit on purpose
        jdbc.sql("update promo_codes set first_order_only = true where code = :c").param("c", code).update();
        String phone = uniquePhone();

        Customer first = customer();
        setQuantity(first, variant, 1).andExpect(status().isOk());
        quote(first, CAIRO, code).andExpect(jsonPath("$.promo.applied").value(true));
        place(first, request(code, "960.00", "key-" + UUID.randomUUID(), phone))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.discountTotal").value(100.00));

        // The same account again: refused at the quote.
        setQuantity(first, variant, 1).andExpect(status().isOk());
        quote(first, CAIRO, code)
                .andExpect(jsonPath("$.promo.applied").value(false))
                .andExpect(jsonPath("$.promo.reason").value("FIRST_ORDER_ONLY"));

        // A new account (a guest checking out again) with the same mobile number: refused when placing.
        Customer again = customer();
        setQuantity(again, variant, 1).andExpect(status().isOk());
        place(again, request(code, "960.00", "key-" + UUID.randomUUID(), phone))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PROMO_FIRST_ORDER_ONLY"));
        assertThat(redeemed(code)).isEqualTo(1);
        assertThat(reserved(variant)).isEqualTo(1); // the refused order reserved nothing

        // A different number is a first order.
        place(again, request(code, "960.00", "key-" + UUID.randomUUID(), uniquePhone()))
                .andExpect(status().isCreated());
    }

    @Test
    void anUnusedCodeCanBeRenamedAndDeletedButAUsedOneCannot() throws Exception {
        long variant = product("Rename Hoodie", "1000.00", null, 10);
        String code = promotion("Rename me", false, "PERCENT", "10", 1);
        long id = jdbc.sql("select promotion_id from promo_codes where code = :c").param("c", code)
                .query(Long.class).single();
        String renamed = "R" + code.substring(1);
        Map<String, Object> edit = new java.util.HashMap<>(Map.of("nameEn", "Rename me", "nameAr", "Rename me",
                "automatic", false, "type", "PERCENT", "value", 10, "scope", "CATEGORY",
                "targetIds", List.of(categoryId), "active", true, "code", renamed.toLowerCase()));
        mvc.perform(put("/api/v1/admin/promotions/" + id).with(csrf()).cookie(owner)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(edit))).andExpect(status().isNoContent());
        assertThat(redeemed(renamed)).isZero(); // the code now reads `renamed`, upper-cased

        // Used on an order (even a cancelled one): the text stays and it cannot be deleted.
        Customer customer = customer();
        setQuantity(customer, variant, 1).andExpect(status().isOk());
        String reference = body(place(customer, request(renamed, "960.00", "key-" + UUID.randomUUID()))
                .andExpect(status().isCreated()).andReturn()).get("reference").asText();
        mvc.perform(jsonPost("/api/v1/orders/" + reference + "/cancel", Map.of()).cookie(customer.cookie))
                .andExpect(status().isOk());
        edit.put("code", "OTHER" + code.substring(1, 6));
        mvc.perform(put("/api/v1/admin/promotions/" + id).with(csrf()).cookie(owner)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(edit)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("CODE_USED"));
        mvc.perform(delete("/api/v1/admin/promotions/" + id).with(csrf()).cookie(owner))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OFFER_USED"));

        // Never used: deleted, with its code.
        String unused = promotion("Delete me", false, "FIXED", "50", 1);
        long unusedId = jdbc.sql("select promotion_id from promo_codes where code = :c").param("c", unused)
                .query(Long.class).single();
        mvc.perform(delete("/api/v1/admin/promotions/" + unusedId).with(csrf()).cookie(owner))
                .andExpect(status().isNoContent());
        assertThat(jdbc.sql("select count(*) from promo_codes where code = :c").param("c", unused)
                .query(Long.class).single()).isZero();
    }

    @Test
    void concurrentOrdersNeverOversell() throws Exception {
        int stock = 3;
        int buyers = 8;
        long variant = product("Last Pieces", "1000.00", null, stock);
        List<UUID> users = new ArrayList<>();
        for (int i = 0; i < buyers; i++) {
            UUID user = customer().id;
            cartService.setQuantity(user, variant, 1);
            users.add(user);
        }

        ExecutorService pool = Executors.newFixedThreadPool(buyers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> results = new ArrayList<>();
        for (UUID user : users) {
            Callable<String> attempt = () -> {
                start.await();
                try {
                    orderService.place(user, request(null, "1060.00", "key-" + UUID.randomUUID()));
                    return "PLACED";
                } catch (ApiException e) {
                    return e.code();
                }
            };
            results.add(pool.submit(attempt));
        }
        start.countDown();
        List<String> outcomes = new ArrayList<>();
        for (Future<String> result : results) {
            outcomes.add(result.get());
        }
        pool.shutdown();

        assertThat(outcomes).filteredOn("PLACED"::equals).hasSize(stock);
        assertThat(outcomes).filteredOn(o -> !"PLACED".equals(o)).hasSize(buyers - stock)
                .allMatch(o -> o.equals("OUT_OF_STOCK") || o.equals("BAG_CHANGED"));
        assertThat(reserved(variant)).isEqualTo(stock);
        long orders = jdbc.sql("select count(*) from order_items where variant_id = :v").param("v", variant)
                .query(Long.class).single();
        assertThat(orders).isEqualTo(stock);
    }

    @Test
    void publicContentAndDeliveryEndpointsExposeOnlyWhatIsPublished() throws Exception {
        mvc.perform(get("/api/v1/delivery/governorates")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(27));
        mvc.perform(get("/api/v1/delivery/options").param("governorateId", String.valueOf(GIZA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id==" + optionId + ")].fee").value(85.00));
        mvc.perform(get("/api/v1/content/site")).andExpect(status().isOk())
                .andExpect(jsonPath("$.brand.storeName").value("LUPIN."))
                .andExpect(jsonPath("$.paymentMethods.COD").value(true))
                .andExpect(jsonPath("$.paymentMethods.instapayHandle").doesNotExist())
                .andExpect(jsonPath("$.policies.length()").value(0)); // all policies are still drafts
        mvc.perform(get("/api/v1/content/policies/privacy")).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/content/faq")).andExpect(status().isOk());
    }

    @Autowired
    FakeMailer mailer;
    @Autowired
    FakeWhatsApp whatsapp;

    @Autowired
    store.lupinwear.support.IntegrationTest.FakePush pushes;
    @Autowired
    store.lupinwear.support.IntegrationTest.FakeTelegram telegram;
    @Autowired
    store.lupinwear.notify.StaffTelegram staffTelegram;

    private org.springframework.test.web.servlet.ResultActions telegramUpdate(String secret, long chat, String text)
            throws Exception {
        var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/telegram/webhook").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("update_id", 1, "message", Map.of(
                        "chat", Map.of("id", chat, "type", "private"), "from", Map.of("username", "alert_admin"),
                        "text", text))));
        if (secret != null) {
            request.header("X-Telegram-Bot-Api-Secret-Token", secret);
        }
        return mvc.perform(request);
    }

    /** Every email whose subject starts with this text that arrives within a short wait. */
    private java.util.List<store.lupinwear.mail.Mailer.Message> mailsAbout(String subjectStart) throws InterruptedException {
        java.util.List<store.lupinwear.mail.Mailer.Message> found = new java.util.ArrayList<>();
        long until = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < until) {
            var mail = mailer.sent.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (mail != null && mail.subject().startsWith(subjectStart)) {
                found.add(mail);
            }
        }
        return found;
    }

    @Test
    void theStaffAreToldAboutEachNewOrderOnceByEmailWhatsAppAndPush() throws Exception {
        // Only the owner may say where order details go, and only to real-looking addresses.
        Cookie admin = staffCookie(store.lupinwear.auth.domain.Role.ADMIN);
        mvc.perform(put("/api/v1/admin/settings/notifications").with(csrf()).cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"orderEmail\":\"x@example.test\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/admin/settings/notifications").with(csrf()).cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"whatsappTo\":\"01012345678, 12345\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/v1/admin/settings/notifications").with(csrf()).cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderEmail\":\"owner-alerts@example.test\",\"whatsappTo\":\"01112223334\\n0102 333 4445\"}"))
                .andExpect(status().isOk());

        // An admin turns push on for one browser; a customer cannot, and only real push services are accepted.
        String adminEmail = uniqueEmail();
        authService.createStaff(adminEmail, "staff-" + PASSWORD_OK, "Alert Admin", store.lupinwear.auth.domain.Role.ADMIN);
        Cookie alertAdmin = cookie(login(adminEmail, "staff-" + PASSWORD_OK), store.lupinwear.security.AuthCookies.ACCESS);
        enableTwoFactor(alertAdmin);
        java.security.KeyPair browser = store.lupinwear.notify.WebPush.newKeyPair();
        byte[] auth = new byte[16];
        new java.security.SecureRandom().nextBytes(auth);
        String endpoint = "https://fcm.googleapis.com/fcm/send/test-" + UUID.randomUUID();
        Map<String, Object> keys = Map.of(
                "p256dh", store.lupinwear.notify.WebPush.b64(store.lupinwear.notify.WebPush.raw(
                        (java.security.interfaces.ECPublicKey) browser.getPublic())),
                "auth", store.lupinwear.notify.WebPush.b64(auth));
        Map<String, Object> subscription = Map.of("endpoint", endpoint, "keys", keys);
        mvc.perform(get("/api/v1/admin/push/key").cookie(alertAdmin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.publicKey").isNotEmpty());
        mvc.perform(jsonPost("/api/v1/admin/push/subscriptions", Map.of("endpoint", "https://evil.example/x",
                "keys", keys)).cookie(alertAdmin)).andExpect(status().isBadRequest());
        mvc.perform(jsonPost("/api/v1/admin/push/subscriptions", subscription).cookie(alertAdmin))
                .andExpect(status().isNoContent());
        mvc.perform(jsonPost("/api/v1/admin/push/subscriptions/status", Map.of("endpoint", endpoint)).cookie(alertAdmin))
                .andExpect(jsonPath("$.subscribed").value(true));

        // The same admin links Telegram: the dashboard gives a one-time link, the bot's webhook ties the chat.
        long chat = 7_000_000_000L + new java.util.Random().nextInt(1_000_000_000);
        long stranger = chat + 1;
        String link = body(mvc.perform(jsonPost("/api/v1/admin/telegram/link", Map.of()).cookie(alertAdmin))
                .andExpect(status().isOk()).andReturn()).get("url").asText();
        assertThat(link).startsWith("https://t.me/lupin_test_bot?start=");
        String code = link.substring(link.indexOf("start=") + 6);
        telegramUpdate(null, chat, "/start " + code).andExpect(status().isUnauthorized());
        telegramUpdate("wrong", chat, "/start " + code).andExpect(status().isUnauthorized());
        String secret = staffTelegram.webhookSecret();
        telegramUpdate(secret, chat, "/start " + code).andExpect(status().isOk());
        assertThat(telegram.next(chat).html()).contains("Alert Admin").contains("اتربط");
        // The code works once; anyone else who presses Start is turned away.
        telegramUpdate(secret, stranger, "/start " + code).andExpect(status().isOk());
        assertThat(telegram.next(stranger).html()).contains("لفريق LUPIN بس");
        mvc.perform(get("/api/v1/admin/telegram").cookie(alertAdmin))
                .andExpect(jsonPath("$.configured").value(true))
                .andExpect(jsonPath("$.linked[0].username").value("alert_admin"));

        mailer.sent.clear();
        whatsapp.sent.clear();
        pushes.sent.clear();
        telegram.sent.clear();
        try {
            long variant = product("Alert <Jacket>", "1000.00", null, 5);
            Customer customer = customer();
            mvc.perform(jsonPost("/api/v1/admin/push/subscriptions", subscription).cookie(customer.cookie))
                    .andExpect(status().isForbidden());
            setQuantity(customer, variant, 1).andExpect(status().isOk());
            PlaceOrderRequest request = request(null, "1060.00", "key-" + UUID.randomUUID());
            String reference = body(place(customer, request).andExpect(status().isCreated()).andReturn())
                    .get("reference").asText();
            place(customer, request).andExpect(status().isCreated()); // a retry is not a new order

            // Email: the extra address and every owner and admin account, once each.
            var mails = mailsAbout("طلب جديد " + reference);
            var recipients = mails.stream().map(store.lupinwear.mail.Mailer.Message::to).toList();
            assertThat(recipients).contains("owner-alerts@example.test", adminEmail).doesNotHaveDuplicates()
                    .doesNotContain(customer.email());
            var mail = mails.get(0);
            assertThat(mail.subject()).contains(reference).contains("1,060");
            assertThat(mail.text()).contains("Test Customer").contains("01012345678").contains("كاش عند الاستلام");
            // Customer-typed text is escaped in the HTML version.
            assertThat(mail.html()).contains("/admin/orders/" + reference).doesNotContain("<Jacket>");

            // WhatsApp: each number.
            var first = whatsapp.sent.poll(5, java.util.concurrent.TimeUnit.SECONDS);
            var second = whatsapp.sent.poll(5, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(java.util.List.of(first.to(), second.to())).containsExactlyInAnyOrder("201112223334", "201023334445");
            assertThat(first.values()).containsExactly(reference, "Test Customer", "1,060", "كاش عند الاستلام");
            assertThat(whatsapp.sent.poll(300, java.util.concurrent.TimeUnit.MILLISECONDS)).isNull();

            // Push: encrypted for that browser, which can read it.
            store.lupinwear.support.IntegrationTest.FakePush.Sent pushed = null;
            long until = System.currentTimeMillis() + 5000;
            while (pushed == null && System.currentTimeMillis() < until) {
                var p = pushes.sent.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (p != null && p.endpoint().equals(endpoint)) {
                    pushed = p;
                }
            }
            assertThat(pushed).isNotNull();
            assertThat(pushed.authorization()).startsWith("vapid t=");
            String text = store.lupinwear.notify.WebPushUnitTest.decrypt(pushed.body(), browser, auth);
            assertThat(text).contains("طلب جديد " + reference).contains("/admin/orders/" + reference)
                    .contains("Test Customer");

            // Telegram: the full order, customer text escaped, with a button to open it.
            var tg = telegram.next(chat);
            assertThat(tg).isNotNull();
            assertThat(tg.html()).contains("طلب جديد " + reference).contains("Test Customer").contains("1,060")
                    .contains("12 Example Street").contains("× 1");
            assertThat(store.lupinwear.notify.StaffTelegram.html("A <b>&")).isEqualTo("A &lt;b&gt;&amp;");
            assertThat(tg.buttonUrl()).isEqualTo("https://shop.example.test/admin/orders/" + reference);

            // The customer cancels, then takes it back: one email each per person, no WhatsApp.
            mvc.perform(jsonPost("/api/v1/orders/" + reference + "/cancel", Map.of()).cookie(customer.cookie))
                    .andExpect(status().isOk());
            assertThat(mailsAbout("العميل لغى الطلب " + reference)).extracting(store.lupinwear.mail.Mailer.Message::to)
                    .contains("owner-alerts@example.test", adminEmail).doesNotHaveDuplicates();
            mvc.perform(jsonPost("/api/v1/orders/" + reference + "/undo-cancel", Map.of()).cookie(customer.cookie))
                    .andExpect(status().isOk());
            assertThat(mailsAbout("العميل رجّع الطلب بعد ما لغاه " + reference)).isNotEmpty();
            String cancelled = telegram.next(chat).html();
            String restored = telegram.next(chat).html();
            assertThat(cancelled).contains("العميل لغى الطلب " + reference);
            assertThat(restored).contains("العميل رجّع الطلب");

            // Someone who blocked the bot is dropped.
            telegram.blocked.add(chat);
            mvc.perform(jsonPost("/api/v1/admin/telegram/test", Map.of()).cookie(alertAdmin)).andExpect(status().isOk());
            mvc.perform(get("/api/v1/admin/telegram").cookie(alertAdmin)).andExpect(jsonPath("$.linked").isEmpty());
            assertThat(whatsapp.sent.poll(300, java.util.concurrent.TimeUnit.MILLISECONDS)).isNull();

            // A browser that was removed (410) is forgotten.
            pushes.status = 410;
            mvc.perform(jsonPost("/api/v1/admin/push/test", Map.of()).cookie(alertAdmin)).andExpect(status().isOk());
            mvc.perform(jsonPost("/api/v1/admin/push/subscriptions/status", Map.of("endpoint", endpoint)).cookie(alertAdmin))
                    .andExpect(jsonPath("$.subscribed").value(false));

            mvc.perform(get("/api/v1/admin/orders").param("q", reference).cookie(owner))
                    .andExpect(jsonPath("$.items[0].reference").value(reference))
                    .andExpect(jsonPath("$.items[0].images").isArray());
            mvc.perform(get("/api/v1/admin/summary").cookie(owner))
                    .andExpect(jsonPath("$.latestOrderReference").value(reference))
                    .andExpect(jsonPath("$.latestOrderAt").isNotEmpty());
        } finally {
            pushes.status = 201;
            setting("notifications", "orderEmail", "\"\"");
            setting("notifications", "whatsappTo", "\"\"");
        }
    }

    // ── helpers ──

    record Customer(UUID id, String email, Cookie cookie) {
    }

    private Customer customer() throws Exception {
        String email = uniqueEmail();
        MvcResult registered = register(email);
        UUID id = jdbc.sql("select id from users where email = :e").param("e", email).query(UUID.class).single();
        return new Customer(id, email, cookie(registered, AuthCookies.ACCESS));
    }

    /** Publishes a one-colour, one-size product in this test's category and returns its variant id. */
    @Test
    void anOfferOnACategoryAlsoCoversItsSubCategories() throws Exception {
        String sub = body(mvc.perform(jsonPost("/api/v1/admin/categories",
                new CategoryRequest("men", category, "Sub " + UUID.randomUUID().toString().substring(0, 8), "فرعية"))
                .cookie(owner)).andExpect(status().isCreated()).andReturn()).get("slug").asText();
        ProductRequest request = new ProductRequest("Sub Hoodie " + UUID.randomUUID().toString().substring(0, 6), "هودي",
                "men", sub, "", "", "", "", "", "", null, null, new BigDecimal("1000.00"), null, "ADULT",
                List.of("M"), List.of(new ColorRequest("Black", "أسود", "#0B0B0C", true, List.of())), 5);
        JsonNode created = body(mvc.perform(jsonPost("/api/v1/admin/products", request).cookie(owner))
                .andExpect(status().isCreated()).andReturn());
        mvc.perform(patch("/api/v1/admin/products/" + created.get("id").asLong() + "/status").with(csrf())
                .cookie(owner).contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ACTIVE\"}"))
                .andExpect(status().isNoContent());
        Customer customer = customer();
        setQuantity(customer, created.get("variantIds").get(0).asLong(), 1).andExpect(status().isOk());

        promotion("Parent ten percent", true, "PERCENT", "10", null);   // on the parent category only
        quote(customer, CAIRO, null)
                .andExpect(jsonPath("$.discount").value(100.00))
                .andExpect(jsonPath("$.discountLabelEn").value("Parent ten percent"));
    }

    private long product(String name, String price, String salePrice, int stock) throws Exception {
        ProductRequest request = new ProductRequest(name, "منتج تجريبي", "men", category, "", "", "", "", "", "",
                null, null, new BigDecimal(price), salePrice == null ? null : new BigDecimal(salePrice), "ADULT",
                List.of("M"), List.of(new ColorRequest("Black", "أسود", "#0B0B0C", true, List.of())), stock);
        JsonNode created = body(mvc.perform(jsonPost("/api/v1/admin/products", request).cookie(owner))
                .andExpect(status().isCreated()).andReturn());
        mvc.perform(patch("/api/v1/admin/products/" + created.get("id").asLong() + "/status").with(csrf())
                .cookie(owner).contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ACTIVE\"}"))
                .andExpect(status().isNoContent());
        return created.get("variantIds").get(0).asLong();
    }

    /** A promotion limited to this test's category. Returns its code when it is not automatic. */
    private String promotion(String name, boolean automatic, String type, String value, Integer perCustomer) {
        long id = jdbc.sql("""
                insert into promotions (name_en, name_ar, automatic, type, value, scope, active)
                values (:n, :n, :auto, :type, :value, 'CATEGORY', true) returning id
                """).param("n", name).param("auto", automatic).param("type", type)
                .param("value", new BigDecimal(value)).query(Long.class).single();
        jdbc.sql("insert into promotion_targets values (:p, :c)").param("p", id).param("c", categoryId).update();
        if (automatic) {
            return null;
        }
        String code = "T" + UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase();
        jdbc.sql("insert into promo_codes (code, promotion_id, per_customer_limit) values (:c, :p, :l)")
                .param("c", code).param("p", id).param("l", perCustomer).update();
        return code;
    }

    private void setting(String key, String field, String jsonValue) {
        jdbc.sql("update site_settings set value = jsonb_set(value, cast(:path as text[]), cast(:v as jsonb)) where key = :k")
                .param("path", "{" + field + "}").param("v", jsonValue).param("k", key).update();
    }

    private PlaceOrderRequest request(String promoCode, String expectedTotal, String key) {
        return request(promoCode, expectedTotal, key, "01012345678");
    }

    private PlaceOrderRequest request(String promoCode, String expectedTotal, String key, String phone) {
        return new PlaceOrderRequest("Test Customer", phone, CAIRO, "Nasr City", "12 Example Street", null,
                optionId, promoCode, "COD", new BigDecimal(expectedTotal), key);
    }

    private ResultActions setQuantity(Customer customer, long variant, int quantity) throws Exception {
        return mvc.perform(put("/api/v1/cart/items/" + variant).with(csrf()).cookie(customer.cookie)
                .contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":" + quantity + "}"));
    }

    private ResultActions quote(Customer customer, int governorate, String promoCode) throws Exception {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("governorateId", governorate);
        body.put("deliveryOptionId", optionId);
        body.put("promoCode", promoCode);
        return mvc.perform(jsonPost("/api/v1/checkout/quote", body).cookie(customer.cookie))
                .andExpect(status().isOk());
    }

    private ResultActions place(Customer customer, PlaceOrderRequest request) throws Exception {
        return mvc.perform(jsonPost("/api/v1/orders", request).cookie(customer.cookie));
    }

    private int reserved(long variant) {
        return jdbc.sql("select reserved from inventory where variant_id = :v").param("v", variant)
                .query(Integer.class).single();
    }

    /** A mobile number no other test uses, so earlier orders in the shared database never match it. */
    private static String uniquePhone() {
        return "015" + String.format("%08d", java.util.concurrent.ThreadLocalRandom.current().nextInt(100_000_000));
    }

    private int redeemed(String code) {
        return jdbc.sql("select redeemed_count from promo_codes where code = :c").param("c", code)
                .query(Integer.class).single();
    }
}
