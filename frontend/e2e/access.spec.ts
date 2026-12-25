import { createHmac } from "node:crypto";
import { expect, test, type Browser, type Page } from "@playwright/test";

// People and servers come from daemon/src/test/.../E2eServer.kt.
const PASSWORD = "seven quiet ravens";
let visitor = Date.now() % 60_000;

/** Every page comes from its own address, so tests do not share the limit on sign-in attempts. */
async function newPage(browser: Browser, page?: Page): Promise<Page> {
  const target = page ?? (await (await browser.newContext()).newPage());
  visitor += 1 + test.info().parallelIndex * 7;
  await target.context().setExtraHTTPHeaders({ "X-Forwarded-For": `10.${test.info().parallelIndex}.${(visitor >> 8) & 255}.${visitor & 255}` });
  return target;
}

async function signIn(page: Page, name: string, password = PASSWORD): Promise<void> {
  await page.getByLabel("User name").fill(name);
  await page.getByLabel("Password").fill(password);
  await page.getByRole("button", { name: "Sign in", exact: true }).click();
}

async function open(browser: Browser, page: Page, name: string, path = "/"): Promise<void> {
  await newPage(browser, page);
  await page.goto(path);
  await signIn(page, name);
  await expect(page.getByRole("link", { name: "Your account", exact: true })).toBeVisible();
}

const hallId = (project: string) => (project === "desktop" ? "desktophall1" : "phonehall001");

function totp(secret: string, step = 0): string {
  const bits = [...secret].map((c) => "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c).toString(2).padStart(5, "0")).join("");
  const key = Buffer.from((bits.match(/.{8}/g) ?? []).map((byte) => Number.parseInt(byte, 2)));
  const counter = Buffer.alloc(8);
  counter.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30_000) + step));
  const mac = createHmac("sha1", key).update(counter).digest();
  return String((mac.readUInt32BE((mac.at(-1) ?? 0) & 15) & 0x7fffffff) % 1_000_000).padStart(6, "0");
}

async function noSidewaysScroll(page: Page): Promise<void> {
  expect(await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)).toBe(0);
}

test("signs in with the keyboard, returns to the page asked for, and signs out", async ({ browser, page }, { project }) => {
  await newPage(browser, page);
  await page.goto("/account");
  await signIn(page, `viewer-${project.name}`, "not the password");
  await expect(page.getByRole("alert")).toBeVisible();
  await page.getByLabel("Password").fill(PASSWORD);
  await page.keyboard.press("Enter");
  await expect(page.getByRole("heading", { name: "Your account", exact: true })).toBeVisible();
  await noSidewaysScroll(page);
  await page.reload();
  await page.getByRole("button", { name: "Sign out", exact: true }).first().click();
  await expect(page.getByLabel("User name")).toBeVisible();
});

test("invites a moderator, who joins, and then loses access", async ({ browser, page }, { project }) => {
  await open(browser, page, `manager-${project.name}`, `/servers/${hallId(project.name)}`);
  await page.getByRole("button", { name: "Invite someone" }).click();
  const dialog = page.getByRole("dialog");
  await expect(dialog.getByRole("radio", { name: "Moderator" })).toBeChecked();
  // The manager cannot install mods, so cannot hand that out.
  await expect(dialog.getByLabel("Install and change mods")).toBeDisabled();
  await dialog.getByLabel("Who is this for?").fill("Bjorn from work");
  await noSidewaysScroll(page);
  await dialog.getByRole("button", { name: "Create invite link" }).click();
  const link = await page.getByLabel("Invite link").inputValue();
  expect(link).toMatch(/\/invite#[\w-]{40,}$/);
  await page.getByRole("button", { name: "Done" }).click();
  await expect(page.getByText("Moderator, invited")).toBeVisible();

  const guest = await newPage(browser);
  const sent: string[] = [];
  guest.on("request", (request) => sent.push(request.url()));
  await guest.goto(link);
  await expect(guest.getByRole("heading", { name: `invites you to The ${project.name} hall` })).toBeVisible();
  expect(guest.url()).not.toContain("#");
  expect(sent.join()).not.toContain(link.split("#")[1]);
  await guest.getByLabel("Choose a user name").fill(`bjorn-${project.name}`);
  await guest.getByLabel("Choose a password").fill("password1234");
  await guest.getByRole("button", { name: "Create account" }).click();
  await expect(guest.getByText("This password is too common")).toBeVisible();
  await guest.getByLabel("Choose a password").fill("four grey longships");
  await guest.getByRole("button", { name: "Create account" }).click();
  await guest.getByRole("button", { name: "Not now" }).click();
  await guest.getByRole("link", { name: `The ${project.name} hall` }).click();
  await expect(guest.getByRole("heading", { name: `The ${project.name} hall` })).toBeVisible();
  await expect(guest.getByRole("button", { name: "Invite someone" })).toHaveCount(0);

  await page.reload();
  await page.getByRole("button", { name: `Change access for bjorn-${project.name}` }).click();
  await page.getByRole("button", { name: "Remove access" }).click();
  await page.getByRole("button", { name: "Remove access" }).click();
  await expect(page.getByText("no longer has access.")).toBeVisible();
  await guest.reload();
  await expect(guest.getByText("You can't open this server")).toBeVisible();
  await guest.context().close();
});

test("warns before giving someone mod access, and saves it", async ({ browser, page }, { project }) => {
  await open(browser, page, `owner-${project.name}`, `/servers/${hallId(project.name)}`);
  await page.getByRole("button", { name: `Change access for viewer-${project.name}` }).click();
  const warning = page.getByRole("heading", { name: "This person could run code on your server" });
  await expect(warning).toHaveCount(0);
  await page.getByLabel("Install and change mods").check();
  await expect(warning).toBeVisible();
  await page.getByRole("button", { name: "Save access" }).click();
  await expect(page.getByText("Access saved.")).toBeVisible();
  await expect(page.getByRole("row", { name: `viewer-${project.name}` })).toContainText("Custom");
});

test("turns two-factor on, signs in with it, and with a recovery code", async ({ browser, page }, { project }) => {
  const name = `phoneless-${project.name}`;
  await open(browser, page, name, "/account");
  await page.getByRole("button", { name: "Turn on" }).click();
  await expect(page.getByRole("img", { name: "QR code for your authenticator app" })).toBeVisible();
  const secret = await page.getByLabel("Can't scan it? Enter this key").inputValue();
  await page.getByLabel("Code from the app").fill(totp(secret));
  await page.getByRole("dialog").getByRole("button", { name: "Turn on" }).click();
  await expect(page.getByRole("heading", { name: "Save your recovery codes" })).toBeVisible();
  const codes = await page.getByRole("dialog").getByRole("listitem").allTextContents();
  expect(codes).toHaveLength(10);
  await page.getByRole("button", { name: "I saved them" }).click();
  await expect(page.getByRole("heading", { name: "Two-factor sign-in is on" })).toBeVisible();

  for (const code of [totp(secret, 1), codes[0] ?? ""]) {
    const other = await newPage(browser);
    await other.goto("/");
    await signIn(other, name);
    await expect(other.getByLabel("Code from your authenticator app")).toBeFocused();
    await other.keyboard.type(code);
    await other.keyboard.press("Enter");
    await expect(other.getByRole("heading", { name: "Servers", exact: true })).toBeVisible();
    await other.context().close();
  }
});

test("turning an account off signs that person out", async ({ browser, page }, { project }) => {
  const name = `leaver-${project.name}`;
  const leaver = await newPage(browser);
  await open(browser, leaver, name);
  await open(browser, page, `owner-${project.name}`, "/people");
  await noSidewaysScroll(page);
  await page.getByRole("button", { name: `Manage ${name}` }).click();
  await page.getByRole("button", { name: "Turn account off" }).click();
  await page.getByRole("button", { name: "Yes, change it" }).click();
  await expect(page.getByText("Account turned off.")).toBeVisible();
  await leaver.reload();
  await expect(leaver.getByLabel("User name")).toBeVisible();
  await signIn(leaver, name);
  await expect(leaver.getByRole("alert")).toBeVisible();
  await leaver.context().close();
});

test("asks for the password again when the server wants it, then finishes the change", async ({ browser, page }, { project }) => {
  await open(browser, page, `manager-${project.name}`, `/servers/${hallId(project.name)}`);
  // The real wait is ten minutes, so the first answer is made up. Everything after it is real.
  const refusal = { type: "about:blank", title: "Enter your password again.", status: 403, code: "RECENT_SIGN_IN_REQUIRED", requestId: "r" };
  let refused = false;
  await page.route("**/invites", (route) => {
    if (refused || route.request().method() !== "POST") return route.continue();
    refused = true;
    return route.fulfill({ status: 403, contentType: "application/problem+json", body: JSON.stringify(refusal) });
  });
  await page.getByRole("button", { name: "Invite someone" }).click();
  await page.getByLabel("Who is this for?").fill("Astrid");
  await page.getByRole("button", { name: "Create invite link" }).click();
  const again = page.getByRole("dialog", { name: "Enter your password again" });
  await again.getByLabel("Password").fill("wrong");
  await page.keyboard.press("Enter");
  await expect(again.getByRole("alert")).toBeVisible();
  await again.getByLabel("Password").fill(PASSWORD);
  await page.keyboard.press("Enter");
  await expect(page.getByLabel("Invite link")).toBeVisible();
});

test("someone without servers, a bad invite and a missing page all explain themselves", async ({ browser, page }) => {
  await open(browser, page, "nobody");
  await expect(page.getByText("The hall is empty")).toBeVisible();
  await expect(page.getByRole("link", { name: "People" })).toHaveCount(0);
  await page.goto("/people");
  await expect(page.getByText("You can't see accounts")).toBeVisible();
  await page.goto("/servers/desktophall1");
  await expect(page.getByText("You can't open this server")).toBeVisible();
  await page.goto("/nowhere");
  await expect(page.getByText("There is no such page")).toBeVisible();
  await page.goto("/invite#made-up");
  await expect(page.getByText("This invite does not work any more")).toBeVisible();
});

test("shows a way back when the panel does not answer", async ({ browser, page }) => {
  await newPage(browser, page);
  await page.route("**/api/v1/auth/me", (route) => route.abort());
  await page.goto("/");
  await expect(page.getByText("The panel did not load")).toBeVisible({ timeout: 15_000 });
  await page.unroute("**/api/v1/auth/me");
  await page.getByRole("button", { name: "Try again" }).click();
  await expect(page.getByLabel("User name")).toBeVisible();
});
