import type { ProductDetail } from "./types";

/** What a set card needs of a product; the page is sent no more than this. */
export type SetPiece = Pick<ProductDetail, "id" | "slug" | "nameEn" | "nameAr" | "price" | "salePrice" | "category"> & {
  colors: (Pick<ProductDetail["colors"][number], "nameEn" | "nameAr" | "variants"> & { imageUrl?: string })[];
};

export interface SetOfferPieces {
  offerId: number;
  /** For each place in the set, the products to choose from. */
  places: SetPiece[][];
}

export interface Choice {
  slug: string;
  /** Empty until a size is chosen. */
  variantId: string;
}

export function setPiece(p: ProductDetail): SetPiece {
  return {
    id: p.id, slug: p.slug, nameEn: p.nameEn, nameAr: p.nameAr, price: p.price, salePrice: p.salePrice, category: p.category,
    colors: p.colors.map((c) => ({ nameEn: c.nameEn, nameAr: c.nameAr, variants: c.variants, imageUrl: c.images[0]?.url })),
  };
}

export const inStock = (p: SetPiece) => p.colors.some((c) => c.variants.some((v) => v.available));

/** Pieces sold out in every size are not offered as a choice, unless nothing else is left. */
export function inStockFirst(place: SetPiece[]): SetPiece[] {
  const free = place.filter(inStock);
  return free.length > 0 ? free : place;
}

/** Starts each place on a different product where there are enough, so two hoodies do not open as the same one. */
export function firstChoices(places: SetPiece[][]): Choice[] {
  const taken = new Set<string>();
  return places.map((place) => {
    const piece = place.find((p) => !taken.has(p.slug)) ?? place[0]!;
    taken.add(piece.slug);
    return { slug: piece.slug, variantId: "" };
  });
}

/** One bag line per size, so choosing the same size twice adds two of it. */
export function toLines(choices: Choice[]): { variantId: number; quantity: number }[] {
  const lines = new Map<number, number>();
  for (const { variantId } of choices) lines.set(Number(variantId), (lines.get(Number(variantId)) ?? 0) + 1);
  return [...lines].map(([variantId, quantity]) => ({ variantId, quantity }));
}
