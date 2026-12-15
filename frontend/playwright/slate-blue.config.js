import { defineConfig, devices } from "@playwright/test";

// Dedicated config for the V1-F4-C3 Slate-Blue inspector qualification.
//
// It drives the real compiled workspace bundle served by
// `playwright/slate-blue-server.mjs` with mocked RPC fixtures. It is browser
// evidence, not real authenticated backend acceptance.
export default defineConfig({
  testDir: "./ui/specs",
  testMatch: "slate-blue-inspector.spec.js",
  outputDir: "../test-results/slate-blue-run",
  fullyParallel: false,
  workers: 1,
  retries: 0,
  timeout: 120 * 1000,
  expect: { timeout: 15 * 1000 },
  reporter: "list",
  use: {
    ...devices["Desktop Chrome"],
    baseURL: process.env.SLATE_BLUE_BASE_URL ?? "http://127.0.0.1:3020",
    locale: "en-US",
    viewport: { width: 1600, height: 1000 },
    screenshot: "off",
    trace: "retain-on-failure",
    video: "off",
  },
});
