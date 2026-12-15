import { defineConfig, devices } from "@playwright/test";

// Dedicated config for the V1-F2-T1 file-card keyboard qualification.
//
// It is intentionally separate from `logos-native.config.js`: that config
// requires a live authenticated session and is meant for real backend
// acceptance. This config drives a mocked-RPC static build in headless
// Chromium, so its evidence is labelled "mocked-RPC browser", not
// "real authenticated backend acceptance".
//
// Set F2T1_BROWSERS_PATH to reuse an existing Playwright browser download.

process.env.PLAYWRIGHT_BROWSERS_PATH ??=
  process.env.F2T1_BROWSERS_PATH ?? process.env.PLAYWRIGHT_BROWSERS_PATH;

export default defineConfig({
  testDir: "./ui/specs",
  testMatch: "f2t1-*.spec.js",
  outputDir: "./.f2t1-results",
  fullyParallel: false,
  workers: 1,
  timeout: 90 * 1000,
  expect: { timeout: 15 * 1000 },
  reporter: "list",
  use: {
    ...devices["Desktop Chrome"],
    baseURL: process.env.F2T1_BASE_URL ?? "http://127.0.0.1:3000",
    locale: "en-US",
    viewport: { width: 1440, height: 900 },
    screenshot: "off",
    trace: "off",
    video: "off",
    launchOptions: { args: ["--no-sandbox"] },
  },
});
