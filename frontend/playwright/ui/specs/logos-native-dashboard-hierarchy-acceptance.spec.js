import { chmod, mkdir, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { expect, test } from "@playwright/test";
import { evidenceDirectory } from "../../logos-native-test-paths.js";
import { completeOnboardingIfPresent } from "../../helpers/native-onboarding.js";

test("authenticated Dashboard hierarchy stays clear across supported widths", async ({
  page,
}) => {
  const hierarchyEvidenceDirectory = join(evidenceDirectory, "aurora-r1d1b");
  await mkdir(hierarchyEvidenceDirectory, { recursive: true, mode: 0o700 });
  await chmod(hierarchyEvidenceDirectory, 0o700);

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

  await page.goto("/", { waitUntil: "domcontentloaded" });
  await page.getByTestId("dashboard-header").waitFor({ timeout: 30000 });
  await completeOnboardingIfPresent(page);
  await expect(
    page.locator('[data-logos-dashboard-page-header="true"]'),
  ).toHaveCount(1);
  await expect(page.locator('[data-logos-appearance="aurora"]')).toHaveCount(0);

  const measureHeader = () =>
    page.evaluate(() => {
      const header = document.querySelector(
        '[data-logos-dashboard-page-header="true"]',
      );
      const title = header.querySelector("h1");
      const actions = header.querySelector(
        '[data-logos-dashboard-page-actions="true"]',
      );
      const content = document.querySelector('[class*="dashboard-content"]');
      const dashboard = document.querySelector("main");
      const deletedTab = document.querySelector('[data-testid="deleted-tab"]');
      const bounds = (element) => {
        const rect = element.getBoundingClientRect();
        return {
          bottom: Math.round(rect.bottom),
          height: Math.round(rect.height),
          left: Math.round(rect.left),
          right: Math.round(rect.right),
          top: Math.round(rect.top),
          width: Math.round(rect.width),
        };
      };
      const foreground = getComputedStyle(title).color;
      const channels = (color) =>
        color
          .match(/[\d.]+/g)
          .slice(0, 3)
          .map(Number);
      const luminance = (color) =>
        channels(color)
          .map((value) => {
            const channel = value / 255;
            return channel <= 0.04045
              ? channel / 12.92
              : ((channel + 0.055) / 1.055) ** 2.4;
          })
          .reduce(
            (sum, channel, index) =>
              sum + channel * [0.2126, 0.7152, 0.0722][index],
            0,
          );
      const textLuminance = luminance(foreground);
      const backgroundLuminance = luminance(
        getComputedStyle(header).backgroundColor,
      );
      const contrast =
        (Math.max(textLuminance, backgroundLuminance) + 0.05) /
        (Math.min(textLuminance, backgroundLuminance) + 0.05);

      return {
        actionBounds: actions ? bounds(actions) : null,
        auroraEnabled:
          document.querySelector('[data-logos-appearance="aurora"]') !== null,
        background: getComputedStyle(header).backgroundColor,
        content: {
          ...bounds(content),
          cssWidth: getComputedStyle(content).width,
          gridColumns: getComputedStyle(content).gridTemplateColumns,
          minWidth: getComputedStyle(content).minWidth,
        },
        dashboard: {
          ...bounds(dashboard),
          gridColumns: getComputedStyle(dashboard).gridTemplateColumns,
        },
        deletedTab: deletedTab ? bounds(deletedTab) : null,
        documentWidth: document.documentElement.scrollWidth,
        headerBounds: bounds(header),
        headerSize: {
          alignItems: getComputedStyle(header).alignItems,
          blockSize: getComputedStyle(header).blockSize,
          gridRow: getComputedStyle(header).gridRow,
          maxBlockSize: getComputedStyle(header).maxBlockSize,
          minBlockSize: getComputedStyle(header).minBlockSize,
        },
        heading: title?.innerText ?? null,
        headingColor: foreground,
        headingContrast: Number(contrast.toFixed(2)),
        titleBounds: title ? bounds(title) : null,
        actionSize: actions
          ? {
              blockSize: getComputedStyle(actions).blockSize,
              flexBasis: getComputedStyle(actions).flexBasis,
              position: getComputedStyle(actions).position,
            }
          : null,
        viewport: { height: innerHeight, width: innerWidth },
      };
    });

  const baseline = await measureHeader();
  expect(baseline.heading).toBeTruthy();
  const baselineScreenshot = join(
    hierarchyEvidenceDirectory,
    "projects-1600-aurora-off.png",
  );
  await page.screenshot({ path: baselineScreenshot, fullPage: false });
  await chmod(baselineScreenshot, 0o600);

  auroraEnabled = true;
  await page.reload({ waitUntil: "domcontentloaded" });
  await page.getByTestId("dashboard-header").waitFor({ timeout: 30000 });
  await expect(page.locator('[data-logos-appearance="aurora"]')).toHaveCount(1);
  await expect(
    page.locator('[data-logos-dashboard-page-header="true"]'),
  ).toHaveCount(1);

  const viewports = [
    { width: 1600, height: 1000 },
    { width: 1280, height: 800 },
    { width: 960, height: 720 },
    { width: 720, height: 900 },
    { width: 390, height: 844, diagnostic: true },
  ];
  const measurements = [];

  for (const viewport of viewports) {
    await page.setViewportSize({
      width: viewport.width,
      height: viewport.height,
    });
    const measurement = await measureHeader();
    measurements.push({
      ...measurement,
      diagnostic: viewport.diagnostic ?? false,
    });

    const screenshotPath = join(
      hierarchyEvidenceDirectory,
      `projects-${viewport.width}x${viewport.height}-aurora-on.png`,
    );
    await page.screenshot({ path: screenshotPath, fullPage: false });
    await chmod(screenshotPath, 0o600);

    const header = measurement.headerBounds;
    const actions = measurement.actionBounds;
    expect(measurement.auroraEnabled).toBe(true);
    expect(measurement.headingContrast).toBeGreaterThanOrEqual(4.5);
    expect(header.left).toBeGreaterThanOrEqual(0);
    expect(header.right, JSON.stringify(measurement)).toBeLessThanOrEqual(
      viewport.width,
    );

    if (!viewport.diagnostic) {
      expect(measurement.documentWidth).toBeLessThanOrEqual(viewport.width);
      expect(actions).not.toBeNull();
      expect(measurement.deletedTab).not.toBeNull();
      expect(
        measurement.deletedTab.right,
        `Deleted tab must fit in the content column at ${viewport.width}px`,
      ).toBeLessThanOrEqual(measurement.content.right);
      expect(
        actions.top,
        `Action group must start inside the header at ${viewport.width}px`,
      ).toBeGreaterThanOrEqual(header.top);
      expect(
        actions.bottom,
        `Action group must end inside the header at ${viewport.width}px: ${JSON.stringify({ header: measurement.headerBounds, actions })}`,
      ).toBeLessThanOrEqual(header.bottom);
      expect(actions.left).toBeGreaterThanOrEqual(header.left);
      expect(actions.right).toBeLessThanOrEqual(header.right);
      if (viewport.width <= 960) {
        expect(actions.top).toBeGreaterThanOrEqual(
          measurement.titleBounds.bottom,
        );
      }
    }
  }

  await page.setViewportSize({ width: 1600, height: 1000 });
  const sidebar = page.getByTestId("dashboard-sidebar");
  await sidebar.getByText("Drafts", { exact: true }).click();
  const dashboardHeader = page.getByTestId("dashboard-header");
  await expect(dashboardHeader.getByRole("heading", { level: 1 })).toHaveText(
    "Drafts",
  );
  await expect(dashboardHeader.getByTestId("new-file")).toBeVisible();
  await expect(
    dashboardHeader.getByRole("button", { name: "Pin/Unpin" }),
  ).toHaveCount(0);
  await expect(page.getByTestId("project-breadcrumb")).toHaveCount(0);
  const draftsScreenshot = join(
    hierarchyEvidenceDirectory,
    "drafts-aurora-on.png",
  );
  await page.screenshot({ path: draftsScreenshot, fullPage: false });
  await chmod(draftsScreenshot, 0o600);

  await sidebar.getByText("Libraries", { exact: true }).click();
  await expect(dashboardHeader.getByRole("heading", { level: 1 })).toHaveText(
    "Libraries",
  );
  const librariesScreenshot = join(
    hierarchyEvidenceDirectory,
    "libraries-aurora-on.png",
  );
  await page.screenshot({ path: librariesScreenshot, fullPage: false });
  await chmod(librariesScreenshot, 0o600);

  await sidebar.getByText("Projects", { exact: true }).click();
  const project = page
    .getByRole("article")
    .filter({ hasNotText: "Drafts" })
    .first();
  await project.locator("h2").click();
  await expect(page.getByTestId("project-breadcrumb")).toBeVisible();
  await expect(
    dashboardHeader.locator('[data-logos-dashboard-page-actions="true"]'),
  ).toBeVisible();
  const filesScreenshot = join(
    hierarchyEvidenceDirectory,
    "project-files-aurora-on.png",
  );
  await page.screenshot({ path: filesScreenshot, fullPage: false });
  await chmod(filesScreenshot, 0o600);

  const body = page.locator("body");
  const originalClasses = await body.getAttribute("class");
  const lightBackground = await page
    .locator('[data-logos-dashboard-page-header="true"]')
    .evaluate((element) => {
      document.body.classList.remove("default");
      document.body.classList.add("light");
      return getComputedStyle(element).backgroundColor;
    });
  expect(lightBackground).not.toBe("rgb(42, 47, 88)");
  await body.evaluate((element, className) => {
    element.setAttribute("class", className ?? "");
  }, originalClasses);

  expect(pageErrors).toEqual([]);
  expect(consoleErrors).toEqual([]);
  const resultPath = join(hierarchyEvidenceDirectory, "geometry.json");
  await writeFile(
    resultPath,
    JSON.stringify(
      {
        baseline,
        auroraHeaderBackground: measurements[0].background,
        lightHeaderBackground: lightBackground,
        measurements,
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
