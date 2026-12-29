package store.lupinwear.checkout;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import store.lupinwear.checkout.SetDiscount.SetOffer;

class SetDiscountTest {
    private static final Map<Long, BigDecimal> PRICES = Map.of(1L, BigDecimal.valueOf(100), 2L, BigDecimal.valueOf(100),
            3L, BigDecimal.valueOf(100), 4L, BigDecimal.valueOf(100));

    private static SetOffer set(long id, int price, Long... products) {
        return new SetOffer(id, BigDecimal.valueOf(price), java.util.Arrays.stream(products).map(Set::of).toList());
    }

    private static SetOffer choice(long id, int price, List<Set<Long>> pieces) {
        return new SetOffer(id, BigDecimal.valueOf(price), pieces);
    }

    private static int discount(List<SetOffer> offers, Map<Long, Integer> units) {
        return SetDiscount.calculate(offers, units, PRICES).discount().intValueExact();
    }

    @Test
    void countsCompleteSetsOnly() {
        List<SetOffer> offers = List.of(set(1, 150, 1L, 2L));
        assertThat(discount(offers, Map.of(1L, 3))).isZero();
        assertThat(discount(offers, Map.of(1L, 3, 2L, 2))).isEqualTo(100);
    }

    @Test
    void anyAllowedProductFillsAPlace() {
        // Two hoodies of the customer's choice (1, 2 or 3) and piece 4.
        List<SetOffer> offers = List.of(choice(1, 200, List.of(Set.of(1L, 2L, 3L), Set.of(1L, 2L, 3L), Set.of(4L))));
        assertThat(discount(offers, Map.of(1L, 1, 3L, 1, 4L, 1))).isEqualTo(100);
        assertThat(discount(offers, Map.of(2L, 2, 4L, 1))).isEqualTo(100); // the same hoodie twice
        assertThat(discount(offers, Map.of(2L, 1, 4L, 1))).isZero();
        assertThat(discount(offers, Map.of(1L, 1, 2L, 3, 4L, 2))).isEqualTo(200);
    }

    @Test
    void usesTheDearestUnitsAndMovesThemWhenAPlaceNeedsOne() {
        Map<Long, BigDecimal> prices = Map.of(1L, BigDecimal.valueOf(300), 2L, BigDecimal.valueOf(200), 3L, BigDecimal.valueOf(100));
        SetOffer two = choice(1, 150, List.of(Set.of(1L, 2L, 3L), Set.of(1L)));
        // 1 must go to the second place, so the first takes 2, the dearest of the rest.
        assertThat(SetDiscount.calculate(List.of(two), Map.of(1L, 1, 2L, 1, 3L, 1), prices).discount())
                .isEqualByComparingTo("350");
        // Both units of 1 are needed for two sets, though one set alone would like to use them both.
        assertThat(SetDiscount.calculate(List.of(two), Map.of(1L, 2, 2L, 1, 3L, 1), prices).discount())
                .isEqualByComparingTo("600");
    }

    @Test
    void aPlaceNothingCanFillStopsTheSet() {
        assertThat(discount(List.of(choice(1, 50, List.of(Set.of(1L), Set.of()))), Map.of(1L, 5))).isZero();
    }

    @Test
    void matchesTryingEveryCombination() {
        // One place of three products, one of two, checked against brute force on random small bags.
        java.util.Random random = new java.util.Random(7);
        for (int round = 0; round < 300; round++) {
            Map<Long, Integer> units = new java.util.HashMap<>();
            Map<Long, BigDecimal> prices = new java.util.HashMap<>();
            for (long p = 1; p <= 4; p++) {
                units.put(p, random.nextInt(3));
                prices.put(p, BigDecimal.valueOf(50 + random.nextInt(200)));
            }
            SetOffer offer = choice(1, 120, List.of(Set.of(1L, 2L, 3L), Set.of(1L, 2L, 3L), Set.of(3L, 4L)));
            assertThat(SetDiscount.calculate(List.of(offer), units, prices).discount()).as("%s %s", units, prices)
                    .isEqualByComparingTo(brute(offer, units, prices));
        }
    }

    private static BigDecimal brute(SetOffer offer, Map<Long, Integer> units, Map<Long, BigDecimal> prices) {
        BigDecimal best = BigDecimal.ZERO;
        for (long a : offer.pieces().get(0)) for (long b : offer.pieces().get(1)) for (long c : offer.pieces().get(2)) {
            Map<Long, Integer> left = new java.util.HashMap<>(units);
            List.of(a, b, c).forEach(p -> left.merge(p, -1, Integer::sum));
            if (left.values().stream().anyMatch(n -> n < 0)) continue;
            BigDecimal here = prices.get(a).add(prices.get(b)).add(prices.get(c)).subtract(offer.price());
            best = best.max(here.add(brute(offer, left, prices)));
        }
        return best;
    }

    @Test
    void neverRaisesThePrice() {
        assertThat(discount(List.of(set(1, 250, 1L, 2L)), Map.of(1L, 1, 2L, 1))).isZero();
    }

    @Test
    void sharedPiecesGoWhereTheySaveMost() {
        // The best single set (2+3, saving 60) would block two others that save 50 each.
        List<SetOffer> offers = List.of(set(1, 140, 2L, 3L), set(2, 150, 1L, 2L), set(3, 150, 3L, 4L));
        var result = SetDiscount.calculate(offers, Map.of(1L, 1, 2L, 1, 3L, 1, 4L, 1), PRICES);
        assertThat(result.discount()).isEqualByComparingTo("100");
        assertThat(result.used()).containsExactly(2L, 3L);
    }
}
