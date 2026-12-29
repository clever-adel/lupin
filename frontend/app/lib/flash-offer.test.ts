import { describe, expect, it } from "vitest";
import { flashWindow, offerCovers, offerPrice, timeLeft } from "./flash-offer";
import type { FlashOffer } from "./types";

const offer: FlashOffer = {
  id: 1, nameEn: "48h", nameAr: "٤٨ ساعة", type: "PERCENT", value: 15, minOrderValue: 0,
  endsAt: "2026-12-31T20:00:00Z", productSlugs: ["hoodie"],
};

describe("flash offer", () => {
  it("takes the percentage off the current price, sale price included", () => {
    expect(offerPrice([offer], { slug: "hoodie", price: 900, salePrice: 690 })).toBe(586.5);
    expect(offerPrice([offer], { slug: "hoodie", price: 900 })).toBe(765);
  });

  it("leaves pieces outside the offer alone, and covers everything without a list", () => {
    expect(offerPrice([offer], { slug: "jacket", price: 900 })).toBeUndefined();
    expect(offerCovers({ ...offer, productSlugs: null }, "jacket")).toBe(true);
    expect(offerPrice([], { slug: "hoodie", price: 900 })).toBeUndefined();
  });

  it("shows no piece price when the discount depends on the whole order", () => {
    expect(offerPrice([{ ...offer, minOrderValue: 1000 }], { slug: "hoodie", price: 900 })).toBeUndefined();
    expect(offerPrice([{ ...offer, type: "BUY_X_GET_Y", value: 0 }], { slug: "hoodie", price: 900 })).toBeUndefined();
    expect(offerPrice([{ ...offer, type: "FIXED", value: 100 }], { slug: "hoodie", price: 900 })).toBeUndefined();
  });

  it("shows no piece price for a set price", () => {
    expect(offerPrice([{ ...offer, type: "SET_PRICE", value: 999 }], { slug: "hoodie", price: 900 })).toBeUndefined();
  });

  it("counts hours past 24 and stops at zero", () => {
    const end = Date.parse(offer.endsAt);
    expect(timeLeft(offer.endsAt, end - 48 * 3_600_000)).toBe("48:00:00");
    expect(timeLeft(offer.endsAt, end - 61_000)).toBe("00:01:01");
    expect(timeLeft(offer.endsAt, end + 5_000)).toBe("00:00:00");
  });

  it("runs exactly 48 hours", () => {
    const { startsAt, endsAt } = flashWindow(new Date("2026-12-29T20:00:00Z"));
    expect(startsAt).toBe("2026-12-29T20:00:00.000Z");
    expect(endsAt).toBe("2026-12-31T20:00:00.000Z");
  });
});
