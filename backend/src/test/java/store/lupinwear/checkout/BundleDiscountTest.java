package store.lupinwear.checkout;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import store.lupinwear.checkout.BundleDiscount.Item;

class BundleDiscountTest {
    @Test
    void groupsAndRemainders() {
        for (int n = 0; n <= 10; n++) {
            check(2, 1, BigDecimal.valueOf(450L * (n / 3)), new Item(BigDecimal.valueOf(450), n));
        }
    }

    @Test
    void cheapestUnitsAcrossLines() {
        Item cheap = new Item(new BigDecimal("399.99"), 1);
        Item regular = new Item(new BigDecimal("550.00"), 2);
        Item premium = new Item(new BigDecimal("700.00"), 3);
        check(2, 1, new BigDecimal("399.99"), regular, cheap);
        check(2, 1, new BigDecimal("949.99"), premium, cheap, regular);
        check(1, 2, new BigDecimal("2199.99"), cheap, regular, premium);
        check(2, 1, new BigDecimal("1100"), premium, regular, new Item(BigDecimal.valueOf(750), 1));
    }

    private static void check(int paid, int free, BigDecimal expected, Item... items) {
        assertEquals(0, expected.compareTo(BundleDiscount.calculate(paid, free, List.of(items))));
    }
}
