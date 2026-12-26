package store.lupinwear.checkout;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import store.lupinwear.cart.CartService;
import store.lupinwear.catalog.application.CatalogQueryService;
import store.lupinwear.shared.ApiException;

@RestController
class BagPreviewController {
    private final PricingService pricing;

    BagPreviewController(PricingService pricing) {
        this.pricing = pricing;
    }

    @GetMapping("/api/v1/catalog/bag-preview")
    PricingService.Preview preview(@RequestParam List<Long> ids, @RequestParam List<Integer> quantities) {
        if (ids.isEmpty() || ids.size() > CartService.MAX_LINES || ids.size() != quantities.size()) {
            throw ApiException.badRequest("INVALID_BAG", "Invalid bag size.");
        }
        Map<Long, Integer> items = new HashMap<>();
        for (int i = 0; i < ids.size(); i++) {
            Integer quantity = quantities.get(i);
            Long id = ids.get(i);
            if (id == null || id < 1 || quantity == null || quantity < 1
                    || quantity > CatalogQueryService.MAX_LINE_QUANTITY || items.put(id, quantity) != null) {
                throw ApiException.badRequest("INVALID_BAG", "Invalid item or quantity.");
            }
        }
        return pricing.preview(items);
    }
}
