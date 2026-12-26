import { expect, test, type Browser, type Page } from "@playwright/test";

// People and servers come from daemon/src/test/.../E2eServer.kt.
export const PASSWORD = "seven quiet ravens";
let visitor = Date.now() % 60_000;

/** Every page comes from its own address, so tests do not share the limit on sign-in attempts. */
export async function newPage(browser: Browser, page?: Page): Promise<Page> {
  const target = page ?? (await (await browser.newContext()).newPage());
  visitor += 1 + test.info().parallelIndex * 7;
  await target.context().setExtraHTTPHeaders({ "X-Forwarded-For": `10.${test.info().parallelIndex}.${(visitor >> 8) & 255}.${visitor & 255}` });
  return target;
}

export async function signIn(page: Page, name: string, password = PASSWORD): Promise<void> {
  await page.getByLabel("User name").fill(name);
  await page.getByLabel("Password").fill(password);
  await page.getByRole("button", { name: "Sign in", exact: true }).click();
}

export async function open(browser: Browser, page: Page, name: string, path = "/"): Promise<void> {
  await newPage(browser, page);
  await page.goto(path);
  await signIn(page, name);
  await expect(page.getByRole("link", { name: "Your account", exact: true })).toBeVisible();
}

export const hallId = (project: string) => (project === "desktop" ? "desktophall1" : "phonehall001");

export async function noSidewaysScroll(page: Page): Promise<void> {
  expect(await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)).toBe(0);
}

/** Has files, configs and player lists. */
export const storeId = (project: string) => (project === "desktop" ? "desktopstore" : "phonestore01");

/** For the mods tests alone. */
export const modsId = (project: string) => (project === "desktop" ? "desktopmods1" : "phonemods001");
