import { describe, expect, it } from "vitest";
import { firstChoices, inStockFirst, toLines, type SetPiece } from "./set-offer";

const piece = (slug: string, available = true): SetPiece => ({
  id: 1, slug, nameEn: slug, nameAr: slug, price: 900, category: { slug: "hoodie", nameEn: "Hoodie", nameAr: "هودي" },
  colors: [{ nameEn: "Black", nameAr: "أسود", variants: [{ id: 1, sizeCode: "M", available, maxQuantity: available ? 1 : 0 }] }],
});

describe("set offer choices", () => {
  it("opens two places on different products, and repeats one only when there is no other", () => {
    const hoodies = [piece("a"), piece("b")];
    expect(firstChoices([hoodies, hoodies, [piece("crew")]]).map((c) => c.slug)).toEqual(["a", "b", "crew"]);
    expect(firstChoices([[piece("a")], [piece("a")]]).map((c) => c.slug)).toEqual(["a", "a"]);
  });

  it("leaves sold-out pieces out of the choice while others are left", () => {
    expect(inStockFirst([piece("a", false), piece("b")]).map((p) => p.slug)).toEqual(["b"]);
    expect(inStockFirst([piece("a", false)]).map((p) => p.slug)).toEqual(["a"]);
  });

  it("puts the same size chosen twice in one line of two", () => {
    expect(toLines([{ slug: "a", variantId: "7" }, { slug: "a", variantId: "7" }, { slug: "crew", variantId: "9" }]))
      .toEqual([{ variantId: 7, quantity: 2 }, { variantId: 9, quantity: 1 }]);
  });
});
