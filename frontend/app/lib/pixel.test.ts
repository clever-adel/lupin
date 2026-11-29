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
