import { chmod, mkdir, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { expect, test } from "@playwright/test";
import {
  evidenceDirectory,
  nativeOrigin,
} from "../../logos-native-test-paths.js";
import { completeOnboardingIfPresent } from "../../helpers/native-onboarding.js";

function sanitizeDiagnostic(value) {
  return String(value)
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
}

const statusNotification = (page) =>
  page.locator("header [class*=status-notification]");

async function waitForSaved(page) {
  await expect(statusNotification(page)).toHaveAttribute("title", "Saved", {
    timeout: 30000,
  });
}

// A private disposable project keeps this test away from every existing user
// design file.
async function createDisposableFile(page) {
  await page.goto("/", { waitUntil: "domcontentloaded" });
  if (page.url().includes("screen=auth-login")) {
    throw new Error(
      "The saved session is expired or invalid. Run the local auth-state login command, then rerun this test.",
    );
  }
  await page.getByTestId("dashboard-header").waitFor({ timeout: 30000 });
  await completeOnboardingIfPresent(page);

  const rows = page.getByRole("article");
  const before = await rows.allInnerTexts();
  await page.getByTestId("new-project-button").click();
  await expect(rows).toHaveCount(before.length + 1, { timeout: 30000 });
  const after = await rows.allInnerTexts();
  const priorCounts = new Map();
  for (const text of before) {
    priorCounts.set(text, (priorCounts.get(text) ?? 0) + 1);
  }
  const seenCounts = new Map();
  const createdIndex = after.findIndex((text) => {
    const seen = (seenCounts.get(text) ?? 0) + 1;
    seenCounts.set(text, seen);
    return seen > (priorCounts.get(text) ?? 0);
  });
  expect(createdIndex).toBeGreaterThanOrEqual(0);

  const createdRow = rows.nth(createdIndex);
  const projectName = `R3-UNDO-REDO-${Date.now()}`;
  const nameInput = createdRow.getByRole("textbox");
  await nameInput.waitFor({ timeout: 10000 });
  await nameInput.fill(projectName);
  await nameInput.press("Enter");
  await expect(page.getByRole("heading", { name: projectName })).toBeVisible();
  await createdRow.getByRole("heading", { name: projectName }).click();
  await page.getByTestId("project-title").waitFor({ timeout: 30000 });
  await page.getByTestId("new-file").click();
  await page.waitForURL(
    (url) => url.searchParams.get("screen") === "workspace",
    {
      timeout: 30000,
    },
  );
  await statusNotification(page).waitFor({ timeout: 30000 });
  await waitForSaved(page);
}

test("authenticated native Workspace undo and redo of a disposable shape", async ({
  page,
}) => {
  const runDirectory = join(evidenceDirectory, "r3-undo-redo");
  await mkdir(runDirectory, { recursive: true, mode: 0o700 });
  await chmod(runDirectory, 0o700);

  const pageErrors = [];
  const consoleErrors = [];
  page.on("pageerror", (error) =>
    pageErrors.push(sanitizeDiagnostic(error.message)),
  );
  page.on("console", (message) => {
    if (message.type() === "error") {
      consoleErrors.push(sanitizeDiagnostic(message.text()));
    }
  });

  await createDisposableFile(page);
  const workspaceUrl = page.url();
  await page.getByTestId("layer-tree").waitFor({ timeout: 15000 });

  const layerTree = page.getByTestId("layer-tree");
  // The file is new, so an exact "Rectangle" name identifies the single shape
  // this test creates.
  const rectangles = layerTree.getByText("Rectangle", { exact: true });
  await expect(rectangles).toHaveCount(0);

  const toolbar = page.getByRole("toolbar", { name: "Drawing tools" });
  await toolbar.locator('button[data-tool="rect"]').first().click();
  const bounds = await page.locator(".viewport-controls").boundingBox();
  if (!bounds) throw new Error("The Workspace viewport is not visible.");
  await page.mouse.move(
    bounds.x + bounds.width * 0.3,
    bounds.y + bounds.height * 0.3,
  );
  await page.mouse.down();
  await page.mouse.move(
    bounds.x + bounds.width * 0.6,
    bounds.y + bounds.height * 0.6,
    { steps: 10 },
  );
  await page.mouse.up();
  await expect(rectangles).toHaveCount(1, { timeout: 15000 });
  await page.screenshot({ path: join(runDirectory, "after-create.png") });

  await page.keyboard.press("Escape");
  await page.keyboard.press("Control+z");
  await expect(rectangles).toHaveCount(0, { timeout: 15000 });
  await page.screenshot({ path: join(runDirectory, "after-undo.png") });

  const saveResponse = page.waitForResponse(
    (response) =>
      new URL(response.url()).pathname.includes("update-file") &&
      response.status() === 200,
    { timeout: 45000 },
  );
  await page.keyboard.press("Control+Shift+z");
  await expect(rectangles).toHaveCount(1, { timeout: 15000 });
  const redoSave = await saveResponse;
  await waitForSaved(page);
  await page.screenshot({ path: join(runDirectory, "after-redo.png") });

  await page.reload({ waitUntil: "domcontentloaded" });
  await statusNotification(page).waitFor({ timeout: 30000 });
  await waitForSaved(page);
  await expect(
    page.getByTestId("layer-tree").getByText("Rectangle", { exact: true }),
  ).toHaveCount(1, { timeout: 15000 });
  await page.screenshot({ path: join(runDirectory, "after-reload.png") });

  expect(pageErrors).toEqual([]);
  expect(consoleErrors).toEqual([]);

  const resultPath = join(runDirectory, "undo-redo-result.json");
  await writeFile(
    resultPath,
    JSON.stringify(
      {
        origin: nativeOrigin,
        workspaceUrl,
        created: 1,
        afterUndo: 0,
        afterRedo: 1,
        persistedAfterReload: 1,
        redoSave: {
          status: redoSave.status(),
          path: new URL(redoSave.url()).pathname,
        },
        pageErrors,
        consoleErrors,
      },
      null,
      2,
    ),
    { mode: 0o600 },
  );
  await chmod(resultPath, 0o600);
});
