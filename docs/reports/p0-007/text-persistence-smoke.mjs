import { chmodSync, lstatSync, mkdirSync, readFileSync } from "node:fs";
import { resolve } from "node:path";
import { chromium } from "../../../exporter/node_modules/playwright/index.mjs";
import { inspectPng } from "./png-content.mjs";

const workspaceUrl = process.env.LOGOS_TEST_WORKSPACE_URL;
const email = process.env.LOGOS_TEST_EMAIL;
const password = process.env.LOGOS_TEST_PASSWORD;
const storageStatePath = process.env.LOGOS_TEST_STORAGE_STATE;
const token =
  process.env.LOGOS_TEXT_TOKEN ?? `LOGOS_TEXT_PERSISTENCE_${Date.now()}`;
const evidenceDir = resolve(process.env.LOGOS_TEST_EVIDENCE_DIR ?? "/tmp");

if (!workspaceUrl || (!storageStatePath && (!email || !password))) {
  throw new Error(
    "Set LOGOS_TEST_WORKSPACE_URL and either LOGOS_TEST_STORAGE_STATE or the test email and password.",
  );
}

if (storageStatePath) {
  const stateInfo = lstatSync(storageStatePath);
  if (
    stateInfo.isSymbolicLink() ||
    !stateInfo.isFile() ||
    (stateInfo.mode & 0o077) !== 0 ||
    (typeof process.getuid === "function" && stateInfo.uid !== process.getuid())
  ) {
    throw new Error("LOGOS_TEST_STORAGE_STATE must be a private regular file.");
  }
}

mkdirSync(evidenceDir, { recursive: true });
chmodSync(evidenceDir, 0o700);

const browser = await chromium.launch({
  headless: false,
  args: ["--no-sandbox"],
});
const context = await browser.newContext({
  viewport: { width: 1600, height: 1000 },
  acceptDownloads: true,
  locale: "en-US",
  ...(storageStatePath ? { storageState: storageStatePath } : {}),
});
const page = await context.newPage();
const pageErrors = [];
const consoleErrors = [];
const saveResponses = [];

const sanitizeDiagnostic = (value) =>
  String(value)
    .replace(/https?:\/\/[^\s"']+/g, (rawUrl) => {
      try {
        const parsed = new URL(rawUrl);
        return `${parsed.origin}${parsed.pathname}`;
      } catch {
        return "[url]";
      }
    })
    .replace(/[\w.+-]+@[\w.-]+\.[A-Za-z]{2,}/g, "[email]")
    .replace(
      /(token|authorization|password)(\s*[:=]\s*)[^\s,}]+/gi,
      "$1$2[redacted]",
    );

page.on("pageerror", (error) =>
  pageErrors.push(sanitizeDiagnostic(error.message)),
);
page.on("console", (message) => {
  if (message.type() === "error") {
    consoleErrors.push(sanitizeDiagnostic(message.text()));
  }
});
page.on("response", (response) => {
  if (new URL(response.url()).pathname.includes("update-file")) {
    saveResponses.push({
      status: response.status(),
      path: new URL(response.url()).pathname,
    });
  }
});

try {
  const appUrl = new URL("/", workspaceUrl).href;
  await page.goto(appUrl, { waitUntil: "domcontentloaded" });
  if (!storageStatePath) {
    await page.locator('input[name="email"]').fill(email);
    await page.getByTestId("login-submit").click();
    await page.locator('input[name="password"]').waitFor({ timeout: 15000 });
    await page.locator('input[name="password"]').fill(password);
    await page.getByTestId("login-submit").click();
    await page.waitForURL((url) => !url.href.includes("auth-login"), {
      timeout: 30000,
    });
  } else if (page.url().includes("auth-login")) {
    throw new Error(
      "Authentication state expired or was invalidated; run the local login command again.",
    );
  }

  await page.goto(workspaceUrl, { waitUntil: "domcontentloaded" });
  await page.locator("header [class*=status-notification]").waitFor({
    timeout: 30000,
  });
  await page.waitForFunction(
    () =>
      document.querySelector("header [class*=status-notification]")?.title ===
      "Saved",
    undefined,
    { timeout: 30000 },
  );

  const viewport = page.locator(".viewport-controls");
  const bounds = await viewport.boundingBox();
  if (!bounds) throw new Error("The Workspace viewport is not visible.");

  const drawShape = async (tool, start, end, expectedLayer) => {
    const toolButton = page
      .getByRole("toolbar", { name: "Drawing tools" })
      .locator(`button[data-tool="${tool}"]`)
      .first();
    await toolButton.click();
    await page.waitForFunction(
      (toolName) =>
        document
          .querySelector(`button[data-tool="${toolName}"]`)
          ?.getAttribute("aria-pressed") === "true",
      tool,
      { timeout: 5000 },
    );

    await page.mouse.move(
      bounds.x + bounds.width * start[0],
      bounds.y + bounds.height * start[1],
    );
    await page.mouse.down();
    await page.mouse.move(
      bounds.x + bounds.width * end[0],
      bounds.y + bounds.height * end[1],
      { steps: 10 },
    );
    await page.mouse.up();
    await page
      .getByTestId("layer-tree")
      .getByText(expectedLayer, { exact: false })
      .first()
      .waitFor({ timeout: 15000 });
  };

  await drawShape("frame", [0.12, 0.18], [0.48, 0.53], "Board");
  await drawShape("rect", [0.2, 0.25], [0.36, 0.41], "Rectangle");

  await page.keyboard.press("Escape");
  await page
    .getByRole("toolbar", { name: "Drawing tools" })
    .locator('button[data-tool="text"]')
    .click();
  await page.waitForFunction(
    () =>
      document
        .querySelector('button[data-tool="text"]')
        ?.getAttribute("aria-pressed") === "true",
    undefined,
    { timeout: 5000 },
  );

  const startX = bounds.x + bounds.width * 0.72;
  const startY = bounds.y + bounds.height * 0.58;
  const endX = bounds.x + bounds.width * 0.88;
  const endY = bounds.y + bounds.height * 0.66;
  await page.mouse.move(startX, startY);
  await page.waitForTimeout(150);
  await page.mouse.down();
  await page.waitForTimeout(100);
  await page.mouse.move(endX, endY, { steps: 10 });
  await page.waitForTimeout(100);
  await page.mouse.up();

  const editor = page.locator('[contenteditable="true"]').last();
  await editor.waitFor({ timeout: 10000 });
  await page.keyboard.type(token);
  await page.waitForFunction(
    (value) =>
      [...document.querySelectorAll('[contenteditable="true"]')].some((node) =>
        node.textContent.includes(value),
      ),
    token,
    { timeout: 10000 },
  );
  const beforeSaveScreenshot = resolve(
    evidenceDir,
    "logos-text-before-save.png",
  );
  await page.screenshot({ path: beforeSaveScreenshot });
  chmodSync(beforeSaveScreenshot, 0o600);

  const startedAt = Date.now();
  const saveResponse = page.waitForResponse(
    (response) => new URL(response.url()).pathname.includes("update-file"),
    { timeout: 45000 },
  );
  // Keep the pending wait from rejecting when the browser closes, which would
  // otherwise replace the real interaction error with a generic close message.
  let saveResponseError = null;
  saveResponse.catch((error) => {
    saveResponseError = error;
  });
  // The drawing toolbar holds a drag handle whose accessible name also starts
  // with "Move". Scope the lookup to the toolbar and match the tool name
  // exactly, so the intended control is unambiguous.
  await page
    .getByRole("toolbar", { name: "Drawing tools" })
    .getByRole("button", { name: "Move (V)", exact: true })
    .click();
  await page.waitForFunction(
    () => document.querySelectorAll('[contenteditable="true"]').length === 0,
    undefined,
    { timeout: 10000 },
  );
  if (saveResponseError) throw saveResponseError;
  const response = await saveResponse;
  if (response.status() !== 200) {
    throw new Error(`Penpot update-file returned HTTP ${response.status()}.`);
  }
  await page.waitForFunction(
    () =>
      document.querySelector("header [class*=status-notification]")?.title ===
      "Saved",
    undefined,
    { timeout: 30000 },
  );
  await page.locator('[data-testid="layer-tree"]').getByText(token).waitFor({
    timeout: 15000,
  });
  await page
    .getByTestId("layer-tree")
    .getByText("Board", { exact: false })
    .first()
    .waitFor({ timeout: 15000 });
  await page.waitForFunction(
    () =>
      document
        .querySelector('[data-testid="layer-tree"]')
        ?.innerText.includes("Rectangle"),
    undefined,
    { timeout: 15000 },
  );
  const afterSaveScreenshot = resolve(evidenceDir, "logos-text-after-save.png");
  await page.screenshot({ path: afterSaveScreenshot });
  chmodSync(afterSaveScreenshot, 0o600);

  await page.reload({ waitUntil: "domcontentloaded" });
  await page.waitForFunction(
    () =>
      document.querySelector("header [class*=status-notification]")?.title ===
      "Saved",
    undefined,
    { timeout: 30000 },
  );
  await page.locator('[data-testid="layer-tree"]').getByText(token).waitFor({
    timeout: 15000,
  });
  await page
    .getByTestId("layer-tree")
    .getByText("Board", { exact: false })
    .first()
    .waitFor({ timeout: 15000 });
  const boardRow = page
    .getByTestId("layer-tree")
    .getByTestId("layer-row")
    .filter({ hasText: "Board" })
    .first();
  const boardToggle = boardRow.getByTestId("toggle-content");
  await boardToggle.click();
  await page.waitForFunction(
    () =>
      document
        .querySelector(
          '[data-testid="layer-tree"] [data-testid="toggle-content"]',
        )
        ?.getAttribute("aria-expanded") === "true",
    undefined,
    { timeout: 5000 },
  );
  const afterReloadScreenshot = resolve(
    evidenceDir,
    "logos-text-after-reload.png",
  );
  await page.screenshot({ path: afterReloadScreenshot });
  chmodSync(afterReloadScreenshot, 0o600);
  await page.waitForFunction(
    () =>
      document
        .querySelector('[data-testid="layer-tree"]')
        ?.innerText.includes("Rectangle"),
    undefined,
    { timeout: 15000 },
  );
  const renderedText = page
    .locator("svg.main_ui_workspace_viewport__render-shapes text")
    .filter({ hasText: token });
  await renderedText.waitFor({ timeout: 15000 });

  await page
    .getByTestId("layer-tree")
    .getByText("Board", { exact: false })
    .first()
    .click();
  await page.getByRole("button", { name: "Add export" }).last().click();
  const exportButton = page.getByRole("button", { name: "Export 1 element" });
  await exportButton.waitFor({ timeout: 10000 });
  const [download] = await Promise.all([
    page.waitForEvent("download"),
    exportButton.click(),
  ]);
  const exportPath = resolve(evidenceDir, download.suggestedFilename());
  await download.saveAs(exportPath);
  chmodSync(exportPath, 0o600);
  const exportBytes = readFileSync(exportPath);
  const exportedPng = inspectPng(exportBytes);
  if (!exportedPng.decoded) {
    throw new Error(
      "The exported PNG could not be decoded for content verification.",
    );
  }
  if (exportedPng.header.width < 2 || exportedPng.header.height < 2) {
    throw new Error(
      `The exported PNG is too small to hold content: ${exportedPng.header.width}x${exportedPng.header.height}.`,
    );
  }
  if (exportedPng.distinctColors < 2) {
    throw new Error(
      "The exported PNG is a blank image with a single color; the Board export did not render its contents.",
    );
  }

  if (pageErrors.length > 0) {
    throw new Error(`Browser page errors: ${pageErrors.join("; ")}`);
  }

  console.log(
    JSON.stringify(
      {
        file: await page.title(),
        token,
        save: {
          status: response.status(),
          path: new URL(response.url()).pathname,
          elapsedMs: Date.now() - startedAt,
          header: await page
            .locator("header [class*=status-notification]")
            .evaluate((node) => node.title),
        },
        persistedLayer: true,
        renderedText: await renderedText.textContent(),
        persistedFrame: true,
        persistedRectangle: true,
        pngExport: {
          filename: download.suggestedFilename(),
          bytes: exportBytes.length,
          width: exportedPng.header.width,
          height: exportedPng.header.height,
          distinctColors: exportedPng.distinctColors,
        },
        pageErrors,
        consoleErrors,
        saveResponses,
      },
      null,
      2,
    ),
  );
} catch (error) {
  process.stderr.write(
    `Workspace smoke failed: ${sanitizeDiagnostic(error?.message ?? error)}\n`,
  );
  process.exitCode = 1;
} finally {
  await browser.close();
}
