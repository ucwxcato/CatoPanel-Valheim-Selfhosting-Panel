import { expect, test } from "@playwright/test";
import { readFileSync } from "node:fs";
import { noSidewaysScroll, open, storeId } from "./helpers";

test.describe.configure({ mode: "serial" });

test("uploads, opens, edits, renames, downloads, unpacks and deletes", async ({ browser, page }, { project }) => {
  test.slow();
  await open(browser, page, `owner-${project.name}`, `/servers/${storeId(project.name)}/files`);
  const crumbs = page.getByRole("navigation", { name: "Folder" });
  // The two top folders belong to the server.
  await expect(page.getByRole("link", { name: "game/" })).toBeVisible();
  await expect(page.getByRole("button", { name: /^Delete|New file/ })).toHaveCount(0);
  await page.getByRole("link", { name: "game/" }).click();
  await page.getByRole("link", { name: "BepInEx/" }).click();
  await page.getByRole("link", { name: "config/" }).click();
  await noSidewaysScroll(page);

  await page.getByRole("button", { name: "New folder" }).click();
  const dialog = page.getByRole("dialog");
  await dialog.getByLabel("Folder name").fill("a/b");
  await dialog.getByRole("button", { name: "Create folder" }).click();
  await expect(dialog.getByText("Enter a name without slashes.")).toBeVisible();
  await dialog.getByLabel("Folder name").fill("trial");
  await dialog.getByLabel("Folder name").press("Enter");
  await page.getByRole("link", { name: "trial/" }).click();
  await expect(page.getByText("This folder is empty")).toBeVisible();

  const upload = (name: string, text: string) => page.getByLabel("Files to upload").setInputFiles({ name, mimeType: "text/plain", buffer: Buffer.from(text) });
  await upload("one.cfg", "[A]\nKey = 1\n");
  await expect(page.getByRole("link", { name: "one.cfg", exact: true })).toBeVisible();
  // The same name again is a question, not a loss.
  await upload("one.cfg", "[A]\nKey = 2\n");
  await expect(page.getByText("one.cfg is already here.")).toBeVisible();
  await page.getByRole("button", { name: "Replace it" }).click();
  await expect(page.getByText("one.cfg is already here.")).toHaveCount(0);

  await page.getByRole("button", { name: "Rename or move one.cfg" }).click();
  await dialog.getByLabel("Name", { exact: true }).fill("two.cfg");
  await dialog.getByRole("button", { name: "Rename" }).click();
  await page.getByRole("link", { name: "two.cfg", exact: true }).click();
  await expect(page.getByRole("textbox", { name: "Key", exact: true })).toHaveValue("2");
  await page.getByText("Text", { exact: true }).click();
  await expect(page.getByRole("textbox", { name: "Contents of two.cfg" })).toContainText("Key = 2");

  // A folder comes as a zip, and that zip can be unpacked again.
  await crumbs.getByRole("link", { name: "config", exact: true }).click();
  const download = page.waitForEvent("download");
  await page.getByRole("link", { name: "Download trial" }).click();
  const zip = readFileSync(await (await download).path());
  expect(zip.subarray(0, 2).toString()).toBe("PK");
  await page.getByLabel("Files to upload").setInputFiles({ name: "again.zip", mimeType: "application/zip", buffer: zip });
  await page.getByRole("button", { name: "Unpack again.zip" }).click();
  await dialog.getByRole("button", { name: "Unpack" }).click();
  await expect(page.getByRole("link", { name: "again/" })).toBeVisible();

  await page.getByRole("button", { name: "Delete again", exact: true }).click();
  await expect(dialog.getByText(/This deletes the folder and the 1 file in it/)).toBeVisible();
  await dialog.getByRole("button", { name: "Delete folder" }).click();
  await expect(page.getByRole("link", { name: "again/" })).toHaveCount(0);
  await page.getByRole("button", { name: "Delete trial", exact: true }).click();
  await dialog.getByRole("button", { name: "Delete folder" }).click();
  await expect(page.getByRole("link", { name: "trial/" })).toHaveCount(0);
});

test("drops files on a folder and offers a binary file as a download", async ({ browser, page }, { project }) => {
  await open(browser, page, `owner-${project.name}`, `/servers/${storeId(project.name)}/files?in=game%2FBepInEx%2Fplugins`);
  const data = await page.evaluateHandle(() => {
    const transfer = new DataTransfer();
    transfer.items.add(new File(["x"], "dropped-1.txt"));
    transfer.items.add(new File(["y"], "dropped-2.txt"));
    return transfer;
  });
  await page.getByRole("table").dispatchEvent("drop", { dataTransfer: data });
  await expect(page.getByRole("link", { name: "dropped-1.txt", exact: true })).toBeVisible();
  await expect(page.getByRole("link", { name: "dropped-2.txt", exact: true })).toBeVisible();
  await page.getByRole("link", { name: "Example/" }).click();
  await page.getByRole("link", { name: "Example.dll", exact: true }).click();
  await expect(page.getByText("This is not a text file")).toBeVisible();
  await page.goto(`/servers/${storeId(project.name)}/files?open=game%2Fnothing.txt`);
  await expect(page.getByText("This file is not there any more")).toBeVisible();
});

test("someone who may only look can open files but not change them", async ({ browser, page }, { project }) => {
  await open(browser, page, `reader-${project.name}`, `/servers/${storeId(project.name)}/files?in=game%2FBepInEx%2Fconfig%2Fraids`);
  await expect(page.getByText("You can open files but not change them.")).toBeVisible();
  await expect(page.getByRole("button", { name: /Upload|New|Rename|Delete/ })).toHaveCount(0);
  await page.getByRole("link", { name: "a-file.json", exact: true }).click();
  const editor = page.getByRole("textbox", { name: "Contents of a-file.json" });
  await expect(editor).toContainText("{}");
  await expect(page.getByRole("button", { name: "Save file" })).toHaveCount(0);
});

test("shows how to connect with SFTP, and the password only once", async ({ browser, page }, { project }) => {
  await open(browser, page, `owner-${project.name}`, `/servers/${storeId(project.name)}/files`);
  const button = page.getByRole("button", { name: "Connect with SFTP" });
  await button.click();
  const dialog = page.getByRole("dialog");
  await expect(dialog.getByLabel("Host", { exact: true })).toHaveValue("panel.example.com");
  await expect(dialog.getByLabel("Username")).toHaveValue(`owner-${project.name}.${storeId(project.name)}`);
  await expect(dialog.getByText(/SHA256:/)).toBeVisible();
  await expect(dialog.getByRole("link", { name: "Open in SFTP app" })).toHaveAttribute("href", new RegExp(`^sftp://owner-${project.name}\\.${storeId(project.name)}@panel\\.example\\.com:\\d+/$`));
  await dialog.getByRole("button", { name: "Create password" }).click();
  const password = dialog.getByLabel("Password", { exact: true });
  await expect(password).toHaveValue(/^[A-Za-z2-9]{32}$/);
  const first = await password.inputValue();
  await noSidewaysScroll(page);
  if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/sftp-${project.name}.png` });
  await dialog.getByRole("button", { name: "Replace password" }).click();
  await expect(password).not.toHaveValue(first);
  await dialog.getByRole("button", { name: "Done" }).click();
  await expect(button).toBeFocused();

  await button.click();
  await expect(dialog.getByText(/You already have one/)).toBeVisible();
  await expect(password).toHaveCount(0);
  await dialog.getByRole("button", { name: "Remove password" }).click();
  await expect(dialog.getByRole("button", { name: "Create password" })).toBeVisible();
  await expect(dialog.getByText(/You already have one/)).toHaveCount(0);
});

test("does not offer SFTP without its permission", async ({ browser, page }, { project }) => {
  await open(browser, page, `reader-${project.name}`, `/servers/${storeId(project.name)}/files`);
  await expect(page.getByRole("link", { name: "game/" })).toBeVisible();
  await expect(page.getByRole("button", { name: "Connect with SFTP" })).toHaveCount(0);
});
