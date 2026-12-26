import { expect, test } from "@playwright/test";
import { newPage, noSidewaysScroll, open, storeId } from "./helpers";

test.describe.configure({ mode: "serial" });
const config = (project: string, name = "BepInEx.cfg") => `/servers/${storeId(project)}/files?open=${encodeURIComponent(`game/BepInEx/config/${name}`)}`;

test("changes mod settings in a form and leaves the rest of the file alone", async ({ browser, page }, { project }) => {
  test.slow();
  await open(browser, page, `owner-${project.name}`, config(project.name));
  const disk = page.getByRole("region", { name: "Logging.Disk", exact: true });
  const read = async () => (await (await page.request.get(`/api/v1/servers/${storeId(project.name)}/files/content?path=game%2FBepInEx%2Fconfig%2FBepInEx.cfg`)).json() as { text: string }).text.split("\n");
  const old = await read();
  await noSidewaysScroll(page);
  await page.getByLabel("Find a setting").fill("disk");
  await expect(page.getByRole("region", { name: "Caching" })).toHaveCount(0);
  await disk.getByRole("checkbox", { name: /^AppendLog/ }).check();
  await expect(page.getByText("1 change not saved yet")).toBeVisible();

  // Another page and back: still there.
  await page.getByRole("link", { name: "Overview" }).click();
  await page.goBack();
  await expect(page.getByText("1 change not saved yet")).toBeVisible();
  await page.getByRole("button", { name: "Save settings" }).click();
  await expect(page.getByText("No unsaved changes")).toBeVisible();

  const now = await read();
  expect(now.length).toBe(old.length);
  expect(now.filter((line, index) => line !== old[index]).map((line) => line.trim())).toEqual(["AppendLog = true"]);
});

test("shows what someone else changed, and an earlier version", async ({ browser, page }, { project }) => {
  test.slow();
  const errors: string[] = [];
  page.on("pageerror", (error) => errors.push(error.message));
  page.on("console", (message) => { if (message.type() === "error" && !message.text().includes("Failed to load resource")) errors.push(message.text()); });
  await open(browser, page, `owner-${project.name}`, config(project.name, "notes.txt"));
  const editor = page.getByRole("textbox", { name: "Contents of notes.txt" });
  await expect(editor).toContainText("second line");
  await editor.fill("first line\nmy second line\nthird line\n");
  await expect(page.getByText("Not saved yet")).toBeVisible();

  const other = await newPage(browser);
  await open(browser, other, `owner-${project.name}`, config(project.name, "notes.txt"));
  await other.getByRole("textbox", { name: "Contents of notes.txt" }).fill("first line\nsecond line\ntheir third line\n");
  await other.getByRole("textbox", { name: "Contents of notes.txt" }).press("Control+s");
  await expect(other.getByText("No unsaved changes")).toBeVisible();

  await editor.press("Control+s");
  const conflict = page.getByRole("dialog", { name: "notes.txt has changed" });
  await expect(conflict.getByRole("region", { name: "Your changes" })).toContainText("my second line");
  await expect(conflict.getByRole("region", { name: "Changes on the server" })).toContainText("their third line");
  await conflict.getByRole("button", { name: "Keep editing" }).click();
  await expect(editor).toContainText("my second line");
  await page.getByRole("button", { name: "Save file" }).click();
  await conflict.getByRole("button", { name: "Save mine over it" }).click();
  await expect(page.getByText("No unsaved changes")).toBeVisible();

  // What was overwritten can be brought back.
  await page.getByRole("button", { name: "Earlier versions" }).click();
  const versions = page.getByRole("dialog", { name: "Earlier versions" });
  await expect(versions.getByText("their third line")).toBeVisible();
  await versions.getByRole("button", { name: "Put this one in the editor" }).click();
  await expect(editor).toContainText("their third line");
  await expect(page.getByText("Not saved yet")).toBeVisible();
  await page.getByRole("button", { name: "Undo my changes" }).click();
  await expect(editor).toContainText("my second line");
  expect(errors).toEqual([]);
});

test("a running server warns about configs and protects its world", async ({ browser, page }, { project }) => {
  test.slow();
  await open(browser, page, `owner-${project.name}`, config(project.name));
  await page.getByRole("button", { name: "Start server" }).click();
  await expect(page.locator(".lintel").getByText("Running")).toBeVisible();
  await expect(page.getByText("a mod may write its own settings over them")).toBeVisible();
  await page.getByRole("region", { name: "Logging.Disk", exact: true }).getByRole("checkbox", { name: /^WriteUnityLog/ }).uncheck();
  await page.getByRole("button", { name: "Save settings" }).click();
  await expect(page.locator(".lintel").getByText("Restart required")).toBeVisible();
  await page.goto(`/servers/${storeId(project.name)}/files?in=save%2Fworlds_local`);
  await expect(page.getByRole("link", { name: "Midgard.fwl", exact: true })).toBeVisible();
  await expect(page.getByRole("button", { name: "Upload files" })).toHaveCount(0);
  await expect(page.getByRole("button", { name: "Delete Midgard.fwl" })).toHaveCount(0);
  await expect(page.getByText(/^Stop the server/)).toBeVisible();
  await page.getByRole("button", { name: "Stop server" }).click();
  await page.getByRole("dialog").getByRole("button", { name: "Stop server" }).click();
  await expect(page.getByRole("button", { name: "Delete Midgard.fwl" })).toBeVisible({ timeout: 15_000 });
});
