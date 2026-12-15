import { defineConfig, devices } from "@playwright/test";
import { join } from "node:path";
import {
  authStatePath,
  browserDirectory,
  ensurePrivateDirectory,
  ensurePrivateFile,
  evidenceDirectory,
  nativeOrigin,
  stateDirectory,
} from "./logos-native-test-paths.js";

process.env.PLAYWRIGHT_BROWSERS_PATH ??= browserDirectory;

await ensurePrivateDirectory(stateDirectory);
await ensurePrivateDirectory(evidenceDirectory);
await ensurePrivateDirectory(join(evidenceDirectory, "test-results"));
try {
  await ensurePrivateFile(authStatePath);
} catch (error) {
  if (error.code === "ENOENT") {
    throw new Error(
      "Native acceptance needs an authenticated session. Run `node playwright/scripts/logos-auth-state.mjs login` first.",
    );
  }
  throw error;
}

export default defineConfig({
  testDir: "./ui/specs",
  testMatch: "logos-*-acceptance.spec.js",
  outputDir: join(evidenceDirectory, "test-results"),
  fullyParallel: false,
  workers: 1,
  timeout: 5 * 60 * 1000,
  expect: { timeout: 30000 },
  reporter: "list",
  use: {
    ...devices["Desktop Chrome"],
    baseURL: nativeOrigin,
    storageState: authStatePath,
    actionTimeout: 15000,
    headless: false,
    locale: "en-US",
    viewport: { width: 1600, height: 1000 },
    screenshot: "off",
    trace: "off",
    video: "off",
    launchOptions: { args: ["--no-sandbox"] },
  },
});
