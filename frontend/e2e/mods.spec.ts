import { expect, test } from "@playwright/test";
import { modsId, noSidewaysScroll, open, storeId } from "./helpers";

test.describe.configure({ mode: "serial" });

test("installs BepInEx and a mod, updates it, turns it off and removes it", async ({ browser, page }, { project }) => {
  test.slow();
  await open(browser, page, `modder-${project.name}`, `/servers/${modsId(project.name)}/mods`);
  await page.getByRole("button", { name: "Install BepInEx" }).click();
  await expect(page.getByText("No mods yet")).toBeVisible();
  await expect(page.getByText("set to run without mods")).toBeVisible();

  const dialog = page.getByRole("dialog");
  await page.getByRole("button", { name: "Add a mod" }).click();
  await dialog.getByLabel("Link or name").fill("boats");
  await dialog.getByRole("button", { name: "Check mod" }).click();
  await expect(dialog.getByText("Write it as Author-ModName")).toBeVisible();
  await dialog.getByLabel("Link or name").fill("Example-Better_Boats-1.1.0");
  await dialog.getByLabel("Link or name").press("Enter");

  // A link from the other site works too, and says where the mod is from.
  await expect(dialog.getByText("By Example, from Thunderstore").first()).toBeVisible();
  await dialog.getByRole("button", { name: "Cancel" }).click();
  await page.getByRole("button", { name: "Add a mod" }).click();
  await dialog.getByLabel("Link or name").fill("https://valheim.hexium.gg/mods/North-Wind/Sails");
  await dialog.getByRole("button", { name: "Check mod" }).click();
  await expect(dialog.getByText("By North-Wind, from Hexium")).toBeVisible();
  await dialog.getByRole("button", { name: "Cancel" }).click();
  await page.getByRole("button", { name: "Add a mod" }).click();
  await dialog.getByLabel("Link or name").fill("Example-Better_Boats-1.1.0");
  await dialog.getByLabel("Link or name").press("Enter");

  // Everything is on the table before anything is installed.
  await expect(dialog.getByRole("heading", { name: "Add Better_Boats?" })).toBeVisible();
  await expect(dialog.getByText("Adds Boat_Library 1.0.0, which Better_Boats needs.")).toBeVisible();
  await expect(dialog.getByRole("heading", { name: "Mods run code on your server" })).toBeVisible();
  await noSidewaysScroll(page);
  await dialog.getByRole("button", { name: "Add mod" }).click();
  await expect(page.getByText("2 on, 0 off.")).toBeVisible();
  await noSidewaysScroll(page);

  await page.getByRole("button", { name: "Update Better_Boats to 1.2.0" }).click();
  await expect(dialog.getByText("Changes Better_Boats from 1.1.0 to 1.2.0.")).toBeVisible();
  await dialog.getByText("2 files").click();
  await expect(dialog.getByText("config/example.boats.cfg")).toBeVisible();
  await dialog.getByRole("button", { name: "Update mod" }).click();
  await expect(page.getByRole("button", { name: /^Update Better_Boats/ })).toHaveCount(0);

  await page.getByRole("checkbox", { name: "Boat_Library on" }).click();
  await expect(dialog.getByText("Better_Boats needs it")).toBeVisible();
  await dialog.getByRole("button", { name: "Turn off" }).click();
  await expect(page.getByText("Needs Boat_Library, which is off.")).toBeVisible();
  await page.getByRole("checkbox", { name: "Boat_Library on" }).click();
  await expect(page.getByText("2 on, 0 off.")).toBeVisible();

  await page.getByRole("button", { name: "Who needs Boat_Library: Unknown" }).click();
  await dialog.getByLabel("Server only").check();
  await dialog.getByLabel("Note (optional)").fill("Tried it without");
  await dialog.getByRole("button", { name: "Save" }).click();
  await expect(page.getByText("Set by hand: Tried it without")).toBeVisible();

  await page.getByRole("button", { name: "Check files" }).click();
  await expect(page.getByText("Every file is as it was installed.")).toBeVisible();

  await page.getByRole("button", { name: "Remove Better_Boats" }).click();
  await dialog.getByLabel("Also remove the settings file").check();
  await dialog.getByRole("button", { name: "Remove mod" }).click();
  await expect(page.getByText("1 on, 0 off.")).toBeVisible();
});

test("refuses a file that is not a mod", async ({ browser, page }, { project }) => {
  await open(browser, page, `modder-${project.name}`, `/servers/${modsId(project.name)}/mods`);
  await page.getByRole("button", { name: "Add a mod" }).click();
  const dialog = page.getByRole("dialog");
  await dialog.getByLabel("Mod file").setInputFiles({ name: "holiday.zip", mimeType: "application/zip", buffer: Buffer.from("not a zip") });
  await dialog.getByRole("button", { name: "Check file" }).click();
  await expect(dialog.getByText("The archive is damaged.")).toBeVisible();
  await dialog.getByRole("button", { name: "Cancel" }).click();
  await expect(dialog).toHaveCount(0);
});

test("someone who may only look sees no way to change mods", async ({ browser, page }, { project }) => {
  await open(browser, page, `reader-${project.name}`, `/servers/${storeId(project.name)}/mods`);
  await expect(page.getByText("You can see the mods but not change them.")).toBeVisible();
  await expect(page.getByText("plugins/Example")).toBeVisible();
  await expect(page.getByRole("button", { name: "Add a mod" })).toHaveCount(0);
});
