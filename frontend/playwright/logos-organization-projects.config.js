// Logos P0-011C — Organization Project suite configuration.
//
// The organization interface only exists where the :logos-organizations flag is
// enabled, so this suite needs an explicit isolated origin. Authentication
// comes from protected storage-state files created by
// `playwright/scripts/logos-auth-state.mjs`; nothing is stored in the repo.
//
//   LOGOS_ORGANIZATIONS_ORIGIN              isolated runtime (required)
//   LOGOS_ORGANIZATIONS_AUTH_STATE          first user state file
//   LOGOS_ORGANIZATIONS_SECOND_AUTH_STATE   second user state file
//   LOGOS_ORGANIZATIONS_EVIDENCE_DIR        where JSON evidence is written
//   LOGOS_ORGANIZATIONS_HEADLESS=0          run headed
//   LOGOS_ORGANIZATIONS_ALLOW_LIVE=1        allow the live origin (port 3449)
import { defineConfig, devices } from "@playwright/test";
import { homedir } from "node:os";
import { join } from "node:path";
import {
  browserDirectory,
  ensurePrivateDirectory,
  ensurePrivateFile,
} from "./logos-native-test-paths.js";

const origin = process.env.LOGOS_ORGANIZATIONS_ORIGIN;
if (!origin) {
  throw new Error(
    "LOGOS_ORGANIZATIONS_ORIGIN is required. Run this suite against the " +
      "isolated runtime where :logos-organizations is enabled " +
      "(for example http://127.0.0.1:4477).",
  );
}

const parsed = new URL(origin);
if (!["127.0.0.1", "localhost", "::1", "[::1]"].includes(parsed.hostname)) {
  throw new Error(
    `Refusing to run against a non-loopback origin: ${parsed.host}`,
  );
}
if (
  parsed.port === "3449" &&
  process.env.LOGOS_ORGANIZATIONS_ALLOW_LIVE !== "1"
) {
  throw new Error(
    "Refusing to run the organization suite against the live runtime on port " +
      "3449; the flag is off there. Set LOGOS_ORGANIZATIONS_ALLOW_LIVE=1 only " +
      "if the live runtime really serves the feature.",
  );
}

const stateRoot =
  process.env.LOGOS_ORGANIZATIONS_STATE_DIR ??
  join(
    homedir(),
    ".local",
    "state",
    "logos-penpot-native",
    "p0-010b1",
    "browser",
  );
const authState =
  process.env.LOGOS_ORGANIZATIONS_AUTH_STATE ?? join(stateRoot, "user-a.json");
const secondAuthState =
  process.env.LOGOS_ORGANIZATIONS_SECOND_AUTH_STATE ??
  join(stateRoot, "user-b.json");
const evidenceDirectory =
  process.env.LOGOS_ORGANIZATIONS_EVIDENCE_DIR ?? join(stateRoot, "evidence");

process.env.PLAYWRIGHT_BROWSERS_PATH ??= browserDirectory;
// Export the resolved paths so the spec files (which run in worker processes)
// use exactly the same state files and evidence directory.
process.env.LOGOS_ORGANIZATIONS_AUTH_STATE ??= authState;
process.env.LOGOS_ORGANIZATIONS_SECOND_AUTH_STATE ??= secondAuthState;
process.env.LOGOS_ORGANIZATIONS_EVIDENCE_DIR ??= evidenceDirectory;

await ensurePrivateDirectory(stateRoot);
await ensurePrivateDirectory(evidenceDirectory);

for (const [label, file] of [
  ["first user", authState],
  ["second user", secondAuthState],
]) {
  try {
    await ensurePrivateFile(file);
  } catch (error) {
    if (error.code === "ENOENT") {
      throw new Error(
        `Missing ${label} authentication state (${file}). Create it with:\n` +
          `  node playwright/scripts/logos-auth-state.mjs login --origin ${origin} --state ${file}`,
      );
    }
    throw error;
  }
}

export default defineConfig({
  testDir: "./ui/specs",
  testMatch: "logos-organization-projects*.spec.js",
  outputDir: join(evidenceDirectory, "test-results"),
  fullyParallel: false,
  workers: 1,
  timeout: 5 * 60 * 1000,
  expect: { timeout: 30000 },
  reporter: [["list"]],
  use: {
    ...devices["Desktop Chrome"],
    baseURL: origin,
    storageState: authState,
    actionTimeout: 15000,
    headless: process.env.LOGOS_ORGANIZATIONS_HEADLESS !== "0",
    locale: "en-US",
    viewport: { width: 1600, height: 1000 },
    screenshot: "off",
    trace: "off",
    video: "off",
    launchOptions: { args: ["--no-sandbox"] },
  },
});
