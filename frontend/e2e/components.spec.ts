import { expect, test } from "@playwright/test";

test.beforeEach(async ({ page }) => {
  await page.goto("/components");
  await expect(page.getByRole("heading", { name: "Components" })).toBeVisible();
});

test("fits the window without scrolling sideways", async ({ page }) => {
  expect(await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)).toBe(0);
});

test("loads its own fonts", async ({ page }) => {
  const loaded = await page.evaluate(async () => {
    await document.fonts.ready;
    return [...document.fonts].filter((font) => font.status === "loaded").map((font) => font.family.replaceAll('"', ""));
  });
  expect(loaded).toEqual(expect.arrayContaining(["Metamorphous", "Alegreya Sans"]));
});

test("dialog closes on Escape and gives focus back", async ({ page }) => {
  const opener = page.getByRole("button", { name: "Delete server" });
  await opener.focus();
  await page.keyboard.press("Enter");
  await expect(page.getByRole("dialog", { name: "Delete this server?" })).toBeVisible();
  await page.keyboard.press("Escape");
  await expect(page.getByRole("dialog")).toHaveCount(0);
  await expect(opener).toBeFocused();
});

test("the glass choice survives a reload", async ({ page }) => {
  await page.getByLabel("Glass effects").uncheck();
  await page.reload();
  await expect(page.getByLabel("Glass effects")).not.toBeChecked();
  await expect(page.locator("html")).toHaveClass(/solid/);
});

test("buttons are large enough to tap on a phone", async ({ page }, info) => {
  test.skip(info.project.name !== "phone", "Phone only");
  for (const button of await page.getByRole("button").all()) expect((await button.boundingBox())?.height).toBeGreaterThanOrEqual(44);
});
