import { describe, expect, it } from "vitest";
import { ga4Params, startGa4, startPixel, startTiktok, tiktokParams, track } from "./pixel";

describe("tracking event shapes", () => {
  it("turns Meta's product params into TikTok contents", () => {
    expect(
      tiktokParams({ content_ids: ["42"], content_type: "product", content_name: "Jacket", value: 900, currency: "EGP", num_items: 2 }),
    ).toEqual({
      contents: [{ content_id: "42", content_type: "product", quantity: 2, content_name: "Jacket" }],
      content_type: "product",
      value: 900,
      currency: "EGP",
    });
  });

  it("turns Meta's product params into GA4 items, with the order reference on purchases", () => {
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
  });

  it("sends nothing extra when there are no products or values", () => {
    expect(tiktokParams()).toEqual({});
    expect(ga4Params()).toEqual({});
  });

  it("does not start a platform with a missing or malformed ID", () => {
    expect(startPixel("abc")).toBe(false);
    expect(startTiktok("<script>")).toBe(false);
    expect(startGa4("UA-1234-1")).toBe(false);
    expect(startTiktok(null)).toBe(false);
  });

  it("loads TikTok and GA4 from their own hosts and sends each event to both", () => {
    expect(startTiktok("C4ABCDEF1234567890AB")).toBe(true);
    expect(startGa4("G-ABC123XYZ")).toBe(true);
    const sources = Array.from(document.head.querySelectorAll("script")).map((s) => s.src);
    expect(sources).toContain("https://analytics.tiktok.com/i18n/pixel/events.js?sdkid=C4ABCDEF1234567890AB&lib=ttq");
    expect(sources).toContain("https://www.googletagmanager.com/gtag/js?id=G-ABC123XYZ");

    track("Purchase", { value: 1060, currency: "EGP", num_items: 1 }, "purchase-LP-10000");
    expect(window.ttq).toContainEqual(["track", "CompletePayment", { value: 1060, currency: "EGP" }, { event_id: "purchase-LP-10000" }]);
    const last = window.dataLayer!.at(-1) as IArguments;
    expect(Array.from(last)).toEqual(["event", "purchase", { value: 1060, currency: "EGP", transaction_id: "LP-10000" }]);
  });
});
