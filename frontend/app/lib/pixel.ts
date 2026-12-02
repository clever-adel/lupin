/**
 * Ads and analytics tracking on the storefront: the Meta (Facebook / Instagram) Pixel, the TikTok
 * Pixel and Google Analytics 4. Each is off until the owner pastes its ID in the dashboard
 * (Settings → Ads tracking). Loaded on the storefront only, never in the dashboard.
 *
 * Pages call `track()` with Meta's event names; each started platform gets the same event under its
 * own name (TikTok: ViewContent, AddToCart, InitiateCheckout, CompletePayment, Contact; GA4:
 * view_item, add_to_cart, begin_checkout, purchase, contact).
 *
 * Meta's Purchase is also sent by the server (Conversions API) with the same event id, and Meta keeps one.
 */

type Fbq = ((...args: unknown[]) => void) & { queue?: unknown[][]; loaded?: boolean; version?: string };

type Ttq = unknown[] & {
  methods?: string[];
  setAndDefer?: (target: Record<string, unknown>, method: string) => void;
  instance?: (id: string) => unknown;
  load?: (id: string, options?: Record<string, unknown>) => void;
  page?: () => void;
  track?: (event: string, params?: Record<string, unknown>, options?: Record<string, unknown>) => void;
  _i?: Record<string, unknown[] & { _u?: string }>;
  _t?: Record<string, number>;
  _o?: Record<string, unknown>;
};

declare global {
  interface Window {
    fbq?: Fbq;
    _fbq?: Fbq;
    ttq?: Ttq;
    TiktokAnalyticsObject?: string;
    dataLayer?: unknown[];
    gtag?: (...args: unknown[]) => void;
  }
}

export type TrackingIds = {
  metaPixelId?: string | null;
  tiktokPixelId?: string | null;
  ga4MeasurementId?: string | null;
};

let started: string | null = null;
let startedTiktok: string | null = null;
let startedGa4: string | null = null;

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
    addScript("https://connect.facebook.net/en_US/fbevents.js");
  }
  window.fbq("init", pixelId);
  started = pixelId;
  return true;
}

/** TikTok's loader (their snippet, written out): calls are queued until events.js arrives. */
export function startTiktok(pixelId: string | null | undefined): boolean {
  if (typeof window === "undefined" || !pixelId || !/^[A-Z0-9]{15,30}$/.test(pixelId)) return false;
  if (startedTiktok === pixelId) return true;
  window.TiktokAnalyticsObject = "ttq";
  const ttq: Ttq = window.ttq ?? ([] as unknown as Ttq);
  window.ttq = ttq;
  ttq.methods = [
    "page", "track", "identify", "instances", "debug", "on", "off", "once", "ready", "alias", "group",
    "enableCookie", "disableCookie", "holdConsent", "revokeConsent", "grantConsent",
  ];
  ttq.setAndDefer = (target, method) => {
    target[method] = (...args: unknown[]) => {
      (target as unknown as unknown[]).push([method, ...args]);
    };
  };
  for (const method of ttq.methods) ttq.setAndDefer(ttq as unknown as Record<string, unknown>, method);
  ttq.instance = (id: string) => {
    const instance = ttq._i?.[id] ?? [];
    for (const method of ttq.methods!) ttq.setAndDefer!(instance as unknown as Record<string, unknown>, method);
    return instance;
  };
  ttq.load = (id: string, options?: Record<string, unknown>) => {
    const url = "https://analytics.tiktok.com/i18n/pixel/events.js";
    ttq._i = ttq._i ?? {};
    ttq._i[id] = [] as unknown[] & { _u?: string };
    ttq._i[id]._u = url;
    ttq._t = ttq._t ?? {};
    ttq._t[id] = Date.now();
    ttq._o = ttq._o ?? {};
    ttq._o[id] = options ?? {};
    addScript(`${url}?sdkid=${encodeURIComponent(id)}&lib=ttq`);
  };
  ttq.load(pixelId);
  rememberTiktokClick();
  startedTiktok = pixelId;
  return true;
}

/**
 * A shopper who taps a TikTok ad lands with ?ttclid=... in the address. Kept for 30 days in a cookie so
 * the server's copy of the order (TikTok Events API) can say which ad click it came from.
 */
export function rememberTiktokClick(): void {
  const click = new URLSearchParams(window.location.search).get("ttclid");
  if (!click || click.length > 300 || !/^[\w.-]+$/.test(click)) return;
  document.cookie = `ttclid=${click}; Max-Age=${30 * 24 * 3600}; Path=/; SameSite=Lax; Secure`;
}

/** Google's gtag.js. Page views are sent by `track("PageView")` on each route change, not automatically. */
export function startGa4(measurementId: string | null | undefined): boolean {
  if (typeof window === "undefined" || !measurementId || !/^G-[A-Z0-9]{4,15}$/.test(measurementId)) return false;
  if (startedGa4 === measurementId) return true;
  window.dataLayer = window.dataLayer ?? [];
  if (!window.gtag) {
    // gtag.js reads the `arguments` objects pushed here, as in Google's own snippet.
    window.gtag = function gtag() {
      // eslint-disable-next-line prefer-rest-params
      window.dataLayer!.push(arguments);
    };
    addScript(`https://www.googletagmanager.com/gtag/js?id=${encodeURIComponent(measurementId)}`);
    window.gtag("js", new Date());
  }
  window.gtag("config", measurementId, { send_page_view: false, currency: "EGP" });
  startedGa4 = measurementId;
  return true;
}

/** Starts every platform that has an ID. True when at least one is on. */
export function startTracking(ids: TrackingIds): boolean {
  const meta = startPixel(ids.metaPixelId);
  const tiktok = startTiktok(ids.tiktokPixelId);
  const ga4 = startGa4(ids.ga4MeasurementId);
  return meta || tiktok || ga4;
}

export type PixelEvent = "PageView" | "ViewContent" | "AddToCart" | "InitiateCheckout" | "Purchase" | "Contact";

const TIKTOK_EVENT: Record<Exclude<PixelEvent, "PageView">, string> = {
  ViewContent: "ViewContent",
  AddToCart: "AddToCart",
  InitiateCheckout: "InitiateCheckout",
  Purchase: "CompletePayment",
  Contact: "Contact",
};

const GA4_EVENT: Record<Exclude<PixelEvent, "PageView">, string> = {
  ViewContent: "view_item",
  AddToCart: "add_to_cart",
  InitiateCheckout: "begin_checkout",
  Purchase: "purchase",
  Contact: "contact",
};

/** Meta-style params (content_ids, content_name, value, currency, num_items) in TikTok's shape. */
export function tiktokParams(params: Record<string, unknown> = {}): Record<string, unknown> {
  const out: Record<string, unknown> = {};
  const ids = Array.isArray(params.content_ids) ? (params.content_ids as unknown[]).map(String) : [];
  const quantity = typeof params.num_items === "number" ? params.num_items : 1;
  if (ids.length) {
    out.contents = ids.map((id) => ({
      content_id: id,
      content_type: "product",
      quantity,
      ...(typeof params.content_name === "string" ? { content_name: params.content_name } : {}),
    }));
    out.content_type = "product";
  }
  if (typeof params.value === "number") out.value = params.value;
  if (typeof params.currency === "string") out.currency = params.currency;
  return out;
}

/** Meta-style params in GA4's shape; `transactionId` only for purchases. */
export function ga4Params(params: Record<string, unknown> = {}, transactionId?: string): Record<string, unknown> {
  const out: Record<string, unknown> = {};
  const ids = Array.isArray(params.content_ids) ? (params.content_ids as unknown[]).map(String) : [];
  const quantity = typeof params.num_items === "number" ? params.num_items : 1;
  if (ids.length) {
    out.items = ids.map((id) => ({
      item_id: id,
      quantity,
      ...(typeof params.content_name === "string" ? { item_name: params.content_name } : {}),
    }));
  }
  if (typeof params.value === "number") out.value = params.value;
  if (typeof params.currency === "string") out.currency = params.currency;
  if (transactionId) out.transaction_id = transactionId;
  return out;
}

type Queued = [PixelEvent, Record<string, unknown> | undefined, string | undefined];

/**
 * Events a page sends before tracking starts. A page's effects run before the layout's, so on the first
 * page a shopper lands on (a product page opened from an ad, an order page) its event would otherwise be
 * lost. The layout sends them right after the PageView, or drops them when every platform is off.
 */
let waiting: Queued[] = [];
const MAX_WAITING = 20;

function anyStarted(): boolean {
  return Boolean(started || startedTiktok || startedGa4);
}

/** Sends one event to every started platform. */
function send([event, params, eventId]: Queued): void {
  if (started && window.fbq) {
    if (eventId) window.fbq("track", event, params ?? {}, { eventID: eventId });
    else window.fbq("track", event, params ?? {});
  }
  if (startedTiktok && window.ttq) {
    if (event === "PageView") window.ttq.page?.();
    else window.ttq.track?.(TIKTOK_EVENT[event], tiktokParams(params), eventId ? { event_id: eventId } : undefined);
  }
  if (startedGa4 && window.gtag) {
    if (event === "PageView") {
      window.gtag("event", "page_view", { page_location: window.location.href, page_title: document.title });
    } else {
      const reference = event === "Purchase" && eventId?.startsWith("purchase-") ? eventId.slice("purchase-".length) : undefined;
      window.gtag("event", GA4_EVENT[event], ga4Params(params, reference));
    }
  }
}

/** Sends now while any platform is on; before tracking starts, holds the event for {@link flushWaiting}. */
export function track(event: PixelEvent, params?: Record<string, unknown>, eventId?: string): void {
  if (typeof window === "undefined") return;
  if (!anyStarted()) {
    if (waiting.length < MAX_WAITING) waiting.push([event, params, eventId]);
    return;
  }
  send([event, params, eventId]);
}

/** Called by the layout once it knows whether tracking is on: sends the held events, or drops them. */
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
    /* storage blocked: Meta and TikTok still drop the repeat by its event id */
  }
  track("Purchase", { currency: "EGP", value, num_items: items }, `purchase-${reference}`);
}

function addScript(src: string): void {
  const script = document.createElement("script");
  script.async = true;
  script.src = src;
  document.head.appendChild(script);
}
