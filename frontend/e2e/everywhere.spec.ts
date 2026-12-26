import { AxeBuilder } from "@axe-core/playwright";
import { expect, test, type Page } from "@playwright/test";
import { newPage, noSidewaysScroll, open, storeId } from "./helpers";

/** What every page must keep to: WCAG 2.2 AA as far as a program can tell, no sideways scrolling, and room for a finger. */
async function check(page: Page, where: string, phone: boolean): Promise<void> {
  const { violations } = await new AxeBuilder({ page }).withTags(["wcag2a", "wcag2aa", "wcag21a", "wcag21aa", "wcag22aa"]).analyze();
  expect.soft(violations.map(({ id, nodes }) => `${where}: ${id} ${nodes.map((node) => node.target.join(" ")).join(" | ")}`)).toEqual([]);
  await noSidewaysScroll(page);
  if (!phone) return;
  const small = await page.evaluate(() => [...document.querySelectorAll<HTMLElement>("button, a.btn, input:not([type=checkbox], [type=radio]), select, .rail-link, .tab")]
    .filter((it) => it.checkVisibility() && it.getBoundingClientRect().height < 43.5 && !it.closest(".cm-editor"))
    .map((it) => `${it.textContent?.trim() || it.getAttribute("aria-label")} ${Math.round(it.getBoundingClientRect().height)}`));
  expect.soft(small, `${where}: too small to tap`).toEqual([]);
}

test("signing in", async ({ browser, page }, { project }) => {
  await newPage(browser, page);
  await page.goto("/");
  await expect(page.getByRole("button", { name: "Sign in", exact: true })).toBeVisible();
  await check(page, "sign-in", project.name === "phone");
  await page.goto("/invite#nothing");
  await expect(page.getByRole("heading").first()).toBeVisible();
  await check(page, "invite", project.name === "phone");
});

test("every page", async ({ browser, page }, { project }) => {
  test.setTimeout(120_000);
  const phone = project.name === "phone";
  const store = `/servers/${storeId(project.name)}`;
  await open(browser, page, `auditor-${project.name}`);
  for (const [path, ready] of [
    ["/", "Choose a server from the list."],
    ["/servers/new", "Server name"],
    ["/people", "Two-factor"],
    ["/activity", "Refresh"],
    ["/account", "Change password"],
    [store, "Console"],
    [`${store}/settings`, "Backups to keep"],
    [`${store}/players`, "Banned"],
    [`${store}/mods`, "Add a mod"],
    [`${store}/files`, "worlds_local|save"],
    [`${store}/access`, "Invite someone"],
    [`${store}/activity`, "Refresh"],
  ] as const) {
    await page.goto(path);
    await expect(page.locator("main").getByText(new RegExp(ready)).first()).toBeVisible();
    await check(page, path.replace(store, "server"), phone);
  }
  // The dialogs people meet most.
  await page.goto(`${store}/access`);
  await page.getByRole("button", { name: "Invite someone" }).click();
  await check(page, "invite dialog", phone);
  await page.goto(`${store}/mods`);
  await page.getByRole("button", { name: "Add a mod" }).first().click();
  await expect(page.getByRole("dialog")).toBeVisible();
  await check(page, "add a mod", phone);
});
