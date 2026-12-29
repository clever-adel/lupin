import type { FlashOffer } from "./types";

export const FLASH_HOURS = 48;

interface Priced {
  slug: string;
  price: number;
  salePrice?: number;
}

export function offerCovers(offer: FlashOffer | null | undefined, slug: string): offer is FlashOffer {
  return !!offer && (!offer.productSlugs || offer.productSlugs.includes(slug));
}

/**
 * The piece's price during the offer, or undefined when the offer does not give each piece its own price
 * (an amount off the order, free delivery, buy X get Y, a set price, or a minimum order). The server charges the same:
 * a percentage of the current price, sale price included.
 */
export function offerPrice(offers: FlashOffer[], product: Priced): number | undefined {
  // The server announces at most one offer that is not a set price, so there is at most one piece price.
  const offer = offers.find((o) => o.type === "PERCENT");
  if (!offerCovers(offer, product.slug) || offer.minOrderValue > 0) return undefined;
  const now = product.salePrice ?? product.price;
  return Math.round(now * (100 - offer.value)) / 100;
}

/** "47:59:08": hours keep counting past 24, so a 48-hour offer reads as 48 hours. */
export function timeLeft(endsAt: string, now: number): string {
  const seconds = Math.max(0, Math.ceil((Date.parse(endsAt) - now) / 1000));
  return [Math.floor(seconds / 3600), Math.floor(seconds / 60) % 60, seconds % 60]
    .map((n) => String(n).padStart(2, "0")).join(":");
}

/** Start and end for an offer that runs 48 hours from `now`. */
export function flashWindow(now: Date): { startsAt: string; endsAt: string } {
  return { startsAt: now.toISOString(), endsAt: new Date(now.getTime() + FLASH_HOURS * 3_600_000).toISOString() };
}
