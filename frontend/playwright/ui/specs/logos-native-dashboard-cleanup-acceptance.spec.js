import { chmod, mkdir, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { expect, test } from "@playwright/test";
import { evidenceDirectory } from "../../logos-native-test-paths.js";
import { completeOnboardingIfPresent } from "../../helpers/native-onboarding.js";

test("authenticated Dashboard removes promotions and keeps product flows", async ({
  page,
}) => {
  const evidencePath = join(
    evidenceDirectory,
    "aurora-r1d1c1-dashboard-cleanup",
  );
  await mkdir(evidencePath, { recursive: true, mode: 0o700 });
  await chmod(evidencePath, 0o700);

  const pageErrors = [];
  const consoleErrors = [];
  let auroraEnabled = false;

  page.on("pageerror", (error) => pageErrors.push(error.message));
  page.on("console", (message) => {
    if (message.type() === "error") consoleErrors.push(message.text());
  });
  await page.route("**/js/config.js*", async (route) => {
    const response = await route.fetch();
    const config = await response.text();
    const flag = auroraEnabled ? "enable-logos-aurora-preview" : "";
    const updatedConfig = config.replace(
      /var penpotFlags\s*=\s*["'][^"']*["'];/,
      `var penpotFlags = "${flag}";`,
    );
    expect(updatedConfig).toContain(`var penpotFlags = "${flag}";`);
    await route.fulfill({ response, body: updatedConfig });
  });

  const verifyDashboardCleanup = async (appearance) => {
    await expect(page.getByTestId("dashboard-header")).toBeVisible();
    await expect(page.locator('[data-logos-appearance="aurora"]')).toHaveCount(
      appearance === "on" ? 1 : 0,
    );
    await expect(
      page.locator('[class*="dashboard-templates-section"]'),
    ).toHaveCount(0);
    await expect(page.locator('[class*="dashboard-cta"]')).toHaveCount(0);
    await expect(page.locator('[class*="cta-power-up"]')).toHaveCount(0);
    await expect(page.locator('[class*="team-hero"]')).toHaveCount(0);
    const subscriptionNotice = (
      await page.locator('[class*="nitrate-banner"]').allTextContents()
    )
      .join(" ")
      .toLowerCase();
    expect(subscriptionNotice).not.toMatch(
      /unlock features|create organization|upgrade|try for free/,
    );
    await expect(page.getByTestId("dashboard-sidebar")).toBeVisible();
    await expect(
      page.getByTestId("dashboard-sidebar").getByTestId("profile-btn"),
    ).toBeVisible();
    await expect(
      page.getByTestId("dashboard-sidebar").getByText("Libraries", {
        exact: true,
      }),
    ).toBeVisible();

    const content = await page
      .locator('[class*="dashboard-content"]')
      .evaluate((element) => ({
        clientWidth: element.clientWidth,
        clientHeight: element.clientHeight,
        scrollHeight: element.scrollHeight,
        scrollWidth: element.scrollWidth,
      }));
    expect(content.scrollWidth).toBeLessThanOrEqual(content.clientWidth);
    return { appearance, content };
  };

  await page.goto("/", { waitUntil: "domcontentloaded" });
  await page.getByTestId("dashboard-header").waitFor({ timeout: 30000 });
  await completeOnboardingIfPresent(page);
  const auroraOff = await verifyDashboardCleanup("off");
  const auroraOffScreenshot = join(evidencePath, "dashboard-aurora-off.png");
  await page.screenshot({ path: auroraOffScreenshot, fullPage: true });
  await chmod(auroraOffScreenshot, 0o600);

  const responsiveLayouts = [];
  for (const viewport of [
    { width: 1280, height: 800 },
    { width: 960, height: 720 },
    { width: 720, height: 900 },
  ]) {
    await page.setViewportSize(viewport);
    const content = await verifyDashboardCleanup("off");
    responsiveLayouts.push({ viewport, ...content });
    expect(
      await page.evaluate(() => document.documentElement.scrollWidth),
    ).toBeLessThanOrEqual(viewport.width);
  }

  await page.setViewportSize({ width: 390, height: 844 });
  const narrowDiagnostic = await page.evaluate(() => {
    const content = document.querySelector('[class*="dashboard-content"]');
    return {
      contentClientWidth: content.clientWidth,
      contentScrollWidth: content.scrollWidth,
      documentWidth: document.documentElement.scrollWidth,
      viewportWidth: innerWidth,
    };
  });
  const narrowScreenshot = join(evidencePath, "dashboard-390x844-diagnostic.png");
  await page.screenshot({ path: narrowScreenshot, fullPage: true });
  await chmod(narrowScreenshot, 0o600);
  await page.setViewportSize({ width: 1600, height: 1000 });

  const sidebar = page.getByTestId("dashboard-sidebar");
  await sidebar.getByText("Libraries", { exact: true }).click();
  await expect(
    page.getByTestId("dashboard-header").getByRole("heading", {
      level: 1,
    }),
  ).toHaveText("Libraries");
  await expect(
    page.locator('[class*="dashboard-templates-section"]'),
  ).toHaveCount(0);

  await sidebar.getByText("Projects", { exact: true }).click();
  await expect(page.getByTestId("project-cards")).toBeVisible();
  const projectNames = await page
    .getByRole("article")
    .getByRole("heading")
    .allTextContents();
  const projectName = projectNames
    .map((name) => name.trim())
    .find((name) => name && name !== "Drafts");
  expect(
    projectName,
    "A normal project is needed for import acceptance",
  ).toBeTruthy();
  await page.getByRole("heading", { name: projectName, exact: true }).click();
  await expect(page.getByTestId("project-title")).toHaveText(projectName);

  const importInput = page.locator(
    '[data-testid="dashboard-header"] form[aria-hidden="true"] input[type="file"]',
  );
  await expect(importInput).toHaveAttribute("accept", ".penpot,.zip");
  await expect(importInput).toHaveAttribute("multiple", "");
  const [fileChooser] = await Promise.all([
    page.waitForEvent("filechooser"),
    page
      .getByTestId("dashboard-header")
      .getByRole("button", { name: "Options" })
      .click()
      .then(() => page.getByRole("menuitem", { name: "Import" }).click()),
  ]);
  expect(fileChooser.isMultiple()).toBe(true);
  await fileChooser.setFiles([]);

  await page
    .getByTestId("dashboard-sidebar")
    .getByTestId("profile-btn")
    .click();
  await expect(page.getByTestId("profile-profile-opt")).toBeVisible();
  await page.keyboard.press("Escape");

  auroraEnabled = true;
  await page.reload({ waitUntil: "domcontentloaded" });
  await page.getByTestId("dashboard-header").waitFor({ timeout: 30000 });
  await expect(page.locator('[data-logos-appearance="aurora"]')).toHaveCount(1);
  const auroraOn = await verifyDashboardCleanup("on");
  const auroraOnScreenshot = join(evidencePath, "dashboard-aurora-on.png");
  await page.screenshot({ path: auroraOnScreenshot, fullPage: true });
  await chmod(auroraOnScreenshot, 0o600);

  expect(pageErrors).toEqual([]);
  expect(consoleErrors).toEqual([]);
  const evidenceFile = join(evidencePath, "result.json");
  await writeFile(
    evidenceFile,
    JSON.stringify(
      {
        auroraOff,
        auroraOn,
        consoleErrors,
        fileImportEntryPoint: "project options menu opened .penpot/.zip picker",
        narrowDiagnostic,
        pageErrors,
        preserved: ["Libraries page", "profile menu", "file import picker"],
        removed: ["Dashboard templates panel", "subscription promotions"],
        responsiveLayouts,
        screenshots: [auroraOffScreenshot, auroraOnScreenshot, narrowScreenshot],
      },
      null,
      2,
    ),
    { mode: 0o600 },
  );
  await chmod(evidenceFile, 0o600);
});
