package store.lupinwear.content;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The short offers the storefront counts down to: automatic promotions running now that end within three days.
 * Every set price is announced, because sets add up in one order. Of the other kinds only the one ending first
 * is, because an order gets one item discount (D-27): a second advertised price might not be the one applied.
 * Totals are still computed only in PricingService.
 */
@Component
public class FlashOffers {

    /**
     * {@code productSlugs} is null when the offer covers the whole store. {@code setPieces}, for a set price
     * only, lists what the customer can choose from for each place in the set.
     */
    public record FlashOffer(long id, String nameEn, String nameAr, String type, BigDecimal value,
            BigDecimal minOrderValue, Instant endsAt, List<String> productSlugs, List<List<String>> setPieces) {
    }

    private static final int MAX_DAYS = 3;

    private final JdbcClient jdbc;
    private final Clock clock;

    public FlashOffers(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public List<FlashOffer> current() {
        OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        List<FlashOffer> running = jdbc.sql("""
                select id, name_en, name_ar, type, value, min_order_value, ends_at, scope from promotions
                where automatic and active and (starts_at is null or starts_at <= :now)
                  and ends_at > :now and ends_at <= :limit
                order by ends_at, id
                """).param("now", now).param("limit", now.plusDays(MAX_DAYS))
                .query((rs, n) -> {
                    List<List<String>> pieces = "SET_PRICE".equals(rs.getString("type")) ? setPieces(rs.getLong("id")) : null;
                    return new FlashOffer(rs.getLong("id"), rs.getString("name_en"), rs.getString("name_ar"),
                        rs.getString("type"), rs.getBigDecimal("value"), rs.getBigDecimal("min_order_value"),
                        rs.getObject("ends_at", OffsetDateTime.class).toInstant(),
                        pieces != null ? pieces.stream().flatMap(List::stream).distinct().sorted().toList()
                                : "ALL".equals(rs.getString("scope")) ? null : slugs(rs.getLong("id"), rs.getString("scope")),
                        pieces);
                })
                .list();
        Long other = running.stream().filter(o -> !"SET_PRICE".equals(o.type())).map(FlashOffer::id).findFirst()
                .orElse(null);
        return running.stream().filter(o -> "SET_PRICE".equals(o.type()) || other.equals(o.id())).toList();
    }

    private List<List<String>> setPieces(long promotionId) {
        java.util.SortedMap<Integer, List<String>> places = new java.util.TreeMap<>();
        jdbc.sql("""
                select s.position, p.slug from promotion_set_products s
                left join products p on p.id = s.product_id and p.status = 'ACTIVE'
                where s.promotion_id = :p order by s.position, p.display_order nulls first, p.featured desc,
                         p.published_at desc nulls last, p.id desc
                """).param("p", promotionId).query(rs -> {
                    List<String> place = places.computeIfAbsent(rs.getInt(1), k -> new java.util.ArrayList<>());
                    if (rs.getString(2) != null) place.add(rs.getString(2));
                });
        return List.copyOf(places.values());
    }

    /** The same products PricingService discounts; an offer on a category covers the categories under it. */
    private List<String> slugs(long promotionId, String scope) {
        return jdbc.sql("""
                with recursive tree(id) as (
                    select target_id from promotion_targets where promotion_id = :p
                    union
                    select c.id from categories c join tree on c.parent_id = tree.id where :scope = 'CATEGORY')
                select slug from products where status = 'ACTIVE' and deleted_at is null and case :scope
                    when 'DEPARTMENT' then department_id when 'CATEGORY' then category_id
                    when 'COLLECTION' then collection_id when 'PRODUCT' then id end in (select id from tree)
                order by slug
                """).param("p", promotionId).param("scope", scope).query(String.class).list();
    }
}
