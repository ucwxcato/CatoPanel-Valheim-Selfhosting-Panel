import { defineConfig, devices } from "@playwright/test";

// The built files, served by the panel itself with its real security headers, instead of the development server.
const built = !!process.env["E2E_BUILT"];
const baseURL = built ? "http://localhost:18420" : "http://localhost:5173";

export default defineConfig({
  testDir: "e2e",
  ...(built && { testIgnore: "components.spec.ts" }),
  forbidOnly: !!process.env["CI"],
  reporter: "list",
  use: { baseURL },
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
      env: { E2E_ORIGIN: baseURL },
    },
    ...(built ? [] : [{ command: "npm run dev", url: "http://localhost:5173", env: { PANEL_URL: "http://127.0.0.1:18420" } }]),
  ],
});
