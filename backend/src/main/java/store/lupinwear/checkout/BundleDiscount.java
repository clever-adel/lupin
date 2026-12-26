package store.lupinwear.checkout;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;

final class BundleDiscount {
    record Item(BigDecimal price, int quantity) {}

    // Count complete groups, then discount the cheapest eligible units across the bag.
    static int freeUnits(int paid, int free, int units) {
        return units / (paid + free) * free;
    }

    static BigDecimal calculate(int paid, int free, List<Item> items) {
        int units = items.stream().mapToInt(Item::quantity).sum();
        int remaining = freeUnits(paid, free, units);
        BigDecimal discount = BigDecimal.ZERO;
        for (Item item : items.stream().sorted(Comparator.comparing(Item::price)).toList()) {
            if (remaining == 0) break;
            int count = Math.min(remaining, item.quantity());
            discount = discount.add(item.price().multiply(BigDecimal.valueOf(count)));
            remaining -= count;
        }
        return discount;
    }
}
