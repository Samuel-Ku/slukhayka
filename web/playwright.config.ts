import { defineConfig } from "@playwright/test";

/**
 * slk-20261214-12ce34 — the first repeatable browser scenario (catalog
 * search) runs against the app's OWN preview: the production build is
 * served by `vite preview`, started and stopped by the test run itself.
 * One command from `web/` repeats the whole cycle:
 *
 *   npx playwright test
 *
 * (one-time machine setup, like `npm ci`: `npx playwright install chromium`)
 *
 * Trace is retained on failure as a run artifact under `test-results/`
 * (gitignored — binary evidence never enters the tree, ADR-0016). The
 * scenario files use the `.e2e.ts` suffix and `testMatch` below so the
 * vitest suite never claims a Playwright spec of its own.
 */
export default defineConfig({
  testDir: "./e2e",
  testMatch: "**/*.e2e.ts",
  timeout: 30_000,
  expect: { timeout: 10_000 },
  fullyParallel: false,
  retries: 0,
  reporter: [["list"]],
  outputDir: "test-results",
  use: {
    baseURL: "http://127.0.0.1:4173",
    // The scenario drives the Ukrainian UI the component assertions were
    // written against; the app itself resolves uk for non-English devices.
    locale: "uk-UA",
    trace: "retain-on-failure",
    // The PWA service worker is a deployment concern, not this scenario's
    // subject; blocking it keeps the network stubs below authoritative.
    serviceWorkers: "block",
  },
  projects: [{ name: "chromium", use: { browserName: "chromium" } }],
  webServer: {
    command:
      "npm run build && npm run preview -- --port 4173 --strictPort --host 127.0.0.1",
    url: "http://127.0.0.1:4173",
    reuseExistingServer: false,
    timeout: 300_000,
  },
});
