import { expect, test } from "@playwright/test";
import { gotoReady, newVisitor, ownerPassword, signInAsOwner, skipIntro } from "./helpers";

/** A set of products at one price: made in the dashboard, started for 48 hours, bought from the home page. */
test("48-hour set offer: create, stop, run again, and add the set to the bag", async ({ page, browser }) => {
  test.skip(!ownerPassword, "No local owner password (backend/.local-owner-password or E2E_OWNER_PASSWORD).");
  await skipIntro(page);
  const name = `Set ${Date.now()}`;
  await signInAsOwner(page, "/admin/promotions");
  const form = page.locator("section", { has: page.getByRole("heading", { name: "New offer" }) });
  await form.getByLabel("Name customers see (English)").fill(name);
  await form.getByLabel("Name customers see (Arabic)").fill("طقم تجريبي");
  await form.getByLabel("Discount").selectOption("SET_PRICE");
  await form.getByLabel("Price of the whole set (EGP)").fill("111");
  await form.getByLabel("Piece 1 can be").selectOption({ index: 1 }); // the customer's choice from a category
  await expect(form.getByRole("button", { name: "Create and switch on" })).toBeDisabled();
  // Every product, so the row of choices is wider than a phone.
  for (const box of await form.getByRole("group", { name: "Piece 2" }).getByRole("checkbox").all()) await box.check();
  await form.getByRole("button", { name: "Create and switch on" }).click();

  const row = page.getByRole("listitem").filter({ hasText: name });
  await row.getByRole("button", { name: "Switch off" }).click();
  await expect(row.getByRole("button", { name: "Switch on" })).toBeVisible();
  page.on("dialog", (dialog) => dialog.accept());
  await row.getByRole("button", { name: "Run 48 hours now" }).click();
  await expect(row.getByRole("button", { name: "Run 48 hours now" })).toHaveCount(0);
  await expect(row.getByRole("button", { name: "Switch off" })).toBeVisible();

  const shopper = await newVisitor(browser);
  await gotoReady(shopper, "/");
  await expect(shopper.locator("[data-flash-offer]")).toContainText(/4[78]:\d\d:\d\d/);
  await expect(shopper.locator("#offers")).toBeVisible();
  for (const width of [320, 390, 768, 1024, 1280]) {
    await shopper.setViewportSize({ width, height: 844 });
    expect(await shopper.evaluate(() => document.documentElement.scrollWidth - window.innerWidth), `${width}px`).toBeLessThanOrEqual(0);
  }
  const card = shopper.locator("[data-set-offer]").filter({ hasText: name });
  await card.getByRole("button", { name: "Add the set" }).click();
  await expect(card.getByText("Choose a size for each piece.")).toBeVisible();
  // Any piece of that category can fill the first place.
  const choices = card.getByRole("radio");
  if (await choices.count() > 1) {
    await card.locator("label:has(input[type=radio])").last().click(); // the photo, as a customer would
    await expect(choices.last()).toBeChecked();
  }
  for (const select of await card.getByRole("combobox").all()) {
    const free = await select.locator("option:not([disabled])").nth(1).getAttribute("value");
    await select.selectOption(free!);
  }
  await card.getByRole("button", { name: "Add the set" }).click();
  await expect(card.getByText("The set is in your bag.")).toBeVisible();
  await gotoReady(shopper, "/bag");
  await expect(shopper.getByText(name)).toBeVisible();
  await expect(shopper.getByText("EGP 111").first()).toBeVisible();
  await shopper.context().close();

  await row.getByRole("button", { name: "Delete" }).click();
  await expect(row).toHaveCount(0);
});
