import { defineConfig, devices } from "@playwright/test";

export default defineConfig({
  testDir: "e2e",
  forbidOnly: !!process.env["CI"],
  reporter: "list",
  use: { baseURL: "http://localhost:5173" },
  projects: [
    { name: "desktop", use: { ...devices["Desktop Chrome"] } },
    { name: "phone", use: { ...devices["Desktop Chrome"], viewport: { width: 360, height: 740 }, hasTouch: true } },
  ],
  webServer: [
    {
      // A real panel on a new database. Never reused, because the tests change its people.
      command: `${process.platform === "win32" ? ".\\gradlew.bat" : "./gradlew"} :daemon:e2eServer --console=plain`,
      cwd: "..",
      url: "http://127.0.0.1:18420/readyz",
      timeout: 180_000,
    },
    { command: "npm run dev", url: "http://localhost:5173", env: { PANEL_URL: "http://127.0.0.1:18420" } },
  ],
});
