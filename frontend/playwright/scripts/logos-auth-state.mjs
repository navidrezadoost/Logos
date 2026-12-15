import { chmod, lstat, open, rename, rm } from "node:fs/promises";
import { createInterface } from "node:readline/promises";
import { stdin, stdout } from "node:process";
import { dirname } from "node:path";
import {
  authStatePath as defaultAuthStatePath,
  browserDirectory,
  ensurePrivateDirectory as ensurePrivatePath,
  ensurePrivateFile as verifyPrivateFile,
  nativeOrigin,
} from "../logos-native-test-paths.js";

// Origin and state file are configurable so the same protected helper can
// target an isolated runtime. Nothing else changes: the password is still read
// from the terminal unless the operator opts into environment values, and the
// state file is still stored outside the repository with owner-only access.
function argValue(name) {
  const index = process.argv.indexOf(`--${name}`);
  return index >= 0 ? process.argv[index + 1] : undefined;
}

function assertLoopback(uri) {
  const parsed = new URL(uri);
  const ok = ["127.0.0.1", "localhost", "::1", "[::1]"].includes(
    parsed.hostname,
  );
  if (!ok) {
    throw new Error(
      `Refusing to authenticate against a non-loopback origin: ${parsed.host}`,
    );
  }
  return uri.replace(/\/$/, "");
}

const origin = assertLoopback(
  argValue("origin") ?? process.env.LOGOS_AUTH_ORIGIN ?? nativeOrigin,
);
const storageStatePath =
  argValue("state") ?? process.env.LOGOS_AUTH_STATE ?? defaultAuthStatePath;

process.env.PLAYWRIGHT_BROWSERS_PATH ??= browserDirectory;

const { chromium } = await import("@playwright/test");

async function ensurePrivateDirectory() {
  await ensurePrivatePath(dirname(storageStatePath));
}

async function removeState() {
  try {
    const info = await lstat(storageStatePath);
    if (info.isSymbolicLink() || !info.isFile()) {
      throw new Error(
        "Refusing to remove a non-regular authentication state file.",
      );
    }
    if (typeof process.getuid === "function" && info.uid !== process.getuid()) {
      throw new Error(
        "Refusing to remove authentication state owned by another user.",
      );
    }
    await rm(storageStatePath);
    return true;
  } catch (error) {
    if (error.code === "ENOENT") return false;
    throw error;
  }
}

function ask(prompt) {
  const interfaceForPrompt = createInterface({ input: stdin, output: stdout });
  return interfaceForPrompt
    .question(prompt)
    .finally(() => interfaceForPrompt.close());
}

function askSecret(prompt) {
  if (!stdin.isTTY || typeof stdin.setRawMode !== "function") {
    throw new Error("Run the login command from an interactive terminal.");
  }

  return new Promise((resolve, reject) => {
    stdout.write(prompt);
    stdin.setRawMode(true);
    stdin.resume();

    let value = "";
    const finish = (error) => {
      stdin.off("data", onData);
      stdin.setRawMode(false);
      stdout.write("\n");
      if (error) reject(error);
      else resolve(value);
    };
    const onData = (chunk) => {
      for (const character of chunk.toString()) {
        if (character === "\u0003") {
          finish(new Error("Login was cancelled."));
          return;
        }
        if (character === "\r" || character === "\n") {
          finish();
          return;
        }
        if (character === "\u007f" || character === "\b") {
          value = value.slice(0, -1);
          continue;
        }
        value += character;
      }
    };

    stdin.on("data", onData);
  });
}

function browserLaunchOptions(defaultHeadless = false) {
  const headless =
    process.env.LOGOS_AUTH_HEADLESS === undefined
      ? defaultHeadless
      : process.env.LOGOS_AUTH_HEADLESS !== "0";
  return { headless };
}

// Environment credentials are opt-in and are never written to disk; they exist
// so an isolated qualification run can be automated without a TTY.
async function readEmail() {
  if (process.env.LOGOS_AUTH_EMAIL) return process.env.LOGOS_AUTH_EMAIL.trim();
  return (await ask("Disposable account email: ")).trim();
}

async function readPassword() {
  if (process.env.LOGOS_AUTH_PASSWORD) return process.env.LOGOS_AUTH_PASSWORD;
  return await askSecret("Disposable account password: ");
}

async function readFullname() {
  if (process.env.LOGOS_AUTH_FULLNAME) {
    return process.env.LOGOS_AUTH_FULLNAME.trim();
  }
  return (await ask("Disposable account full name: ")).trim();
}

async function saveState(context) {
  const state = await context.storageState();
  const temporaryPath = `${storageStatePath}.${process.pid}.${Date.now()}.tmp`;
  try {
    const file = await open(temporaryPath, "wx", 0o600);
    try {
      await file.writeFile(JSON.stringify(state));
    } finally {
      await file.close();
    }
    await chmod(temporaryPath, 0o600);
    await rename(temporaryPath, storageStatePath);
    await chmod(storageStatePath, 0o600);
  } finally {
    await rm(temporaryPath, { force: true });
  }
}

async function login() {
  const email = await readEmail();
  if (!email) throw new Error("Email cannot be empty.");
  let password = await readPassword();
  if (!password) throw new Error("Password cannot be empty.");

  const browser = await chromium.launch(browserLaunchOptions());
  const context = await browser.newContext({
    viewport: { width: 1600, height: 1000 },
  });
  try {
    const page = await context.newPage();
    await page.goto(`${origin}/?screen=auth-login`, {
      waitUntil: "domcontentloaded",
    });
    await page.locator('input[name="email"]').fill(email);
    // Some deployments show the password field immediately and submit both
    // values at once; others ask for the email first. Click the continue
    // button only when the password field is not on the page yet, so a
    // single-step form never triggers a spurious failed login.
    if ((await page.locator('input[name="password"]').count()) === 0) {
      await page.getByTestId("login-submit").click();
      await page.locator('input[name="password"]').waitFor({ timeout: 15000 });
    }
    await page.locator('input[name="password"]').fill(password);
    password = "";
    await page.getByTestId("login-submit").click();
    await page.getByTestId("dashboard-header").waitFor({ timeout: 30000 });
    if (new URL(page.url()).origin !== origin) {
      throw new Error("Login left the native Logos application origin.");
    }

    await saveState(context);
    console.log("Authenticated Playwright state saved outside the repository.");
    console.log("State-file permissions are owner read/write only.");
  } catch {
    password = "";
    throw new Error(
      "Login did not reach the Logos Dashboard. Check account status and retry; no state was saved.",
    );
  } finally {
    password = "";
    await context.close();
    await browser.close();
  }
}

async function register() {
  const fullname = await readFullname();
  const email = await readEmail();
  if (!fullname) throw new Error("Full name cannot be empty.");
  if (!email) throw new Error("Email cannot be empty.");
  let password = await readPassword();
  if (!password) throw new Error("Password cannot be empty.");

  const browser = await chromium.launch(browserLaunchOptions());
  const context = await browser.newContext({
    viewport: { width: 1600, height: 1000 },
  });
  try {
    const page = await context.newPage();
    await page.goto(`${origin}/?screen=auth-register`, {
      waitUntil: "domcontentloaded",
    });
    await page.locator('input[name="fullname"]').fill(fullname);
    await page.locator('input[name="email"]').fill(email);
    await page.locator('input[name="password"]').fill(password);
    password = "";
    await page.getByTestId("register-form-submit").click();
    await page.waitForURL(/screen=(auth-register-success|dashboard-recent)/, {
      timeout: 30000,
    });
    if (new URL(page.url()).origin !== origin) {
      throw new Error("Registration left the native Logos application origin.");
    }
    console.log("Registration completed through the native Penpot form.");
    console.log(
      "If email verification is pending, activate this test profile through the local development SREPL before login.",
    );
  } catch {
    password = "";
    throw new Error(
      "Registration did not complete in the Logos application. Check the account status and retry; no password was saved.",
    );
  } finally {
    password = "";
    await context.close();
    await browser.close();
  }
}

async function logout() {
  await ensurePrivateDirectory();
  try {
    await verifyPrivateFile(storageStatePath);
  } catch (error) {
    if (error.code === "ENOENT") {
      console.log("No local authentication state exists.");
      return;
    }
    throw error;
  }

  const browser = await chromium.launch(browserLaunchOptions());
  const context = await browser.newContext({ storageState: storageStatePath });
  let serverLogoutCompleted = false;
  try {
    const page = await context.newPage();
    await page.goto(`${origin}/`, { waitUntil: "domcontentloaded" });
    if (!page.url().includes("screen=auth-login")) {
      await page.getByTestId("dashboard-header").waitFor({ timeout: 20000 });
      await page.getByTestId("profile-btn").click();
      await page.getByTestId("logout-profile-opt").click();
      await page.waitForURL(/screen=auth-login/, { timeout: 20000 });
      serverLogoutCompleted = true;
    }
    await removeState();
    console.log(
      serverLogoutCompleted
        ? "Server logout completed and local authentication state was deleted."
        : "The server session was already inactive; local authentication state was deleted.",
    );
  } finally {
    await context.close();
    await browser.close();
  }
}

async function checkState() {
  try {
    await verifyPrivateFile(storageStatePath);
  } catch (error) {
    if (error.code === "ENOENT") {
      console.log("Authentication state is missing. Run the login command.");
      process.exitCode = 2;
      return;
    }
    throw error;
  }

  const browser = await chromium.launch(browserLaunchOptions(true));
  const context = await browser.newContext({ storageState: storageStatePath });
  try {
    const page = await context.newPage();
    await page.goto(`${origin}/`, { waitUntil: "domcontentloaded" });
    try {
      await page.getByTestId("dashboard-header").waitFor({ timeout: 12000 });
      if (new URL(page.url()).origin !== origin) {
        throw new Error(
          "The stored session did not remain on the native Logos origin.",
        );
      }
      console.log("Authentication state is valid for the native Logos origin.");
    } catch {
      console.log(
        "Authentication state is expired or invalid. Run login again.",
      );
      process.exitCode = 2;
    }
  } finally {
    await context.close();
    await browser.close();
  }
}

const command = process.argv[2];
await ensurePrivateDirectory();

if (command === "login") {
  await login();
} else if (command === "register") {
  await register();
} else if (command === "logout") {
  await logout();
} else if (command === "clear") {
  const deleted = await removeState();
  console.log(
    deleted
      ? "Local authentication state deleted."
      : "No local authentication state exists.",
  );
} else if (command === "status") {
  await checkState();
} else {
  console.log(
    "Usage: node playwright/scripts/logos-auth-state.mjs " +
      "<register|login|status|logout|clear> [--origin <uri>] [--state <file>]",
  );
  process.exitCode = 2;
}
