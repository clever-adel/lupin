import { beforeEach, describe, expect, it, vi } from "vitest";

async function freshPixel() {
  vi.resetModules();
  delete window.fbq;
  delete window._fbq;
  return import("./pixel");
}

function sent() {
  return (window.fbq?.queue ?? []).map((args) => args.slice(0, 2));
}

describe("Meta Pixel", () => {
  beforeEach(() => {
    window.localStorage.clear();
  });

  it("keeps a page's event sent before the Pixel starts and sends it after the PageView", async () => {
    const { flushWaiting, startPixel, track } = await freshPixel();
    // A product page opened straight from an ad: its effect runs before the layout starts the Pixel.
    track("ViewContent", { content_ids: ["7"] });
    expect(startPixel("123456789012345")).toBe(true);
    track("PageView");
    flushWaiting(true);
    expect(sent()).toEqual([
      ["init", "123456789012345"],
      ["track", "PageView"],
      ["track", "ViewContent"],
    ]);
  });

  it("drops held events when the Pixel is off", async () => {
    const { flushWaiting, startPixel, track } = await freshPixel();
    track("ViewContent");
    expect(startPixel("")).toBe(false);
    flushWaiting(false);
    expect(startPixel("123456789012345")).toBe(true);
    flushWaiting(true);
    expect(sent()).toEqual([["init", "123456789012345"]]);
  });

  it("sends Purchase from an order page opened before the Pixel started, once", async () => {
    const { flushWaiting, startPixel, trackPurchaseOnce } = await freshPixel();
    trackPurchaseOnce("LP-10002", 790, 1);
    startPixel("123456789012345");
    flushWaiting(true);
    trackPurchaseOnce("LP-10002", 790, 1);
    expect(sent().filter(([, e]) => e === "Purchase")).toHaveLength(1);
  });
});

describe("TikTok Pixel and Google Analytics 4", () => {
  beforeEach(() => {
    window.localStorage.clear();
    delete window.ttq;
    delete window.dataLayer;
    delete window.gtag;
  });

  it("turns Meta's product params into TikTok contents and GA4 items", async () => {
    const { ga4Params, tiktokParams } = await freshPixel();
    expect(
      tiktokParams({ content_ids: ["42"], content_type: "product", content_name: "Jacket", value: 900, currency: "EGP", num_items: 2 }),
    ).toEqual({
      contents: [{ content_id: "42", content_type: "product", quantity: 2, content_name: "Jacket" }],
      content_type: "product",
      value: 900,
      currency: "EGP",
    });
    expect(ga4Params({ content_ids: ["42"], value: 450, currency: "EGP" })).toEqual({
      items: [{ item_id: "42", quantity: 1 }],
      value: 450,
      currency: "EGP",
    });
    expect(ga4Params({ value: 1060, currency: "EGP", num_items: 1 }, "LP-10000")).toEqual({
      value: 1060,
      currency: "EGP",
      transaction_id: "LP-10000",
    });
    expect(tiktokParams()).toEqual({});
    expect(ga4Params()).toEqual({});
  });

  it("does not start a platform with a missing or malformed ID", async () => {
    const { startGa4, startTiktok } = await freshPixel();
    expect(startTiktok("<script>")).toBe(false);
    expect(startTiktok(null)).toBe(false);
    expect(startGa4("UA-1234-1")).toBe(false);
  });

  it("loads both from their own hosts and sends a held purchase to both, once", async () => {
    const { flushWaiting, startTracking, track, trackPurchaseOnce } = await freshPixel();
    trackPurchaseOnce("LP-10000", 1060, 1); // order page opened before tracking started
    expect(startTracking({ tiktokPixelId: "C4ABCDEF1234567890AB", ga4MeasurementId: "G-ABC123XYZ" })).toBe(true);
    track("PageView");
    flushWaiting(true);
    trackPurchaseOnce("LP-10000", 1060, 1);

    const sources = Array.from(document.head.querySelectorAll("script")).map((s) => s.src);
    expect(sources).toContain("https://analytics.tiktok.com/i18n/pixel/events.js?sdkid=C4ABCDEF1234567890AB&lib=ttq");
    expect(sources).toContain("https://www.googletagmanager.com/gtag/js?id=G-ABC123XYZ");

    const tiktokPurchases = (window.ttq as unknown as unknown[][]).filter((c) => c[0] === "track" && c[1] === "CompletePayment");
    expect(tiktokPurchases).toEqual([
      ["track", "CompletePayment", { value: 1060, currency: "EGP" }, { event_id: "purchase-LP-10000" }],
    ]);
    const gaEvents = window.dataLayer!.map((a) => Array.from(a as IArguments)).filter((a) => a[0] === "event");
    expect(gaEvents.map((a) => a[1])).toEqual(["page_view", "purchase"]);
    expect(gaEvents[1]?.[2]).toEqual({ value: 1060, currency: "EGP", transaction_id: "LP-10000" });
  });
});

describe("TikTok ad click", () => {
  it("remembers a valid ttclid from the address and ignores a strange one", async () => {
    const { rememberTiktokClick } = await freshPixel();
    window.history.replaceState(null, "", "/products/jacket?ttclid=E.C.P.click123");
    rememberTiktokClick();
    expect(document.cookie).toContain("ttclid=E.C.P.click123");
    window.history.replaceState(null, "", "/products/jacket?ttclid=%3Cscript%3E");
    rememberTiktokClick();
    expect(document.cookie).not.toContain("<script>");
    window.history.replaceState(null, "", "/");
  });
});
