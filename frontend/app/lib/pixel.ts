/**
 * Meta (Facebook / Instagram) Pixel. Off until the owner pastes a Pixel ID in the dashboard
 * (Settings → Ads tracking). Loaded on the storefront only, never in the dashboard.
 *
 * Purchase is also sent by the server (Conversions API) with the same event id, and Meta keeps one.
 */

type Fbq = ((...args: unknown[]) => void) & { queue?: unknown[][]; loaded?: boolean; version?: string };

declare global {
  interface Window {
    fbq?: Fbq;
    _fbq?: Fbq;
  }
}

let started: string | null = null;

/** Meta's loader, written out (no inline script, so the page's script policy stays strict). */
export function startPixel(pixelId: string | null | undefined): boolean {
  if (typeof window === "undefined" || !pixelId || !/^\d{10,20}$/.test(pixelId)) return false;
  if (started === pixelId) return true;
  if (!window.fbq) {
    const fbq: Fbq = (...args: unknown[]) => {
      fbq.queue!.push(args);
    };
    fbq.queue = [];
    fbq.loaded = true;
    fbq.version = "2.0";
    window.fbq = fbq;
    window._fbq = fbq;
    const script = document.createElement("script");
    script.async = true;
    script.src = "https://connect.facebook.net/en_US/fbevents.js";
    document.head.appendChild(script);
  }
  window.fbq("init", pixelId);
  started = pixelId;
  return true;
}

export type PixelEvent = "PageView" | "ViewContent" | "AddToCart" | "InitiateCheckout" | "Purchase" | "Contact";

type Queued = [PixelEvent, Record<string, unknown> | undefined, string | undefined];

/**
 * Events a page sends before the Pixel starts. A page's effects run before the layout's, so on the first
 * page a shopper lands on (a product page opened from an ad, an order page) its event would otherwise be
 * lost. The layout sends them right after the PageView, or drops them when the Pixel is off.
 */
let waiting: Queued[] = [];
const MAX_WAITING = 20;

function send([event, params, eventId]: Queued) {
  if (!window.fbq) return;
  if (eventId) window.fbq("track", event, params ?? {}, { eventID: eventId });
  else window.fbq("track", event, params ?? {});
}

/** Sends now while the Pixel is on; before it starts, holds the event for {@link flushWaiting}. */
export function track(event: PixelEvent, params?: Record<string, unknown>, eventId?: string): void {
  if (typeof window === "undefined") return;
  if (!started) {
    if (waiting.length < MAX_WAITING) waiting.push([event, params, eventId]);
    return;
  }
  send([event, params, eventId]);
}

/** Called by the layout once it knows whether the Pixel is on: sends the held events, or drops them. */
export function flushWaiting(on: boolean): void {
  const held = waiting;
  waiting = [];
  if (on) held.forEach(send);
}

/** Purchase once per order in this browser, even if the order page is opened again. */
export function trackPurchaseOnce(reference: string, value: number, items: number): void {
  const key = `lupin.px.${reference}`;
  try {
    if (localStorage.getItem(key)) return;
    localStorage.setItem(key, "1");
  } catch {
    /* storage blocked: Meta still drops the repeat by its event id */
  }
  track("Purchase", { currency: "EGP", value, num_items: items }, `purchase-${reference}`);
}
