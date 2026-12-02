package store.lupinwear.tracking;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import store.lupinwear.content.SiteSettings;

/**
 * Server copy of the TikTok Pixel's CompletePayment event, so TikTok ads still learn from orders when a
 * browser blocks the Pixel. The browser sends the same event with the same event_id ("purchase-" +
 * reference), and TikTok keeps only one. Email, phone and account id are SHA-256 hashed before they
 * leave the server, as TikTok requires.
 */
@Service
public class TiktokEvents {

    private static final Logger log = LoggerFactory.getLogger(TiktokEvents.class);

    private record Order(UUID id, UUID userId, BigDecimal total, String currency, String phone, String email,
            OffsetDateTime placedAt) {
    }

    private final JdbcClient jdbc;
    private final SiteSettings settings;
    private final TiktokGateway tiktok;
    private final Clock clock;
    private final String publicBaseUrl;

    public TiktokEvents(JdbcClient jdbc, SiteSettings settings, TiktokGateway tiktok, Clock clock,
            @Value("${lupin.public-base-url}") String publicBaseUrl) {
        this.jdbc = jdbc;
        this.settings = settings;
        this.tiktok = tiktok;
        this.clock = clock;
        this.publicBaseUrl = publicBaseUrl.replaceAll("/+$", "");
    }

    /** Sends CompletePayment in the background. Does nothing until both the Pixel ID and the token are set. */
    public void purchaseLater(String reference, MetaConversions.Browser browser) {
        String pixel = settings.tiktokPixelId();
        if (pixel == null || !tiktok.configured()) {
            return;
        }
        Thread.ofVirtual().name("tiktok-purchase-" + reference).start(() -> {
            try {
                Map<String, Object> payload = purchasePayload(reference, browser);
                if (payload != null) {
                    tiktok.send(pixel, payload);
                }
            } catch (RuntimeException e) {
                log.warn("TikTok CompletePayment for {} not sent: {}", reference, e.getClass().getSimpleName());
            }
        });
    }

    Map<String, Object> purchasePayload(String reference, MetaConversions.Browser browser) {
        Order order = jdbc.sql("""
                select o.id, o.user_id, o.total, o.currency, o.customer_phone, u.email, o.placed_at
                from orders o join users u on u.id = o.user_id where o.reference = :r""").param("r", reference)
                .query((rs, n) -> new Order(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getBigDecimal(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getObject(7, OffsetDateTime.class)))
                .optional().orElse(null);
        if (order == null) {
            return null;
        }
        List<Map<String, Object>> contents = new ArrayList<>();
        for (Map<String, Object> row : jdbc.sql("select product_id, quantity, unit_price from order_items where order_id = :o order by id")
                .param("o", order.id())
                .query((rs, n) -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("content_id", rs.getObject(1) == null ? "deleted" : String.valueOf(rs.getLong(1)));
                    item.put("content_type", "product");
                    item.put("quantity", rs.getInt(2));
                    item.put("price", rs.getBigDecimal(3));
                    return item;
                })
                .list()) {
            contents.add(row);
        }

        Map<String, Object> user = new LinkedHashMap<>();
        putHashed(user, "email", MetaConversions.normalEmail(order.email()));
        String phone = MetaConversions.normalPhone(order.phone());
        putHashed(user, "phone", phone == null ? null : "+" + phone);
        putHashed(user, "external_id", order.userId().toString());
        if (browser != null) {
            putPlain(user, "ip", browser.ip());
            putPlain(user, "user_agent", browser.userAgent());
            putPlain(user, "ttp", browser.ttp());
            putPlain(user, "ttclid", browser.ttclid());
        }

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("currency", order.currency() == null ? "EGP" : order.currency());
        properties.put("value", order.total());
        properties.put("content_type", "product");
        properties.put("contents", contents);
        properties.put("order_id", reference);

        Map<String, Object> event = new LinkedHashMap<>();
        event.put("event", "CompletePayment");
        event.put("event_time", (order.placedAt() == null ? clock.instant() : order.placedAt().toInstant()).getEpochSecond());
        event.put("event_id", "purchase-" + reference);
        event.put("user", user);
        event.put("page", Map.of("url", publicBaseUrl + "/checkout"));
        event.put("properties", properties);
        return Map.of("data", List.of(event));
    }

    private static void putHashed(Map<String, Object> user, String key, String value) {
        if (value != null && !value.isBlank()) {
            user.put(key, MetaConversions.sha256(value));
        }
    }

    private static void putPlain(Map<String, Object> user, String key, String value) {
        if (value != null && !value.isBlank()) {
            user.put(key, value);
        }
    }
}
