import { expect, test } from "@playwright/test";
import { hallId, noSidewaysScroll, open } from "./helpers";

test("the panel's activity: what happened, a filter, and older entries", async ({ browser, page }, { project }) => {
  await open(browser, page, `watcher-${project.name}`, "/activity");
  const log = page.getByRole("region", { name: "Activity", exact: true });
  const own = log.getByRole("listitem").filter({ hasText: `watcher-${project.name}` }).filter({ hasText: "Sign in" });
  await expect(own.first()).toContainText("from 10.");
  await noSidewaysScroll(page);
  await page.getByLabel("Show", { exact: true }).selectOption("Failed or refused");
  await expect(own).toHaveCount(0);
  await page.getByLabel("Show", { exact: true }).selectOption("Sign-in");
  await expect(own.first()).toBeVisible();
});

test("a server's own activity shows no addresses", async ({ browser, page }, { project }) => {
  await open(browser, page, `watcher-${project.name}`, `/servers/${hallId(project.name)}/activity`);
  await expect(page.getByRole("link", { name: "Activity" }).last()).toHaveAttribute("aria-current", "page");
  const log = page.getByRole("region", { name: "Activity", exact: true });
  await expect(log.getByRole("listitem").first().or(log.getByText("Nothing has happened yet"))).toBeVisible();
  await expect(log.getByText(/from 10\./)).toHaveCount(0);
  await expect(log.getByText("Sign in", { exact: true })).toHaveCount(0);
  await noSidewaysScroll(page);
});

test("without the permission there is no link, and the page says why", async ({ browser, page }, { project }) => {
  await open(browser, page, `viewer-${project.name}`, "/activity");
  await expect(page.getByText("You can't see the panel's activity")).toBeVisible();
  await expect(page.getByRole("link", { name: "Activity" })).toHaveCount(0);
});
