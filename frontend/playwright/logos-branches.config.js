// Logos P0-012E — Branch Workspace suite configuration.
//
// The Branch bar only exists where :logos-branches is enabled, so this suite
// needs an explicit isolated origin. Authentication comes from protected
// storage-state files created by `playwright/scripts/logos-auth-state.mjs`;
// nothing is stored in the repo.
//
//   LOGOS_BRANCHES_ORIGIN              isolated runtime (required)
//   LOGOS_BRANCHES_AUTH_STATE          first user state file
//   LOGOS_BRANCHES_SECOND_AUTH_STATE   second user state file
//   LOGOS_BRANCHES_EVIDENCE_DIR        where JSON evidence is written
//   LOGOS_BRANCHES_FLAG_OFF_ORIGIN     origin with the flag off (optional)
//   LOGOS_BRANCHES_HEADLESS=0          run headed
//   LOGOS_BRANCHES_ALLOW_LIVE=1        allow the live origin (port 3449)
import { defineConfig, devices } from "@playwright/test";
import { homedir } from "node:os";
import { join } from "node:path";
import {
  browserDirectory,
  ensurePrivateDirectory,
  ensurePrivateFile,
} from "./logos-native-test-paths.js";

const origin = process.env.LOGOS_BRANCHES_ORIGIN;
if (!origin) {
  throw new Error(
    "LOGOS_BRANCHES_ORIGIN is required. Run this suite against the isolated " +
      "runtime where :logos-branches is enabled (for example " +
      "http://127.0.0.1:4479).",
  );
}

const parsed = new URL(origin);
if (!["127.0.0.1", "localhost", "::1", "[::1]"].includes(parsed.hostname)) {
  throw new Error(
    `Refusing to run against a non-loopback origin: ${parsed.host}`,
  );
}
if (parsed.port === "3449" && process.env.LOGOS_BRANCHES_ALLOW_LIVE !== "1") {
  throw new Error(
    "Refusing to run the branch suite against the live runtime on port 3449; " +
      "the flag is off there.",
  );
}

const stateRoot =
  process.env.LOGOS_BRANCHES_STATE_DIR ??
  join(
    homedir(),
    ".local",
    "state",
    "logos-penpot-native",
    "p0-012e",
    "browser",
  );
const authState =
  process.env.LOGOS_BRANCHES_AUTH_STATE ?? join(stateRoot, "user-a.json");
const secondAuthState =
  process.env.LOGOS_BRANCHES_SECOND_AUTH_STATE ??
  join(stateRoot, "user-b.json");
const evidenceDirectory =
  process.env.LOGOS_BRANCHES_EVIDENCE_DIR ?? join(stateRoot, "evidence");

process.env.PLAYWRIGHT_BROWSERS_PATH ??= browserDirectory;
process.env.LOGOS_BRANCHES_AUTH_STATE ??= authState;
process.env.LOGOS_BRANCHES_SECOND_AUTH_STATE ??= secondAuthState;
process.env.LOGOS_BRANCHES_EVIDENCE_DIR ??= evidenceDirectory;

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
  testMatch: "logos-branch-workspace*.spec.js",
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
    headless: process.env.LOGOS_BRANCHES_HEADLESS !== "0",
    locale: "en-US",
    viewport: { width: 1600, height: 1000 },
    screenshot: "off",
    trace: "off",
    video: "off",
  },
});
