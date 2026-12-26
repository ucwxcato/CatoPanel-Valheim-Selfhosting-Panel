import { expect, test } from "@playwright/test";
import { PASSWORD, newPage, noSidewaysScroll, open, signIn } from "./helpers";

const forge = (project: string) => `/servers/${project === "desktop" ? "desktopforge" : "phoneforge01"}/settings`;
test.describe.configure({ mode: "serial" });

test("changes settings: mistake, draft, review, apply, restart", async ({ browser, page }, { project }) => {
  test.slow();
  const errors: string[] = [];
  page.on("pageerror", (error) => errors.push(error.message));
  page.on("console", (message) => { if (message.type() === "error" && !message.text().includes("Failed to load resource")) errors.push(message.text()); });
  await open(browser, page, `owner-${project.name}`, forge(project.name));
  const header = page.locator(".lintel");
  const bar = page.getByRole("region", { name: "Changes" });
  await expect(page.getByLabel("Server name")).toHaveValue(`The ${project.name} forge`);
  await expect(bar).toHaveCount(0);
  await noSidewaysScroll(page);
  await page.getByRole("button", { name: "Start server" }).click();
  await expect(header.getByText("Running")).toBeVisible();

  // A mistake is marked where it was made, and that field gets the focus.
  await page.getByLabel("New password for players").fill("forge");
  await expect(bar.getByText("1 change not applied")).toBeVisible();
  await bar.getByRole("button", { name: "Review changes" }).click();
  await expect(bar.getByText("Check the marked fields.")).toBeVisible();
  await expect(page.getByText("Password cannot be part of the server name.")).toBeVisible();
  await expect(page.getByLabel("New password for players")).toBeFocused();
  await page.getByLabel("New password for players").fill("new longships");
  await page.getByLabel("Backups to keep").fill("6");

  // Another tab and back: still there.
  await page.getByRole("link", { name: "Overview" }).click();
  await page.getByRole("link", { name: "Settings" }).click();
  await expect(page.getByLabel("Backups to keep")).toHaveValue("6");
  await bar.getByRole("button", { name: "Save for later" }).click();
  await expect(header.getByText("Draft")).toBeVisible();
  await expect(bar.getByText("2 changes not applied")).toBeVisible();

  await page.getByText("Set here").click();
  await page.getByLabel("Preset", { exact: true }).selectOption("hard");
  const raids = page.getByRole("group", { name: "Raids" });
  await raids.getByText("None", { exact: true }).click();
  await expect(raids.getByRole("radio", { name: "None", exact: true })).toBeChecked();
  await page.getByLabel("No map").check();
  await noSidewaysScroll(page);
  await bar.getByRole("button", { name: "Review changes" }).click();
  const dialog = page.getByRole("dialog");
  await expect(dialog.getByRole("row", { name: "Backups to keep" })).toContainText("6");
  await expect(dialog.getByRole("row", { name: "Password" })).toContainText("Changed");
  await expect(dialog.getByText("The server is running.")).toBeVisible();
  await dialog.getByText("The exact command").click();
  await expect(dialog.locator("ins").filter({ hasText: "-modifier raids none" })).toBeVisible();
  await expect(dialog.getByText("-password ********")).toBeVisible();
  await noSidewaysScroll(page);
  await expect(dialog.getByRole("button", { name: "Apply changes" })).toBeDisabled();
  await dialog.getByLabel(/to confirm/).fill(`The ${project.name} forge`);
  await dialog.getByRole("button", { name: "Apply changes" }).click();
  await expect(page.getByText("Changes applied. Restart the server to use them.")).toBeVisible();
  await expect(bar).toHaveCount(0);
  await expect(header.getByText("Restart required")).toBeVisible();
  await expect(header.getByText("Draft")).toHaveCount(0);

  await page.getByRole("button", { name: "Show the current password" }).click();
  await expect(page.getByLabel("Current password")).toHaveValue("new longships");
  await page.getByRole("button", { name: "Restart server" }).click();
  await page.getByRole("dialog").getByRole("button", { name: "Restart server" }).click();
  await expect(header.getByText("Restart required")).toHaveCount(0);
  await expect(header.getByText("Running")).toBeVisible();
  expect(errors).toEqual([]);
});

test("installs the pack for a server without mods, then turns mods on", async ({ browser, page }, { project }) => {
  test.slow();
  await open(browser, page, `owner-${project.name}`, forge(project.name));
  await expect(page.getByText("Stop the server first.")).toBeVisible();
  await page.getByRole("button", { name: "Stop server" }).click();
  await page.getByRole("dialog").getByRole("button", { name: "Stop server" }).click();
  await expect(page.locator(".lintel").getByText("Stopped")).toBeVisible();
  await page.getByText("Start with mods").click();
  await page.getByRole("button", { name: "Review changes" }).click();
  await expect(page.getByText("Install the BepInEx pack first.")).toBeVisible();
  await page.getByRole("button", { name: "Install BepInEx" }).click();
  await expect(page.getByRole("button", { name: "Install BepInEx" })).toHaveCount(0);
  await page.getByRole("button", { name: "Review changes" }).click();
  await page.getByRole("dialog").getByRole("button", { name: "Apply changes" }).click();
  await expect(page.getByText("They are used at the next start.")).toBeVisible();
});

test("two people editing: the second one hears about it, and nothing is overwritten", async ({ browser, page }, { project }) => {
  await open(browser, page, `owner-${project.name}`, forge(project.name));
  await page.getByLabel("Backups to keep").fill("11");
  const other = await newPage(browser);
  await other.goto(forge(project.name));
  await signIn(other, `smith-${project.name}`);
  await other.getByLabel("Save the world every").fill("20");
  await other.getByRole("button", { name: "Save for later" }).click();
  await expect(other.getByText("Draft saved.")).toBeVisible();
  await expect(other.getByRole("button", { name: "Show the current password" })).toHaveCount(0);

  await page.getByRole("button", { name: "Review changes" }).click();
  await expect(page.getByText("Someone else changed these settings in the meantime.")).toBeVisible();
  await page.getByRole("button", { name: "Drop mine and load theirs" }).click();
  await expect(page.getByLabel("Save the world every")).toHaveValue("20");
  await expect(page.getByLabel("Backups to keep")).not.toHaveValue("11");
  await expect(page.getByText(`Draft by smith-${project.name}`)).toBeVisible();
  await page.getByRole("button", { name: "Discard" }).click();
  await expect(page.getByLabel("Save the world every")).toHaveValue("30");
  // The other person's page follows.
  await expect(other.getByLabel("Save the world every")).toHaveValue("30");
  await other.context().close();
});

test("someone who may only look can read the settings, and the password if allowed", async ({ browser, page }, { project }) => {
  await open(browser, page, `keeper-${project.name}`, forge(project.name));
  await expect(page.getByText("You can see these settings but not change them.")).toBeVisible();
  await expect(page.getByLabel("Server name")).toBeDisabled();
  // As if the last sign-in was more than ten minutes ago.
  await page.route("**/settings/reveal-password", (route) => route.fulfill({
    status: 403, contentType: "application/problem+json",
    json: { type: "about:blank", title: "Enter your password again to do this.", status: 403, code: "RECENT_SIGN_IN_REQUIRED", requestId: "e2e" },
  }), { times: 1 });
  await page.getByRole("button", { name: "Show the current password" }).click();
  await page.getByRole("dialog").getByLabel("Password").fill(PASSWORD);
  await page.keyboard.press("Enter");
  await expect(page.getByLabel("Current password")).toHaveValue("new longships");
  await expect(page.getByRole("region", { name: "Changes" })).toHaveCount(0);
});
