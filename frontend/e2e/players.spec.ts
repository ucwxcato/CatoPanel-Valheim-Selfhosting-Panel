import { expect, test } from "@playwright/test";
import { newPage, noSidewaysScroll, open, storeId } from "./helpers";

const ASTRID = "Steam_76561190000000001";
test.describe.configure({ mode: "serial" });

test("adds and removes players, and asks before locking everyone out", async ({ browser, page }, { project }) => {
  test.slow();
  await open(browser, page, `owner-${project.name}`, `/servers/${storeId(project.name)}/players`);
  const list = page.getByRole("region", { name: "Player lists" });
  await expect(list.getByRole("row", { name: ASTRID })).toContainText("Steam");
  await expect(list.getByRole("row", { name: "astrid" })).toContainText("so it has no effect");
  await noSidewaysScroll(page);

  // Near misses are explained, and the likely ID is one click away.
  const field = page.getByLabel("Add a player");
  await field.fill("76561190000000002");
  await field.press("Enter");
  await expect(list.getByText("That is a Steam ID without its prefix.")).toBeVisible();
  await page.getByRole("button", { name: "Add as Steam_76561190000000002" }).click();
  await expect(list.getByRole("row", { name: "Steam_76561190000000002" })).toBeVisible();
  await field.fill("leif");
  await page.getByRole("button", { name: "Add player" }).click();
  await expect(list.getByText("This is not a player ID, so it would not affect anyone.")).toBeVisible();
  await expect(list.getByRole("row", { name: "leif" })).toHaveCount(0);
  await page.getByRole("button", { name: "Remove astrid" }).click();
  await expect(list.getByRole("row", { name: "astrid" })).toHaveCount(0);

  await list.getByText("Allowed players (0)").click();
  await expect(list.getByText("Nobody is listed, so anyone with the password can join.")).toBeVisible();
  await field.fill(ASTRID);
  await field.press("Enter");
  const dialog = page.getByRole("dialog", { name: "Lock out everyone else?" });
  await dialog.getByRole("button", { name: "Cancel" }).click();
  await expect(list.getByText("Allowed players (0)")).toBeVisible();
  await page.getByRole("button", { name: "Add player" }).click();
  await dialog.getByRole("button", { name: "Add and lock" }).click();
  await expect(list.getByText("Allowed players (1)")).toBeVisible();
  await expect(list.getByRole("row", { name: ASTRID })).toBeVisible();
  // A page that is opened later shows the same.
  await page.reload();
  await page.getByText("Allowed players (1)").click();
  await expect(list.getByRole("row", { name: ASTRID })).toBeVisible();
});

test("edits a list as text, next to someone else", async ({ browser, page }, { project }) => {
  test.slow();
  await open(browser, page, `owner-${project.name}`, `/servers/${storeId(project.name)}/players`);
  await page.getByText("Banned (1)").click();
  await page.getByRole("button", { name: "Edit as text" }).click();
  const editor = page.getByRole("textbox", { name: "Banned as text" });
  await expect(editor).toContainText("V_000000009");
  await editor.press("Control+End");
  await editor.pressSequentially("V_000000010");

  const other = await newPage(browser);
  await open(browser, other, `owner-${project.name}`, `/servers/${storeId(project.name)}/players`);
  await other.getByText("Banned (1)").click();
  await other.getByLabel("Add a player").fill("V_000000011");
  await other.getByRole("button", { name: "Add player" }).click();
  await expect(other.getByRole("row", { name: "V_000000011" })).toBeVisible();

  await page.getByRole("button", { name: "Save list" }).click();
  const conflict = page.getByRole("dialog", { name: "bannedlist.txt has changed" });
  await expect(conflict.getByRole("region", { name: "Your changes" })).toContainText("V_000000010");
  await expect(conflict.getByRole("region", { name: "Changes on the server" })).toContainText("V_000000011");
  await noSidewaysScroll(page);
  await conflict.getByRole("button", { name: "Use the one on the server" }).click();
  await expect(editor).toContainText("V_000000011");
  await expect(editor).not.toContainText("V_000000010");
});

test("someone without the permission can only look", async ({ browser, page }, { project }) => {
  await open(browser, page, `reader-${project.name}`, `/servers/${storeId(project.name)}/players`);
  await expect(page.getByRole("row", { name: ASTRID })).toBeVisible();
  await expect(page.getByText("You can see this list but not change it.")).toBeVisible();
  await expect(page.getByRole("button", { name: /^Remove|^Add/ })).toHaveCount(0);
});
