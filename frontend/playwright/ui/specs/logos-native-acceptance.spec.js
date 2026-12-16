import { execFile } from "node:child_process";
import { createHash } from "node:crypto";
import { chmod, mkdir, readFile, writeFile } from "node:fs/promises";
import { promisify } from "node:util";
import { join, resolve } from "node:path";
import { expect, test } from "@playwright/test";
import {
  authStatePath,
  evidenceDirectory,
  nativeOrigin,
} from "../../logos-native-test-paths.js";
import { completeOnboardingIfPresent } from "../../helpers/native-onboarding.js";

const execFileAsync = promisify(execFile);
const projectRoot = resolve(import.meta.dirname, "../../../../");
const workspaceSmoke = join(
  projectRoot,
  "docs/reports/p0-007/text-persistence-smoke.mjs",
);

async function sha256(bytes) {
  return createHash("sha256").update(bytes).digest("hex");
}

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

function projectRow(page, name) {
  return page.getByRole("article").filter({ hasText: name }).last();
}

async function renameProjectRow(row, newName, page) {
  const input = row.getByRole("textbox");
  await input.waitFor({ timeout: 10000 });
  await input.fill(newName);
  await input.press("Enter", { timeout: 10000 });
  await expect(
    page.getByRole("heading", { name: newName, exact: true }),
  ).toBeVisible();
}

async function renameProjectFromBreadcrumb(page, newName) {
  await page.getByTestId("project-title").dblclick();
  const nameInput = page.getByTestId("dashboard-header").getByRole("textbox");
  await nameInput.waitFor({ timeout: 10000 });
  await nameInput.fill(newName);
  await nameInput.press("Enter", { timeout: 10000 });
  await expect(page.getByTestId("project-title")).toHaveText(newName);
}

test("authenticated native Logos Dashboard and Workspace acceptance", async ({
  page,
  context,
}) => {
  test.setTimeout(8 * 60 * 1000);

  await mkdir(evidenceDirectory, { recursive: true, mode: 0o700 });
  await chmod(evidenceDirectory, 0o700);

  const localAssets = new Map([
    [
      "/js/main.js",
      await sha256(
        await readFile(
          join(projectRoot, "frontend/resources/public/js/main.js"),
        ),
      ),
    ],
    [
      "/js/main-dashboard.js",
      await sha256(
        await readFile(
          join(projectRoot, "frontend/resources/public/js/main-dashboard.js"),
        ),
      ),
    ],
    [
      "/css/main.css",
      await sha256(
        await readFile(
          join(projectRoot, "frontend/resources/public/css/main.css"),
        ),
      ),
    ],
  ]);
  const servedAssets = new Map();
  const pageErrors = [];
  const consoleErrors = [];
  const apiResponses = [];
  const navigationEvidence = [];

  page.on("response", (response) => {
    const responseUrl = new URL(response.url());
    if (localAssets.has(responseUrl.pathname)) {
      servedAssets.set(
        responseUrl.pathname,
        response
          .body()
          .then((body) => ({
            status: response.status(),
            hash: createHash("sha256").update(body).digest("hex"),
            fromServiceWorker: response.fromServiceWorker(),
          }))
          .catch(() => ({
            status: response.status(),
            hash: null,
            fromServiceWorker: response.fromServiceWorker(),
          })),
      );
    }
    if (
      responseUrl.origin === nativeOrigin &&
      responseUrl.pathname.startsWith("/api/")
    ) {
      apiResponses.push({
        path: responseUrl.pathname,
        status: response.status(),
      });
    }
  });
  page.on("pageerror", (error) =>
    pageErrors.push(sanitizeDiagnostic(error.message)),
  );
  page.on("console", (message) => {
    if (message.type() === "error") {
      consoleErrors.push(sanitizeDiagnostic(message.text()));
    }
  });

  await page.goto("/", { waitUntil: "domcontentloaded" });
  if (page.url().includes("screen=auth-login")) {
    throw new Error(
      "The saved session is expired or invalid. Run the local auth-state login command, then rerun this test.",
    );
  }
  await page.getByTestId("dashboard-header").waitFor({ timeout: 30000 });
  await completeOnboardingIfPresent(page);
  expect(new URL(page.url()).origin).toBe(nativeOrigin);
  const teamDisplay = page.locator('[class*="current-team-name"]').first();
  await expect(teamDisplay).toBeVisible();
  const teamName = (await teamDisplay.innerText()).trim();

  for (const [path, expectedHash] of localAssets) {
    await expect
      .poll(() => servedAssets.has(path), { timeout: 30000 })
      .toBe(true);
    const result = await servedAssets.get(path);
    expect(result.status, `${path} response`).toBe(200);
    expect(result.hash, `${path} deployed hash`).toBe(expectedHash);
    expect(result.fromServiceWorker, `${path} cache source`).toBe(false);
  }

  const projectRows = page.getByRole("article");
  const beforeCreate = await projectRows.allInnerTexts();
  await page.getByTestId("new-project-button").click();
  await expect(projectRows).toHaveCount(beforeCreate.length + 1, {
    timeout: 30000,
  });
  const afterCreate = await projectRows.allInnerTexts();
  const priorCounts = new Map();
  for (const text of beforeCreate) {
    priorCounts.set(text, (priorCounts.get(text) ?? 0) + 1);
  }
  const seenCounts = new Map();
  const createdIndex = afterCreate.findIndex((text) => {
    const seen = (seenCounts.get(text) ?? 0) + 1;
    seenCounts.set(text, seen);
    return seen > (priorCounts.get(text) ?? 0);
  });
  expect(createdIndex).toBeGreaterThanOrEqual(0);

  const createdRow = projectRows.nth(createdIndex);
  const projectName = `P0-008B-R2-${Date.now()}-long-project-name-layout-checks-card-actions-at-narrow-widths`;
  await renameProjectRow(createdRow, projectName, page);
  await createdRow.getByRole("heading", { name: projectName }).click();
  await expect(page.getByTestId("project-title")).toHaveText(projectName);
  await expect(page.getByTestId("projects-breadcrumb-link")).toHaveAttribute(
    "href",
    /screen=dashboard-recent.*team-id=/,
  );

  const projectUrl = new URL(page.url());
  const teamId = projectUrl.searchParams.get("team-id");
  expect(teamId, "active team route ID").toBeTruthy();
  const projectsLink = page.getByRole("link", { name: "Projects" });
  const href = new URL(await projectsLink.getAttribute("href"), page.url());
  expect(href.origin).toBe(nativeOrigin);
  expect(href.searchParams.get("team-id")).toBe(teamId);
  expect(await projectsLink.getAttribute("href")).toBeTruthy();

  const screenshotPath = join(
    evidenceDirectory,
    `authenticated-project-listing-${Date.now()}.png`,
  );
  await page.screenshot({ path: screenshotPath, fullPage: false });
  await chmod(screenshotPath, 0o600);

  await projectsLink.click();
  await expect(page).toHaveURL(/screen=dashboard-recent/);
  expect(new URL(page.url()).searchParams.get("team-id")).toBe(teamId);
  await expect(page.getByTestId("dashboard-header")).toBeVisible();
  navigationEvidence.push({ method: "click", url: page.url() });

  await projectRow(page, projectName)
    .getByRole("heading", { name: projectName })
    .click();
  await expect(page.getByTestId("project-title")).toHaveText(projectName);
  const keyboardProjectsLink = page.getByRole("link", { name: "Projects" });
  await keyboardProjectsLink.focus();
  await expect(keyboardProjectsLink).toBeFocused();
  await page.keyboard.press("Enter");
  await expect(page).toHaveURL(/screen=dashboard-recent/);
  expect(new URL(page.url()).searchParams.get("team-id")).toBe(teamId);
  navigationEvidence.push({ method: "keyboard-enter", url: page.url() });

  await page.goBack();
  await expect(page.getByTestId("project-title")).toHaveText(projectName);
  navigationEvidence.push({ method: "history-back", url: page.url() });
  await page.goForward();
  await expect(page).toHaveURL(/screen=dashboard-recent/);
  expect(new URL(page.url()).searchParams.get("team-id")).toBe(teamId);
  navigationEvidence.push({ method: "history-forward", url: page.url() });

  const draftsRow = projectRow(page, "Drafts");
  await expect(draftsRow).toBeVisible();
  await draftsRow.getByTestId("project-options").press("Enter");
  await expect(page.getByTestId("project-rename")).toHaveCount(0);
  await expect(page.getByTestId("project-delete")).toHaveCount(0);
  await page.keyboard.press("Escape");

  await projectRow(page, projectName)
    .getByRole("heading", { name: projectName })
    .click();
  await expect(page.getByTestId("project-title")).toHaveText(projectName);
  const liveProjectName = `${projectName}-live`;
  await renameProjectFromBreadcrumb(page, liveProjectName);

  const sidebar = page.getByTestId("dashboard-sidebar");
  await sidebar.getByText("Drafts", { exact: true }).click();
  await expect(
    page.getByTestId("dashboard-header").getByRole("heading", { level: 1 }),
  ).toHaveText("Drafts");
  await expect(page.getByTestId("projects-breadcrumb-link")).toHaveCount(0);

  await page.goto(`/?screen=dashboard-recent&team-id=${teamId}`, {
    waitUntil: "domcontentloaded",
  });
  await page.getByTestId("dashboard-header").waitFor({ timeout: 30000 });
  await projectRow(page, liveProjectName)
    .getByRole("heading", { name: liveProjectName })
    .click();
  await expect(page.getByTestId("project-title")).toHaveText(liveProjectName);
  await page.getByTestId("new-file").click();
  await page.waitForURL(
    (url) => url.searchParams.get("screen") === "workspace",
    {
      timeout: 30000,
    },
  );

  const toolbar = page.getByRole("toolbar", { name: "Drawing tools" });
  await expect(toolbar.locator('button[data-tool="frame"]')).toBeVisible();
  await expect(
    toolbar.getByRole("button", { name: /Rectangle/ }),
  ).toBeVisible();
  await expect(toolbar.locator('button[data-tool="text"]')).toBeVisible();
  await expect(page.getByTestId("layer-tree")).toBeVisible();
  await expect(page.locator(".viewport-controls")).toBeVisible();

  const workspaceUrl = page.url();
  const runManifestPath = join(evidenceDirectory, "latest-run.json");
  const assetResults = await Promise.all(
    [...servedAssets.entries()].map(async ([path, result]) => [
      path,
      await result,
    ]),
  );
  await writeFile(
    runManifestPath,
    JSON.stringify(
      {
        origin: nativeOrigin,
        teamName,
        teamId,
        projectName: liveProjectName,
        workspaceUrl,
        screenshotPath,
      },
      null,
      2,
    ),
    { mode: 0o600 },
  );
  await chmod(runManifestPath, 0o600);

  await context.close();
  let smoke;
  try {
    smoke = await execFileAsync(process.execPath, [workspaceSmoke], {
      cwd: projectRoot,
      env: {
        ...process.env,
        LOGOS_TEST_STORAGE_STATE: authStatePath,
        LOGOS_TEST_WORKSPACE_URL: workspaceUrl,
        LOGOS_TEST_EVIDENCE_DIR: evidenceDirectory,
      },
      maxBuffer: 2 * 1024 * 1024,
    });
  } catch (error) {
    // Surface the child's own diagnostic instead of a generic subprocess exit.
    const stderr = sanitizeDiagnostic(error.stderr ?? "").trim();
    const stdout = sanitizeDiagnostic(error.stdout ?? "").trim();
    throw new Error(
      [
        "The Workspace smoke subprocess failed.",
        stderr && `stderr:\n${stderr}`,
        stdout && `stdout:\n${stdout}`,
      ]
        .filter(Boolean)
        .join("\n"),
      { cause: error },
    );
  }
  const outputStart = smoke.stdout.indexOf("{");
  if (outputStart < 0)
    throw new Error("Workspace smoke returned no JSON result.");
  const workspaceResult = JSON.parse(smoke.stdout.slice(outputStart));
  expect(workspaceResult.persistedFrame).toBe(true);
  expect(workspaceResult.persistedRectangle).toBe(true);
  expect(workspaceResult.persistedLayer).toBe(true);
  expect(workspaceResult.pngExport.filename).toMatch(/\.png$/i);
  expect(workspaceResult.pageErrors).toEqual([]);
  expect(workspaceResult.consoleErrors).toEqual([]);
  expect(pageErrors).toEqual([]);
  expect(consoleErrors).toEqual([]);

  const resultPath = join(evidenceDirectory, "latest-result.json");
  await writeFile(
    resultPath,
    JSON.stringify(
      {
        origin: nativeOrigin,
        teamName,
        teamId,
        projectName: liveProjectName,
        projectUrl: projectUrl.href,
        breadcrumbHref: href.href,
        navigationEvidence,
        screenshotPath,
        assets: Object.fromEntries(assetResults),
        pageErrors,
        consoleErrors,
        apiResponses: apiResponses.slice(-40),
        workspaceResult,
      },
      null,
      2,
    ),
    { mode: 0o600 },
  );
  await chmod(resultPath, 0o600);
});
