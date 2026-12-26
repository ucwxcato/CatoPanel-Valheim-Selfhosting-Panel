import { readFile } from "node:fs/promises";
import { expect, test } from "@playwright/test";
import { hallId, noSidewaysScroll, open } from "./helpers";

test("creates a server, starts it, reads its console, stops it and deletes it", async ({ browser, page }, { project }) => {
  test.slow();
  const errors: string[] = [];
  page.on("pageerror", (error) => errors.push(error.message));
  page.on("console", (message) => { if (message.type() === "error" && !message.text().includes("Failed to load resource")) errors.push(message.text()); });
  const name = `New hall ${project.name}`;
  await open(browser, page, `owner-${project.name}`, "/servers/new");
  await expect(page.getByLabel("Port")).not.toHaveValue("");
  await noSidewaysScroll(page);
  await page.getByLabel("Server name").fill(name);
  await page.getByLabel("World name").fill("Midgard");
  await page.getByLabel("Password for players").fill("abc");
  await page.getByLabel("Port").fill(project.name === "desktop" ? "3000" : "3100");
  await expect(page.getByLabel("Install the newest BepInEx")).toBeChecked();
  await page.getByRole("button", { name: "Create server" }).click();
  await expect(page.getByRole("alert")).toContainText("5");
  await page.getByLabel("Password for players").fill("longships");
  await page.keyboard.press("Enter");

  await expect(page.getByRole("heading", { name })).toBeVisible();
  await expect(page.getByRole("heading", { name: "Downloading Valheim" })).toBeVisible();
  await expect(page.getByRole("progressbar")).toHaveAttribute("value", "42");
  await noSidewaysScroll(page);
  await expect(page.getByText("BepInEx 5.4.2360")).toBeVisible();

  await page.getByRole("button", { name: "Start server" }).click();
  const header = page.locator(".lintel");
  await expect(header.getByText("Running")).toBeVisible();
  // The list beside it follows by itself.
  await expect(page.getByRole("link", { name })).toContainText("Running");
  if (project.name === "phone") await page.getByRole("button", { name: "Show console" }).click();
  await page.getByLabel("Source").selectOption("all");
  const lines = page.getByRole("region", { name: "Console lines" });
  await expect(lines.getByText("Game server connected")).toBeVisible();
  await expect(lines.getByText("Start requested by owner")).toBeVisible();
  await page.getByLabel("Search the console").fill("STEAM");
  await expect(lines.locator("mark")).toHaveText("Steam");
  await expect(lines.getByText("Game server connected")).toHaveCount(0);
  const download = page.waitForEvent("download");
  await page.getByRole("button", { name: "Save as file" }).click();
  expect(await readFile(await (await download).path(), "utf8")).toMatch(/^\S+Z Opened Steam server\n$/);
  await page.getByLabel("Search the console").fill("");
  await noSidewaysScroll(page);
  await expect(page.locator(".chart canvas")).toHaveCount(2, { timeout: 15_000 });

  await page.getByRole("button", { name: "Clear my view" }).click();
  await expect(lines.getByText("Game server connected")).toHaveCount(0);
  await page.getByRole("button", { name: "Stop server" }).click();
  await page.getByRole("dialog").getByRole("button", { name: "Stop server" }).click();
  await expect(header.getByText("Stopping, saving the world")).toBeVisible();
  await expect(page.getByRole("button", { name: "Kill server" })).toBeVisible();
  await expect(header.getByText("Stopped")).toBeVisible();
  await expect(lines.getByText("World save (5/5) done")).toBeVisible();
  await expect(lines.getByText("Game server connected")).toHaveCount(0);

  await page.getByRole("button", { name: "Hide console" }).click();
  await page.getByRole("button", { name: "Delete server" }).click();
  const dialog = page.getByRole("dialog");
  await expect(dialog.getByRole("button", { name: "Delete server" })).toBeDisabled();
  await dialog.getByLabel(/to confirm/).fill(name);
  await dialog.getByRole("button", { name: "Delete server" }).click();
  await expect(page.getByText("Server deleted.")).toBeVisible();
  await expect(page.getByRole("link", { name })).toHaveCount(0);
  expect(errors).toEqual([]);
});

test("the console can be resized with the keyboard and goes on after the page was hidden", async ({ browser, page }, { project }) => {
  test.skip(project.name === "phone", "the same code");
  await open(browser, page, "owner-desktop", `/servers/${hallId("desktop")}`);
  const evil = page.getByText("<img src=x onerror=alert(1)>");
  await expect(evil).toBeVisible();
  await expect(evil).toHaveClass("tone-ember");
  await expect(page.locator("img[src=x]")).toHaveCount(0);
  const drawer = page.getByRole("region", { name: "Console", exact: true });
  const before = (await drawer.boundingBox())?.height ?? 0;
  await page.getByRole("separator").focus();
  await page.keyboard.press("ArrowUp");
  expect((await drawer.boundingBox())?.height).toBe(before + 30);
  const hide = (state: string) => page.evaluate((value) => {
    Object.defineProperty(document, "visibilityState", { value, configurable: true });
    document.dispatchEvent(new Event("visibilitychange"));
  }, state);
  await hide("hidden");
  await page.getByRole("button", { name: "Start server" }).click();
  await page.waitForTimeout(3_000);
  const lines = page.getByRole("region", { name: "Console lines" });
  await expect(lines.getByText("Game server connected")).toHaveCount(0);
  await hide("visible");
  await expect(lines.getByText("Game server connected")).toHaveCount(1);
  await expect(page.locator(".lintel").getByText("Running")).toBeVisible();
});

test("someone who may only look sees why the buttons do nothing, and no console", async ({ browser, page }, { project }) => {
  await open(browser, page, `viewer-${project.name}`, `/servers/${hallId(project.name)}`);
  await expect(page.getByText("You don't have permission.")).toBeVisible();
  await expect(page.getByRole("heading", { name: "Game files" })).toHaveCount(0);
  await expect(page.getByRole("link", { name: "Create a server" })).toHaveCount(0);
  await page.goto("/servers/new");
  await expect(page.getByText("You can't create servers")).toBeVisible();
  await noSidewaysScroll(page);
});

test("reloading a page a few times keeps the live connection", async ({ browser, page }, { project }) => {
  // Not the owner: together, the tests reach the limit of 300 requests a minute for one person.
  await open(browser, page, `viewer-${project.name}`, `/servers/${hallId(project.name)}`);
  for (let count = 0; count < 5; count++) {
    const live = page.waitForResponse((response) => response.url().endsWith(`${hallId(project.name)}/events`));
    await page.reload();
    expect((await live).status()).toBe(200);
  }
  await expect(page.getByText("The connection to the panel is lost")).toHaveCount(0);
});
