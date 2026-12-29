package store.lupinwear.checkout;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * "These pieces together for one price." Each place in a set takes one unit of any product allowed there.
 * A running set applies as often as the bag can fill it, and different sets add up, but a unit counts
 * towards one set only. The dearest units that fit are used, so the customer pays the least.
 */
final class SetDiscount {

    /** {@code pieces}: for each place in the set, the products that can fill it. */
    record SetOffer(long id, BigDecimal price, List<Set<Long>> pieces) {}

    /** {@code used}: the sets that apply, in the order they were given. */
    record Result(BigDecimal discount, List<Long> used) {}

    /** Sets whose best order is searched for; any beyond these are tried last, as they come. */
    private static final int SEARCHED = 5;
    /** A bag with more units than this gets its sets in the order given, so one request stays cheap. */
    private static final int SEARCHED_UNITS = 40;

    static Result calculate(List<SetOffer> offers, Map<Long, Integer> units, Map<Long, BigDecimal> prices) {
        List<SetOffer> possible = offers.stream()
                .filter(o -> !o.pieces().isEmpty() && new Bag(units, prices).add(o).signum() > 0).toList();
        int searched = units.values().stream().mapToInt(Integer::intValue).sum() > SEARCHED_UNITS ? 0
                : Math.min(SEARCHED, possible.size());
        // Sets may want the same unit, so which one takes it first matters: keep the order that saves the most.
        Result best = new Result(BigDecimal.ZERO, List.of());
        for (List<SetOffer> order : orders(possible.subList(0, searched))) {
            List<SetOffer> all = new ArrayList<>(order);
            all.addAll(possible.subList(searched, possible.size()));
            Result result = inOrder(all, units, prices);
            if (result.discount().compareTo(best.discount()) > 0) {
                best = result;
            }
        }
        List<Long> used = best.used();
        return new Result(best.discount(), offers.stream().map(SetOffer::id).filter(used::contains).toList());
    }

    private static Result inOrder(List<SetOffer> order, Map<Long, Integer> units, Map<Long, BigDecimal> prices) {
        Bag bag = new Bag(units, prices);
        BigDecimal discount = BigDecimal.ZERO;
        List<Long> used = new ArrayList<>();
        for (SetOffer offer : order) {
            for (BigDecimal saving = bag.add(offer); saving.signum() > 0; saving = bag.add(offer)) {
                discount = discount.add(saving);
                if (!used.contains(offer.id())) used.add(offer.id());
            }
        }
        return new Result(discount, used);
    }

    /** The units not yet in a set, and which product fills each place so far. */
    private static final class Bag {
        private record Place(Set<Long> allowed, long product) {}

        private final Map<Long, BigDecimal> prices;
        private Map<Long, Integer> left;
        private List<Place> places = new ArrayList<>();

        Bag(Map<Long, Integer> units, Map<Long, BigDecimal> prices) {
            this.left = new HashMap<>(units);
            this.prices = prices;
        }

        /** Adds one more of this set and returns what it saves; zero, and no change, if it does not fit or save. */
        BigDecimal add(SetOffer offer) {
            Map<Long, Integer> leftBefore = new HashMap<>(left);
            List<Place> placesBefore = new ArrayList<>(places);
            BigDecimal worth = BigDecimal.ZERO;
            for (Set<Long> allowed : offer.pieces()) {
                BigDecimal price = fill(allowed);
                worth = price == null ? null : worth.add(price);
                if (worth == null) break;
            }
            if (worth != null && worth.compareTo(offer.price()) > 0) {
                return worth.subtract(offer.price());
            }
            left = leftBefore;
            places = placesBefore;
            return BigDecimal.ZERO;
        }

        /**
         * Fills one more place with the dearest free unit that can be had, moving earlier places to another
         * unit they also allow when that frees one. Null when there is none.
         */
        private BigDecimal fill(Set<Long> allowed) {
            // Reachable products, each with the earlier place that would move to it (-1: the new place itself).
            Map<Long, Integer> via = new LinkedHashMap<>();
            allowed.stream().filter(left::containsKey).sorted().forEach(p -> via.put(p, -1));
            List<Long> queue = new ArrayList<>(via.keySet());
            Set<Integer> moved = new HashSet<>();
            Long best = null;
            for (int i = 0; i < queue.size(); i++) {
                long product = queue.get(i);
                if (left.get(product) > 0 && (best == null || prices.get(product).compareTo(prices.get(best)) > 0)) {
                    best = product;
                }
                for (int n = 0; n < places.size(); n++) {
                    if (places.get(n).product() != product || !moved.add(n)) continue;
                    for (long other : places.get(n).allowed()) {
                        if (left.containsKey(other) && via.putIfAbsent(other, n) == null) queue.add(other);
                    }
                }
            }
            if (best == null) return null;
            left.merge(best, -1, Integer::sum);
            long product = best;
            for (int n = via.get(product); n >= 0; n = via.get(product)) {
                Place place = places.get(n);
                places.set(n, new Place(place.allowed(), product));
                product = place.product();
            }
            places.add(new Place(allowed, product));
            return prices.get(best);
        }
    }

    private static List<List<SetOffer>> orders(List<SetOffer> offers) {
        if (offers.isEmpty()) return List.of(List.of());
        List<List<SetOffer>> all = new ArrayList<>();
        for (SetOffer first : offers) {
            List<SetOffer> rest = new ArrayList<>(offers);
            rest.remove(first);
            for (List<SetOffer> tail : orders(rest)) {
                List<SetOffer> order = new ArrayList<>(List.of(first));
                order.addAll(tail);
                all.add(order);
            }
        }
        return all;
    }

    private SetDiscount() {}
}
