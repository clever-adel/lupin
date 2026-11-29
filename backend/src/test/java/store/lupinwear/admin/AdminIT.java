package store.lupinwear.admin;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.ResultActions;
import store.lupinwear.auth.domain.Role;
import store.lupinwear.catalog.api.CatalogDtos.CategoryRequest;
import store.lupinwear.catalog.api.CatalogDtos.ColorRequest;
import store.lupinwear.catalog.api.CatalogDtos.ProductRequest;
import store.lupinwear.order.OrderService.PlaceOrderRequest;
import store.lupinwear.security.AuthCookies;
import store.lupinwear.support.IntegrationTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The staff side: order workflow, stock leaving on shipment, delivery fees and settings. */
class AdminIT extends IntegrationTest {

    @Autowired
    JdbcClient jdbc;

    Cookie owner;
    Cookie admin;
    Cookie customer;
    String category;
    int optionId;
    long variant;
    String customerEmail;
    String productSlug;

    @Autowired
    store.lupinwear.support.IntegrationTest.FakeMailer mailer;

    @BeforeEach
    void setUp() throws Exception {
        owner = ownerCookie();
        admin = staffCookie(Role.ADMIN);
        mvc.perform(patch("/api/v1/admin/departments/men").with(csrf()).cookie(owner)
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ACTIVE\"}"))
                .andExpect(status().isNoContent());
        category = body(mvc.perform(jsonPost("/api/v1/admin/categories",
                new CategoryRequest("men", null, "Adm " + UUID.randomUUID().toString().substring(0, 8), "فئة"))
                .cookie(owner)).andExpect(status().isCreated()).andReturn()).get("slug").asText();
        jdbc.sql("update promotions set active = false").update();
        setting("checkout", "freeDeliveryThreshold", "null");
        setting("payment_methods", "COD", "true");
        setting("payment_methods", "INSTAPAY_MANUAL", "true");
        setting("payment_methods", "instapayHandle", "\"lupin.test@instapay\"");

        optionId = body(mvc.perform(jsonPost("/api/v1/admin/delivery/options", deliveryOption("60.00", true, List.of()))
                .cookie(admin)).andExpect(status().isCreated()).andReturn()).get("id").asInt();

        ProductRequest product = new ProductRequest("Admin Jacket " + UUID.randomUUID().toString().substring(0, 6),
                "منتج", "men", category, "", "", "", "", "", "", null, null, new BigDecimal("1000.00"), null,
                "ADULT", List.of("M"), List.of(new ColorRequest("Black", "أسود", "#0B0B0C", true, List.of())), 5);
        JsonNode created = body(mvc.perform(jsonPost("/api/v1/admin/products", product).cookie(owner))
                .andExpect(status().isCreated()).andReturn());
        mvc.perform(patch("/api/v1/admin/products/" + created.get("id").asLong() + "/status").with(csrf())
                .cookie(owner).contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ACTIVE\"}"))
                .andExpect(status().isNoContent());
        variant = created.get("variantIds").get(0).asLong();
        productSlug = created.get("slug").asText();
        customerEmail = uniqueEmail();
        customer = cookie(register(customerEmail), AuthCookies.ACCESS);
    }

    @Test
    void ownerSetsAndClearsADepartmentCardPhoto() throws Exception {
        String auto = departmentImage("men");
        mvc.perform(put("/api/v1/admin/departments/men/photo").with(csrf()).cookie(owner)
                .contentType(MediaType.APPLICATION_JSON).content("{\"imageUrl\":\"https://evil.example/x.jpg\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/v1/admin/departments/men/photo").with(csrf()).cookie(owner)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"imageUrl\":\"/media/men-card.jpg\",\"imagePublicId\":\"men-card.jpg\"}"))
                .andExpect(status().isOk());
        assertThat(departmentImage("men")).isEqualTo("/media/men-card.jpg");
        JsonNode adminView = body(mvc.perform(get("/api/v1/admin/departments").cookie(owner)).andReturn());
        JsonNode men = null;
        for (JsonNode d : adminView) {
            if ("men".equals(d.get("slug").asText())) {
                men = d;
            }
        }
        assertThat(men).isNotNull();
        assertThat(men.get("ownImagePublicId").asText()).isEqualTo("men-card.jpg");

        JsonNode cleared = body(mvc.perform(put("/api/v1/admin/departments/men/photo").with(csrf()).cookie(owner)
                .contentType(MediaType.APPLICATION_JSON).content("{\"imageUrl\":\"\"}"))
                .andExpect(status().isOk()).andReturn());
        assertThat(cleared.get("imagePublicId").asText()).isEqualTo("men-card.jpg");
        assertThat(departmentImage("men")).isEqualTo(auto);
    }

    @Test
    void departmentCardTurnsThroughTheFirstPiecesPhotos() throws Exception {
        record Ids(long product, long color) {
        }
        Ids ids = jdbc.sql("select p.id, pc.id from products p join product_colors pc on pc.product_id = p.id and pc.is_main"
                + " where p.slug = :s").param("s", productSlug).query((rs, n) -> new Ids(rs.getLong(1), rs.getLong(2))).single();
        String url = "/media/" + UUID.randomUUID() + ".jpg";
        mvc.perform(put("/api/v1/admin/products/" + ids.product() + "/colors/" + ids.color() + "/images").with(csrf())
                .cookie(owner).contentType(MediaType.APPLICATION_JSON)
                .content("{\"images\":[{\"url\":\"" + url + "\",\"publicId\":\"p1\",\"altEn\":\"\",\"altAr\":\"\"}]}"))
                .andExpect(status().isNoContent());
        // First in the store order: in stock, not arranged yet, featured and the newest.
        jdbc.sql("update products set display_order = null, featured = true, published_at = now() + interval '1 day'"
                + " where id = :id").param("id", ids.product()).update();

        for (JsonNode d : body(mvc.perform(get("/api/v1/catalog/departments")).andReturn())) {
            if ("men".equals(d.get("slug").asText())) {
                List<String> photos = new java.util.ArrayList<>();
                d.get("pieceImageUrls").forEach(u -> photos.add(u.asText()));
                assertThat(photos).hasSizeLessThanOrEqualTo(5).first().isEqualTo(url);
                return;
            }
        }
        throw new AssertionError("No men department");
    }

    private String departmentImage(String slug) throws Exception {
        for (JsonNode d : body(mvc.perform(get("/api/v1/catalog/departments")).andReturn())) {
            if (slug.equals(d.get("slug").asText())) {
                assertThat(d.path("ownImagePublicId").isMissingNode()).isTrue();
                return d.path("imageUrl").isTextual() ? d.get("imageUrl").asText() : null;
            }
        }
        throw new AssertionError("No department " + slug);
    }

    @Test
    void cashOrderMovesThroughTheWorkflowAndStockLeavesWhenItShips() throws Exception {
        String reference = place("COD", 2);
        assertThat(stock()).containsExactly(5, 2); // on hand, reserved

        // Customers cannot reach any staff endpoint.
        mvc.perform(get("/api/v1/admin/orders").cookie(customer)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/admin/orders")).andExpect(status().isUnauthorized());

        mvc.perform(get("/api/v1/admin/orders").param("q", reference).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].status").value("PENDING"))
                .andExpect(jsonPath("$.items[0].itemCount").value(2));
        mvc.perform(get("/api/v1/admin/orders/" + reference).cookie(admin))
                .andExpect(jsonPath("$.nextStatuses[0]").value("CONFIRMED"))
                .andExpect(jsonPath("$.payments[0].provider").value("COD"));

        // Steps cannot be skipped.
        move(reference, "SHIPPED", admin).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_TRANSITION"));

        move(reference, "CONFIRMED", admin).andExpect(status().isOk());
        move(reference, "PROCESSING", admin).andExpect(status().isOk());
        // Once it is being prepared the customer can no longer cancel on their own.
        mvc.perform(jsonPost("/api/v1/orders/" + reference + "/cancel", Map.of()).cookie(customer))
                .andExpect(status().isConflict());

        // Only a web link can be shown to the customer as the tracking page.
        mvc.perform(jsonPost("/api/v1/admin/orders/" + reference + "/status",
                        Map.of("status", "SHIPPED", "trackingUrl", "javascript:alert(1)")).cookie(admin))
                .andExpect(status().isBadRequest());
        mvc.perform(jsonPost("/api/v1/admin/orders/" + reference + "/status",
                        Map.of("status", "SHIPPED", "carrier", "Aramex", "trackingReference", "TRK-1",
                                "trackingUrl", "https://track.example.com/TRK-1"))
                        .cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shipment.trackingReference").value("TRK-1"))
                .andExpect(jsonPath("$.shipment.trackingUrl").value("https://track.example.com/TRK-1"))
                .andExpect(jsonPath("$.nextStatuses[0]").value("DELIVERED"));
        assertThat(stock()).containsExactly(3, 0);
        move(reference, "CANCELLED", admin).andExpect(status().isConflict());

        move(reference, "DELIVERED", admin).andExpect(status().isOk())
                .andExpect(jsonPath("$.order.status").value("DELIVERED"))
                .andExpect(jsonPath("$.order.paymentStatus").value("PAID"))   // cash collected at the door
                .andExpect(jsonPath("$.payments[0].status").value("PAID"))
                .andExpect(jsonPath("$.history.length()").value(5))
                .andExpect(jsonPath("$.nextStatuses.length()").value(0));

        // The customer sees the same journey.
        mvc.perform(get("/api/v1/orders/" + reference).cookie(customer))
                .andExpect(jsonPath("$.status").value("DELIVERED"))
                .andExpect(jsonPath("$.carrier").value("Aramex"))
                .andExpect(jsonPath("$.trackingUrl").value("https://track.example.com/TRK-1"))
                .andExpect(jsonPath("$.history.length()").value(5));
        long audits = jdbc.sql("select count(*) from audit_logs where action = 'ORDER_STATUS' and entity_id = :r")
                .param("r", reference).query(Long.class).single();
        assertThat(audits).isEqualTo(4);
    }

    @Test
    void staffCancelReleasesStockAndFlagsPaidOrdersForRefund() throws Exception {
        String reference = place("INSTAPAY_MANUAL", 1);
        mvc.perform(jsonPost("/api/v1/orders/" + reference + "/payment/transfer", Map.of("reference", "IPN 5555"))
                .cookie(customer)).andExpect(status().isOk());
        String paymentId = jdbc.sql("select p.id::text from payments p join orders o on o.id = p.order_id"
                + " where o.reference = :r").param("r", reference).query(String.class).single();
        mvc.perform(jsonPost("/api/v1/admin/payments/" + paymentId + "/confirm", Map.of()).cookie(admin))
                .andExpect(status().isNoContent());
        assertThat(stock()).containsExactly(5, 1);

        mvc.perform(jsonPost("/api/v1/admin/orders/" + reference + "/status",
                        Map.of("status", "CANCELLED", "note", "Customer phoned to cancel")).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.order.status").value("CANCELLED"))
                .andExpect(jsonPath("$.order.paymentStatus").value("REFUND_PENDING"))
                .andExpect(jsonPath("$.order.canUndo").value(false))
                .andExpect(jsonPath("$.history[-1:].note").value("Customer phoned to cancel"));
        assertThat(stock()).containsExactly(5, 0);

        mvc.perform(get("/api/v1/admin/summary").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refundsPending").isNumber())
                .andExpect(jsonPath("$.ordersByStatus.PENDING").isNumber());
    }

    @Test
    void deliveryFeesAreEditedByStaffAndSeenByCustomers() throws Exception {
        mvc.perform(get("/api/v1/delivery/options").param("governorateId", "3"))
                .andExpect(jsonPath("$[?(@.id==" + optionId + ")].fee").value(60.00));

        // Now only Cairo (standard fee 70) and Giza (95); switched off elsewhere.
        mvc.perform(put("/api/v1/admin/delivery/options/" + optionId).with(csrf()).cookie(admin)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(deliveryOption("70.00", true,
                        List.of(Map.of("governorateId", 1), Map.of("governorateId", 2, "feeOverride", 95))))))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/delivery/options").param("governorateId", "1"))
                .andExpect(jsonPath("$[?(@.id==" + optionId + ")].fee").value(70.00));
        mvc.perform(get("/api/v1/delivery/options").param("governorateId", "2"))
                .andExpect(jsonPath("$[?(@.id==" + optionId + ")].fee").value(95.00));
        mvc.perform(get("/api/v1/delivery/options").param("governorateId", "3"))
                .andExpect(jsonPath("$[?(@.id==" + optionId + ")]").isEmpty());

        mvc.perform(get("/api/v1/admin/delivery/options").cookie(admin))
                .andExpect(jsonPath("$[?(@.id==" + optionId + ")].governorates.length()").value(2));
        mvc.perform(jsonPost("/api/v1/admin/delivery/options", deliveryOption("-1", true, List.of())).cookie(admin))
                .andExpect(status().isBadRequest());
        mvc.perform(jsonPost("/api/v1/admin/delivery/options", deliveryOption("10", true, List.of())).cookie(customer))
                .andExpect(status().isForbidden());
    }

    @Test
    void settingsAreValidatedAndPaymentSettingsBelongToTheOwner() throws Exception {
        // Announcement bar: any staff member.
        putSetting("announcement", Map.of("itemsEn", List.of("New season"), "itemsAr", List.of("موسم جديد")), admin)
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/content/site")).andExpect(jsonPath("$.announcement.itemsEn[0]").value("New season"));

        // Unknown fields and wrong kinds of value are refused.
        putSetting("announcement", Map.of("script", "x"), admin).andExpect(status().isBadRequest());
        putSetting("home_sections", Map.of("offers", "yes"), admin).andExpect(status().isBadRequest());
        putSetting("brand", Map.of("storeName", "Other"), owner).andExpect(status().isNotFound());

        // The home photo opens a piece of our own store, chosen by its address, or the shop when empty.
        putSetting("hero", Map.of("productSlug", "https://evil.example/x"), admin).andExpect(status().isBadRequest());
        putSetting("hero", Map.of("productSlug", "the-alibi-hoodie"), admin).andExpect(status().isOk());
        mvc.perform(get("/api/v1/content/site")).andExpect(jsonPath("$.hero.productSlug").value("the-alibi-hoodie"));
        putSetting("hero", Map.of("productSlug", ""), admin).andExpect(status().isOk());

        // Where money goes: owner only.
        putSetting("payment_methods", Map.of("instapayHandle", "attacker@instapay"), admin)
                .andExpect(status().isForbidden());
        putSetting("payment_methods", Map.of("COD", false), owner).andExpect(status().isOk());
        mvc.perform(get("/api/v1/content/site")).andExpect(jsonPath("$.paymentMethods.COD").value(false));
        putSetting("payment_methods", Map.of("instapayHandle", ""), owner).andExpect(status().isBadRequest());

        putSetting("checkout", Map.of("cancelUndoMinutes", 100000), owner).andExpect(status().isBadRequest());
        putSetting("checkout", Map.of("freeDeliveryThreshold", 3000, "unpaidOrderMinutes", 90), owner)
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/content/site")).andExpect(jsonPath("$.freeDeliveryThreshold").value(3000));

        long audits = jdbc.sql("select count(*) from audit_logs where action = 'SETTING_UPDATE'"
                + " and created_at > now() - interval '1 minute'").query(Long.class).single();
        assertThat(audits).isGreaterThanOrEqualTo(3);
    }

    @Test
    void productListShowsEveryStatusWithStockPerVariant() throws Exception {
        place("COD", 1);
        mvc.perform(get("/api/v1/admin/products").param("q", "Admin Jacket").param("pageSize", "50").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.variants[0].variantId==" + variant + ")].status").value("ACTIVE"))
                .andExpect(jsonPath("$.items[?(@.variants[0].variantId==" + variant + ")].variants[0].onHand").value(5))
                .andExpect(jsonPath("$.items[?(@.variants[0].variantId==" + variant + ")].variants[0].reserved").value(1))
                .andExpect(jsonPath("$.items[?(@.variants[0].variantId==" + variant + ")].variants[0].available").value(4));
    }

    @Test
    void theOwnerSeesSalesAndCanExportOrders() throws Exception {
        JsonNode before = body(mvc.perform(get("/api/v1/admin/reports").cookie(owner))
                .andExpect(status().isOk()).andReturn());
        String kept = place("COD", 2);
        String cancelled = place("COD", 1);
        move(cancelled, "CANCELLED", admin).andExpect(status().isOk());

        JsonNode after = body(mvc.perform(get("/api/v1/admin/reports").cookie(owner))
                .andExpect(status().isOk()).andReturn());
        assertThat(after.at("/online/orders").asLong() - before.at("/online/orders").asLong()).isEqualTo(1);
        assertThat(after.at("/online/items").asLong() - before.at("/online/items").asLong()).isEqualTo(2);
        assertThat(after.at("/online/cancelled").asLong() - before.at("/online/cancelled").asLong()).isEqualTo(1);
        assertThat(after.at("/online/revenue").decimalValue().subtract(before.at("/online/revenue").decimalValue()))
                .isEqualByComparingTo("2060.00");
        assertThat(after.at("/online/deliveryFees").decimalValue().subtract(before.at("/online/deliveryFees").decimalValue()))
                .isEqualByComparingTo("60.00");
        assertThat(after.get("days")).hasSize(30);

        String csv = mvc.perform(get("/api/v1/admin/reports/orders.csv").cookie(owner))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(csv).startsWith("\uFEFF\"Reference\"").contains("\"" + kept + "\"", "\"" + cancelled + "\"", "\"CANCELLED\"");

        // Only the owner sees the money.
        mvc.perform(get("/api/v1/admin/reports").cookie(admin)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/admin/reports").param("from", "2026-02-01").param("to", "2026-01-01").cookie(owner))
                .andExpect(status().isBadRequest());
    }

    @Test
    void theCustomerIsEmailedWhenTheyOrderAndWhenItShipsWithTheTrackingLink() throws Exception {
        String reference = place("COD", 1);
        var placed = mailTo(customerEmail, reference);
        assertThat(placed.subject()).startsWith("استلمنا طلبك").contains("We got your order", reference);
        assertThat(placed.html()).contains("/orders/" + reference, "1,060");

        move(reference, "CONFIRMED", admin).andExpect(status().isOk());
        assertThat(mailTo(customerEmail, reference).subject()).contains("Your order is confirmed");
        move(reference, "PROCESSING", admin).andExpect(status().isOk());   // no email for this step
        mvc.perform(jsonPost("/api/v1/admin/orders/" + reference + "/status",
                        Map.of("status", "SHIPPED", "carrier", "Mylerz", "trackingReference", "MZ-77",
                                "trackingUrl", "https://track.example.com/MZ-77")).cookie(admin))
                .andExpect(status().isOk());
        var shipped = mailTo(customerEmail, reference);
        assertThat(shipped.subject()).contains("Your order is on its way");
        assertThat(shipped.html()).contains("Mylerz", "MZ-77", "https://track.example.com/MZ-77");
    }

    @Test
    void aCustomerReviewsADeliveredPieceAndItShowsOnceApproved() throws Exception {
        String reference = place("COD", 1);
        mvc.perform(get("/api/v1/orders/" + reference + "/reviews").cookie(customer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));   // not delivered yet
        long item = jdbc.sql("select i.id from order_items i join orders o on o.id = i.order_id where o.reference = :r")
                .param("r", reference).query(Long.class).single();
        mvc.perform(jsonPost("/api/v1/reviews", Map.of("orderItemId", item, "rating", 5, "body", "Great")).cookie(customer))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NOT_DELIVERED"));

        for (String step : List.of("CONFIRMED", "PROCESSING", "SHIPPED", "DELIVERED")) {
            move(reference, step, admin).andExpect(status().isOk());
        }
        mvc.perform(get("/api/v1/orders/" + reference + "/reviews").cookie(customer))
                .andExpect(jsonPath("$[0].orderItemId").value(item))
                .andExpect(jsonPath("$[0].rating").doesNotExist());
        mvc.perform(jsonPost("/api/v1/reviews", Map.of("orderItemId", item, "rating", 6)).cookie(customer))
                .andExpect(status().isBadRequest());
        long review = body(mvc.perform(jsonPost("/api/v1/reviews",
                        Map.of("orderItemId", item, "rating", 4, "body", "  Fits well  ")).cookie(customer))
                .andExpect(status().isCreated()).andReturn()).get("id").asLong();
        mvc.perform(jsonPost("/api/v1/reviews", Map.of("orderItemId", item, "rating", 5)).cookie(customer))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ALREADY_REVIEWED"));
        // Another customer cannot review someone else's piece.
        Cookie stranger = cookie(register(uniqueEmail()), AuthCookies.ACCESS);
        mvc.perform(jsonPost("/api/v1/reviews", Map.of("orderItemId", item, "rating", 1)).cookie(stranger))
                .andExpect(status().isNotFound());

        // Hidden until staff approve it.
        mvc.perform(get("/api/v1/catalog/products/" + productSlug + "/reviews"))
                .andExpect(jsonPath("$.count").value(0));
        mvc.perform(get("/api/v1/admin/reviews").cookie(admin))
                .andExpect(jsonPath("$[?(@.id==" + review + ")].body").value("Fits well"));
        mvc.perform(jsonPost("/api/v1/admin/reviews/" + review + "/status", Map.of("status", "APPROVED")).cookie(admin))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/catalog/products/" + productSlug + "/reviews"))
                .andExpect(jsonPath("$.count").value(1))
                .andExpect(jsonPath("$.average").value(4.0))
                .andExpect(jsonPath("$.reviews[0].body").value("Fits well"))
                .andExpect(jsonPath("$.reviews[0].name").isNotEmpty());
        mvc.perform(get("/api/v1/catalog/reviews/latest"))
                .andExpect(jsonPath("$[?(@.id==" + review + ")].productSlug").value(productSlug));
        mvc.perform(get("/api/v1/orders/" + reference + "/reviews").cookie(customer))
                .andExpect(jsonPath("$[0].rating").value(4))
                .andExpect(jsonPath("$[0].status").value("APPROVED"));
    }

    @Test
    void staffCanOpenAnOrderFromACustomerWithoutAnEmail() throws Exception {
        String reference = place("COD", 1);
        // Like a guest who checked out with a phone number only.
        jdbc.sql("update users set email = null, phone = null, password_hash = null, is_guest = true where id = (select user_id from orders where reference = :r)")
                .param("r", reference).update();
        mvc.perform(get("/api/v1/admin/orders/" + reference).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.order.reference").value(reference));
    }

    /** The next email to this address about this order, waiting up to five seconds. */
    private store.lupinwear.mail.Mailer.Message mailTo(String to, String reference) throws InterruptedException {
        long until = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < until) {
            var mail = mailer.sent.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (mail != null && to.equals(mail.to()) && mail.subject().contains(reference)) {
                return mail;
            }
        }
        throw new AssertionError("No email to " + to + " about " + reference);
    }

    // ── helpers ──

    private String place(String method, int quantity) throws Exception {
        mvc.perform(put("/api/v1/cart/items/" + variant).with(csrf()).cookie(customer)
                .contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":" + quantity + "}"))
                .andExpect(status().isOk());
        BigDecimal total = new BigDecimal("1000.00").multiply(BigDecimal.valueOf(quantity)).add(new BigDecimal("60.00"));
        return body(mvc.perform(jsonPost("/api/v1/orders", new PlaceOrderRequest("Test Customer", "01012345678", 1,
                "Nasr City", "12 Example Street", null, optionId, null, method, total, "key-" + UUID.randomUUID()))
                .cookie(customer)).andExpect(status().isCreated()).andReturn()).get("reference").asText();
    }

    private ResultActions move(String reference, String status, Cookie staff) throws Exception {
        return mvc.perform(jsonPost("/api/v1/admin/orders/" + reference + "/status", Map.of("status", status))
                .cookie(staff));
    }

    @Test
    void theHomePhotoIsOneOfOurUploadsAndReachesTheSite() throws Exception {
        putSetting("hero", Map.of("imageUrl", "https://elsewhere.example/x.png"), admin)
                .andExpect(status().isBadRequest());
        putSetting("hero", Map.of("imageUrl", "/media/hero-1.jpg", "imagePublicId", "hero-1.jpg"), admin)
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/content/site")).andExpect(jsonPath("$.hero.imageUrl").value("/media/hero-1.jpg"));

        putSetting("hero", Map.of("imageUrl", "", "imagePublicId", ""), admin).andExpect(status().isOk());
        mvc.perform(get("/api/v1/content/site")).andExpect(jsonPath("$.hero.imageUrl").value(""));
    }

    @Test
    void aDeletedProductLeavesTheStoreAndTheDashboard() throws Exception {
        long product = jdbc.sql("select product_id from product_variants where id = :v").param("v", variant)
                .query(Long.class).single();
        String slug = jdbc.sql("select slug from products where id = :p").param("p", product).query(String.class).single();
        mvc.perform(get("/api/v1/catalog/products/" + slug)).andExpect(status().isOk());

        mvc.perform(delete("/api/v1/admin/products/" + product).with(csrf()).cookie(customer))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/v1/admin/products/" + product).with(csrf()).cookie(admin))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/catalog/products/" + slug)).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/admin/products/" + product).cookie(owner)).andExpect(status().isNotFound());
        mvc.perform(delete("/api/v1/admin/products/" + product).with(csrf()).cookie(admin))
                .andExpect(status().isNotFound());
    }

    private ResultActions putSetting(String key, Map<String, Object> body, Cookie staff) throws Exception {
        return mvc.perform(put("/api/v1/admin/settings/" + key).with(csrf()).cookie(staff)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private Map<String, Object> deliveryOption(String fee, boolean active, List<Map<String, Object>> governorates) {
        return Map.of("type", "STANDARD", "nameEn", "Standard", "nameAr", "عادي", "estimateEn", "2-4 days",
                "estimateAr", "٢-٤ أيام", "fee", new BigDecimal(fee), "active", active, "sortOrder", 1,
                "governorates", governorates);
    }

    private List<Integer> stock() {
        return jdbc.sql("select on_hand, reserved from inventory where variant_id = :v").param("v", variant)
                .query((rs, n) -> List.of(rs.getInt(1), rs.getInt(2))).single();
    }

    private void setting(String key, String field, String jsonValue) {
        jdbc.sql("update site_settings set value = jsonb_set(value, cast(:path as text[]), cast(:v as jsonb)) where key = :k")
                .param("path", "{" + field + "}").param("v", jsonValue).param("k", key).update();
    }
}
