import { chmod, mkdir, writeFile } from "node:fs/promises";
import { createHash } from "node:crypto";
import { join } from "node:path";
import { expect, test } from "@playwright/test";
import { evidenceDirectory } from "../../logos-native-test-paths.js";
import { completeOnboardingIfPresent } from "../../helpers/native-onboarding.js";

function projectArticle(page, name) {
  return page
    .getByRole("article")
    .filter({ has: page.getByRole("heading", { name, exact: true }) });
}

function longNameFixture(page) {
  return page
    .getByRole("article")
    .filter({
      has: page.getByRole("heading", {
        name: /long-project-name-layout-checks-card-actions-at-narrow-widths-live$/,
      }),
    })
    .first();
}

async function presentationForLightTheme(grid) {
  return grid.evaluate((element) => {
    const body = document.body;
    const originalClasses = body.className;
    const appearance = document.querySelector(
      '[data-logos-appearance="aurora"]',
    );
    const originalAppearance = appearance?.getAttribute(
      "data-logos-appearance",
    );

    body.classList.remove("default");
    body.classList.add("light");
    appearance?.removeAttribute("data-logos-appearance");

    const card = element.querySelector(":scope > article");
    const projectHeader = card.querySelector('header[class*="project"]');
    const projectPreview = card.querySelector(
      '[data-testid="project-preview"]',
    );
    const heading = card.querySelector("h2");
    const actions = card.querySelector('[class*="project-actions"]');
    const style = getComputedStyle(element);
    const bounds = element.getBoundingClientRect();
    const result = {
      actionsDisplay: getComputedStyle(actions).display,
      cardBackground: getComputedStyle(card).backgroundColor,
      cardBorder: getComputedStyle(card).border,
      cardDisplay: getComputedStyle(card).display,
      cardPadding: getComputedStyle(card).padding,
      cardRadius: getComputedStyle(card).borderRadius,
      headingColor: getComputedStyle(heading).color,
      headingFont: getComputedStyle(heading).font,
      projectHeaderBackground: getComputedStyle(projectHeader).backgroundColor,
      projectHeaderPadding: getComputedStyle(projectHeader).padding,
      projectPreviewVisible:
        projectPreview !== null &&
        getComputedStyle(projectPreview).display !== "none",
      wrapperDisplay: getComputedStyle(element).display,
      gridGap: style.gap,
      cardLeft: Math.round(bounds.left),
      cardTop: Math.round(bounds.top),
    };

    body.className = originalClasses;
    if (appearance && originalAppearance !== null) {
      appearance.setAttribute("data-logos-appearance", originalAppearance);
    }
    return result;
  });
}

async function accessibleProjectRows(grid) {
  return grid.getByRole("article").evaluateAll((articles) =>
    articles.map((article) => ({
      heading: article.querySelector("h2")?.innerText ?? "",
      controls: [...article.querySelectorAll("button")]
        .map((button) => button.getAttribute("aria-label") ?? button.title)
        .filter(Boolean),
    })),
  );
}

async function recentFileTitles(grid) {
  return grid
    .getByRole("article")
    .evaluateAll((cards) =>
      cards.map((card) =>
        [
          ...card.querySelectorAll(
            '[class*="grid-container"] li[class*="project-thumbnail"]',
          ),
        ].map((item) => item.querySelector("h3")?.innerText.trim() ?? ""),
      ),
    );
}

async function fileImageVisibility(grid) {
  return grid.evaluate((element) =>
    [...element.querySelectorAll('[class*="grid-container"] img')].map(
      (image) => {
        const style = getComputedStyle(image);
        const rect = image.getBoundingClientRect();
        return {
          display: style.display,
          height: Math.round(rect.height),
          naturalWidth: image.naturalWidth,
          source: image.getAttribute("src"),
          visibility: style.visibility,
          width: Math.round(rect.width),
        };
      },
    ),
  );
}

async function selectFileLayout(page, layout) {
  const option = page.getByTestId(`dashboard-files-layout-${layout}`);
  if (!(await option.locator("input").isChecked())) {
    await option.click();
  }
  await expect(option.locator("input")).toBeChecked();
}

async function fileListPresentation(grid) {
  return grid.evaluate((element) => ({
    listRows: element.querySelectorAll(
      '[class*="grid-row"][class*="list-view"]',
    ).length,
    files: [...element.querySelectorAll('[class*="list-item-row"]')].map(
      (row) => {
        const style = getComputedStyle(row);
        const rect = row.getBoundingClientRect();
        return {
          display: style.display,
          height: Math.round(rect.height),
          name: row.getAttribute("aria-label"),
          visibility: style.visibility,
          width: Math.round(rect.width),
        };
      },
    ),
  }));
}

async function previewPixelHashes(page, sources) {
  return Object.fromEntries(
    await Promise.all(
      sources.map(async (source) => {
        const response = await page.request.get(source);
        expect(response.ok()).toBe(true);
        const body = await response.body();
        return [source, createHash("sha256").update(body).digest("hex")];
      }),
    ),
  );
}

test("authenticated Aurora project cards adapt to content width", async ({
  page,
}) => {
  const projectCardEvidenceDirectory = join(
    evidenceDirectory,
    "aurora-r1d1e0-project-identity-nav-20261128",
  );
  await mkdir(projectCardEvidenceDirectory, { recursive: true, mode: 0o700 });
  await chmod(projectCardEvidenceDirectory, 0o700);

  const pageErrors = [];
  const consoleErrors = [];
  const recentFilesRequests = [];
  let auroraEnabled = false;

  page.on("pageerror", (error) => pageErrors.push(error.message));
  page.on("request", (request) => {
    if (request.url().includes("/api/main/methods/get-team-recent-files")) {
      recentFilesRequests.push(request.url());
    }
  });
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
  await expect(page.locator('[data-logos-appearance="aurora"]')).toHaveCount(0);

  const grid = page.getByTestId("project-cards");
  await expect(grid).toHaveCount(1);
  await expect(grid).toBeVisible();
  const gridLayoutOption = page.getByTestId("dashboard-files-layout-grid");
  const gridWasSelected = await gridLayoutOption.locator("input").isChecked();
  if (!gridWasSelected) {
    await gridLayoutOption.click();
  }
  await expect(gridLayoutOption.locator("input")).toBeChecked();
  const offDisplay = await grid.evaluate(
    (element) => getComputedStyle(element).display,
  );
  expect(offDisplay).toBe("contents");
  const lightThemeBaseline = await presentationForLightTheme(grid);
  const accessibleRowsBaseline = await accessibleProjectRows(grid);
  const recentFileTitlesBaseline = await recentFileTitles(grid);
  const baselinePreviewSources = await grid
    .locator('li[class*="project-thumbnail"] img')
    .evaluateAll((images) =>
      [...new Set(images.map((image) => image.getAttribute("src")))].sort(),
    );
  const baselineGridImages = await fileImageVisibility(grid);
  expect(baselineGridImages.length).toBeGreaterThan(0);
  expect(
    baselineGridImages.every(
      (image) =>
        image.visibility !== "hidden" &&
        image.display !== "none" &&
        image.source,
    ),
  ).toBe(true);
  const baselinePreviewPixelHashes = baselinePreviewSources.length
    ? await previewPixelHashes(page, baselinePreviewSources)
    : {};
  const recentFilesRequestsBeforeAuroraReload = recentFilesRequests.length;
  const baselineScreenshot = join(
    projectCardEvidenceDirectory,
    "projects-1600-aurora-off.png",
  );
  await page.screenshot({ path: baselineScreenshot, fullPage: false });
  await chmod(baselineScreenshot, 0o600);

  auroraEnabled = true;
  await page.reload({ waitUntil: "domcontentloaded" });
  await page.getByTestId("dashboard-header").waitFor({ timeout: 30000 });
  await expect(page.locator('[data-logos-appearance="aurora"]')).toHaveCount(1);
  const regularProjectCards = grid.getByRole("article").filter({
    hasNot: page.getByRole("heading", { name: "Drafts", exact: true }),
  });
  await expect(
    regularProjectCards.first().getByTestId("project-preview"),
  ).toBeVisible();
  const previewRegions = await grid.getByRole("article").evaluateAll((cards) =>
    cards.map((card) => ({
      isDraft: card.querySelector("h2")?.innerText.trim() === "Drafts",
      previewCount: card.querySelectorAll('[data-testid="project-preview"]')
        .length,
      previewDisplay: card.querySelector('[data-testid="project-preview"]')
        ? getComputedStyle(
            card.querySelector('[data-testid="project-preview"]'),
          ).display
        : null,
      previewSource:
        card.querySelector('[data-testid="project-preview"] img')?.src ?? null,
      previewFrame: (() => {
        const frame = card.querySelector('[data-testid="project-preview"]');
        const icon = card.querySelector(
          '[data-testid="project-identity-icon"] svg',
        );
        const use = icon?.querySelector("use");
        const href = use?.getAttribute("href") ?? null;
        const symbol = href ? document.querySelector(href) : null;
        if (!frame) return null;
        const frameRect = frame.getBoundingClientRect();
        const iconRect = icon?.getBoundingClientRect();
        return {
          height: Math.round(frameRect.height),
          iconHeight: iconRect ? Math.round(iconRect.height) : null,
          iconHref: href,
          iconWidth: iconRect ? Math.round(iconRect.width) : null,
          symbolStroke: symbol ? getComputedStyle(symbol).stroke : null,
          symbolViewBox: symbol?.getAttribute("viewBox") ?? null,
          useHeight: Number(use?.getAttribute("height")) || null,
          useWidth: Number(use?.getAttribute("width")) || null,
          width: Math.round(frameRect.width),
        };
      })(),
      fallbackCount: card.querySelectorAll(
        '[data-testid="project-preview"] [class*="project-preview-placeholder"]',
      ).length,
      placeholderSvgCount: card.querySelectorAll(
        '[data-testid="project-preview"] [class*="project-preview-placeholder"] svg',
      ).length,
      previewAriaHidden:
        card
          .querySelector('[data-testid="project-preview"]')
          ?.getAttribute("aria-hidden") ?? null,
    })),
  );
  const regularPreviewRegions = previewRegions.filter(
    ({ isDraft }) => !isDraft,
  );
  expect(regularPreviewRegions.length).toBeGreaterThan(0);
  expect(
    regularPreviewRegions.every(({ previewCount }) => previewCount === 1),
  ).toBe(true);
  expect(
    regularPreviewRegions.every(
      ({ previewDisplay }) => previewDisplay === "grid",
    ),
  ).toBe(true);
  expect(
    regularPreviewRegions.every(
      ({ previewAriaHidden }) => previewAriaHidden === "true",
    ),
  ).toBe(true);
  expect(
    regularPreviewRegions.every(
      ({ previewSource, fallbackCount }) =>
        previewSource === null && fallbackCount === 1,
    ),
  ).toBe(true);
  expect(
    regularPreviewRegions.every(
      ({ placeholderSvgCount }) => placeholderSvgCount === 1,
    ),
  ).toBe(true);
  expect(
    regularPreviewRegions.every(
      ({ previewFrame }) =>
        previewFrame?.width === 80 &&
        previewFrame.height === 80 &&
        previewFrame.iconWidth === 32 &&
        previewFrame.iconHeight === 32 &&
        previewFrame.useWidth === 32 &&
        previewFrame.useHeight === 32 &&
        previewFrame.iconHref === "#icon-folder" &&
        previewFrame.symbolViewBox === "0 0 16 16" &&
        previewFrame.symbolStroke.includes("rgb"),
    ),
  ).toBe(
    true,
    JSON.stringify(
      regularPreviewRegions.map(({ previewFrame }) => previewFrame),
    ),
  );
  expect(
    previewRegions
      .filter(({ isDraft }) => isDraft)
      .every(({ previewCount }) => previewCount === 0),
  ).toBe(true);
  const recentFileTitlesWithAurora = await recentFileTitles(grid);
  expect(
    recentFileTitlesWithAurora.every((titles, index) => {
      const baselineTitles = recentFileTitlesBaseline[index] ?? [];
      return (
        titles.length <= baselineTitles.length &&
        (baselineTitles.length === 0 || titles.length > 0) &&
        titles.every(
          (title, titleIndex) => title === baselineTitles[titleIndex],
        )
      );
    }),
  ).toBe(true);
  const projectIconFixtureAvailable = regularPreviewRegions.some(
    ({ previewFrame }) => previewFrame?.iconHref === "#icon-folder",
  );
  expect(projectIconFixtureAvailable).toBe(true);
  expect(
    recentFilesRequests.length - recentFilesRequestsBeforeAuroraReload,
  ).toBe(1);
  expect(await presentationForLightTheme(grid)).toEqual(lightThemeBaseline);
  expect(await accessibleProjectRows(grid)).toEqual(accessibleRowsBaseline);
  const auroraGridImages = await fileImageVisibility(grid);
  expect(auroraGridImages.length).toBeGreaterThan(0);
  expect(
    auroraGridImages.every(
      (image) =>
        image.visibility !== "hidden" &&
        image.display !== "none" &&
        image.source,
    ),
  ).toBe(true);
  expect(
    auroraGridImages.some((image) => image.width > 0 && image.height > 0),
  ).toBe(true);
  await selectFileLayout(page, "list");
  const auroraListPresentation = await fileListPresentation(grid);
  expect(auroraListPresentation.listRows).toBeGreaterThan(0);
  expect(auroraListPresentation.files.length).toBeGreaterThan(0);
  expect(
    auroraListPresentation.files.every(
      (file) =>
        file.visibility !== "hidden" &&
        file.display !== "none" &&
        file.width > 0 &&
        file.height > 0 &&
        file.name,
    ),
  ).toBe(true);
  await selectFileLayout(page, "grid");
  const auroraPreviewSources = await grid
    .locator('li[class*="project-thumbnail"] img')
    .evaluateAll((images) =>
      [...new Set(images.map((image) => image.getAttribute("src")))].sort(),
    );
  let auroraPreviewPixelHashes = {};
  const sharedPreviewSources = baselinePreviewSources.filter((source) =>
    auroraPreviewSources.includes(source),
  );
  if (sharedPreviewSources.length) {
    auroraPreviewPixelHashes = await previewPixelHashes(
      page,
      sharedPreviewSources,
    );
    expect(
      Object.fromEntries(
        sharedPreviewSources.map((source) => [
          source,
          baselinePreviewPixelHashes[source],
        ]),
      ),
    ).toEqual(auroraPreviewPixelHashes);
  }

  const sizes = [
    { width: 1600, height: 1000, columns: 3 },
    { width: 1280, height: 800, columns: 3 },
    { width: 1186, height: 800, columns: 3 },
    { width: 1180, height: 800, columns: 2 },
    { width: 960, height: 720, columns: 2 },
    { width: 720, height: 900, columns: 1 },
    { width: 390, height: 844, columns: 1 },
  ];
  const measurements = [];

  for (const size of sizes) {
    await page.setViewportSize({ width: size.width, height: size.height });
    await expect(grid).toBeVisible();

    const measurement = await grid.evaluate((element) => {
      const style = getComputedStyle(element);
      const containerRect = element.getBoundingClientRect();
      const cards = [...element.querySelectorAll(":scope > article")];
      const cardBounds = cards.map((card) => {
        const rect = card.getBoundingClientRect();
        const projectPreview = card.querySelector(
          '[data-testid="project-preview"]',
        );
        const projectPreviewRect = projectPreview?.getBoundingClientRect();
        const identityIcon = card.querySelector(
          '[data-testid="project-identity-icon"] svg',
        );
        const identityIconRect = identityIcon?.getBoundingClientRect();
        const identityUse = identityIcon?.querySelector("use");
        const heading = card.querySelector("h2");
        const headingStyle = heading ? getComputedStyle(heading) : null;
        const info = card.querySelector('[class*="project-name-wrapper"]');
        const infoRect = info?.getBoundingClientRect();
        const actions = card.querySelector('[class*="project-actions"]');
        const actionRect = actions.getBoundingClientRect();
        const buttonBounds = [...actions.querySelectorAll("button")].map(
          (button) => {
            const buttonRect = button.getBoundingClientRect();
            const buttonIcon = button.querySelector("svg");
            const buttonIconRect = buttonIcon?.getBoundingClientRect();
            return {
              bottom: Math.round(buttonRect.bottom),
              centerOffset: buttonIconRect
                ? Math.round(
                    Math.max(
                      Math.abs(
                        (buttonRect.left + buttonRect.right) / 2 -
                          (buttonIconRect.left + buttonIconRect.right) / 2,
                      ),
                      Math.abs(
                        (buttonRect.top + buttonRect.bottom) / 2 -
                          (buttonIconRect.top + buttonIconRect.bottom) / 2,
                      ),
                    ) * 100,
                  ) / 100
                : null,
              height: Math.round(buttonRect.height),
              left: Math.round(buttonRect.left),
              right: Math.round(buttonRect.right),
              top: Math.round(buttonRect.top),
              width: Math.round(buttonRect.width),
            };
          },
        );
        const metadata = card.querySelector(
          '[class*="info-wrapper"] > div > span',
        );
        const previews = [
          ...card.querySelectorAll('li[class*="project-thumbnail"]'),
        ]
          .map((preview) => {
            const canvas = preview.querySelector(
              '[class*="grid-item-thumbnail"]',
            );
            const bounds = canvas?.getBoundingClientRect();
            return bounds
              ? {
                  height: Math.round(bounds.height),
                  width: Math.round(bounds.width),
                }
              : null;
          })
          .filter(Boolean);
        return {
          heading: heading?.innerText ?? null,
          headingTitle: heading?.title ?? null,
          headingSize: heading ? getComputedStyle(heading).fontSize : null,
          headingClientWidth: heading?.clientWidth ?? 0,
          headingScrollWidth: heading?.scrollWidth ?? 0,
          headingTextOverflow: headingStyle?.textOverflow ?? null,
          headingWhiteSpace: headingStyle?.whiteSpace ?? null,
          height: Math.round(rect.height),
          left: Math.round(rect.left),
          metadataSize: metadata ? getComputedStyle(metadata).fontSize : null,
          previews,
          identityIconBounds: identityIconRect
            ? {
                height: Math.round(identityIconRect.height),
                left: Math.round(identityIconRect.left),
                top: Math.round(identityIconRect.top),
                width: Math.round(identityIconRect.width),
              }
            : null,
          identityIconCenterDifference:
            projectPreviewRect && identityIconRect
              ? Math.round(
                  Math.max(
                    Math.abs(
                      (projectPreviewRect.left + projectPreviewRect.right) / 2 -
                        (identityIconRect.left + identityIconRect.right) / 2,
                    ),
                    Math.abs(
                      (projectPreviewRect.top + projectPreviewRect.bottom) / 2 -
                        (identityIconRect.top + identityIconRect.bottom) / 2,
                    ),
                  ) * 100,
                ) / 100
              : null,
          identityUseBounds: identityUse?.getBoundingClientRect
            ? (() => {
                const useRect = identityUse.getBoundingClientRect();
                return {
                  height: Math.round(useRect.height),
                  width: Math.round(useRect.width),
                };
              })()
            : null,
          identityInfoCenterDifference:
            projectPreviewRect && infoRect
              ? Math.round(
                  Math.abs(
                    (projectPreviewRect.top + projectPreviewRect.bottom) / 2 -
                      (infoRect.top + infoRect.bottom) / 2,
                  ) * 100,
                ) / 100
              : null,
          projectPreviewBounds: projectPreviewRect
            ? {
                bottom: Math.round(projectPreviewRect.bottom),
                height: Math.round(projectPreviewRect.height),
                left: Math.round(projectPreviewRect.left),
                right: Math.round(projectPreviewRect.right),
                top: Math.round(projectPreviewRect.top),
                width: Math.round(projectPreviewRect.width),
              }
            : null,
          right: Math.round(rect.right),
          top: Math.round(rect.top),
          bottom: Math.round(rect.bottom),
          actionBounds: {
            bottom: Math.round(actionRect.bottom),
            left: Math.round(actionRect.left),
            right: Math.round(actionRect.right),
            top: Math.round(actionRect.top),
          },
          buttonBounds,
          scrollWidth: card.scrollWidth,
          clientWidth: card.clientWidth,
          width: Math.round(rect.width),
        };
      });
      const contentWidth =
        element.clientWidth -
        parseFloat(style.paddingInlineStart) -
        parseFloat(style.paddingInlineEnd);

      return {
        cardBounds,
        columns: new Set(cardBounds.map((card) => card.left)).size,
        contentWidth: Math.round(contentWidth),
        display: style.display,
        gap: style.gap,
        gridLeft: Math.round(containerRect.left),
        gridRight: Math.round(containerRect.right),
        trackWidths: style.gridTemplateColumns
          .trim()
          .split(/\s+/)
          .map((width) => parseFloat(width)),
        gridTemplateColumns: style.gridTemplateColumns,
        width: Math.round(element.getBoundingClientRect().width),
      };
    });

    measurements.push({ ...measurement, viewport: size.width });
    expect(measurement.display).toBe("grid");
    expect(measurement.columns).toBe(size.columns);
    expect(measurement.trackWidths).toHaveLength(size.columns);
    expect(measurement.gap).toBe("24px");
    expect(measurement.cardBounds.length).toBeGreaterThan(0);
    expect(
      measurement.cardBounds.every((card) =>
        card.projectPreviewBounds
          ? card.projectPreviewBounds.height > 0 &&
            card.projectPreviewBounds.left >= card.left &&
            card.projectPreviewBounds.right <= card.right &&
            card.projectPreviewBounds.top >= card.top &&
            card.projectPreviewBounds.bottom <= card.bottom &&
            card.projectPreviewBounds.width ===
              (size.width === 390 ? 48 : 80) &&
            card.identityIconBounds?.width === 32 &&
            card.identityIconBounds?.height === 32 &&
            card.identityUseBounds?.width > 0 &&
            card.identityUseBounds?.width <= 32 &&
            card.identityUseBounds?.height > 0 &&
            card.identityUseBounds?.height <= 32 &&
            card.identityIconCenterDifference <= 1
          : true,
      ),
    ).toBe(true);
    if (size.width !== 390) {
      expect(
        measurement.cardBounds.every(
          (card) => card.identityInfoCenterDifference <= 1,
        ),
      ).toBe(true);
    }
    expect(
      measurement.cardBounds.every(
        (card) =>
          card.left >= measurement.gridLeft &&
          card.right <= measurement.gridRight,
      ),
    ).toBe(true);
    expect(
      Math.abs(
        measurement.trackWidths.reduce((sum, width) => sum + width, 0) +
          parseFloat(measurement.gap) * (size.columns - 1) -
          measurement.contentWidth,
      ),
    ).toBeLessThanOrEqual(1);
    if (size.columns === 2) {
      expect(measurement.cardBounds.every((card) => card.width >= 280)).toBe(
        true,
      );
    }
    if (size.width === 1600) {
      expect(
        new Set(measurement.cardBounds.map((card) => card.height)).size,
      ).toBeGreaterThan(1);
    }
    if (size.width >= 720) {
      expect(
        measurement.cardBounds.every(
          (card) =>
            card.actionBounds.left >= card.left &&
            card.actionBounds.right <= card.right &&
            card.actionBounds.top >= card.top &&
            card.actionBounds.bottom <= card.bottom &&
            card.scrollWidth <= card.clientWidth,
        ),
      ).toBe(true);
      expect(
        measurement.cardBounds.every(
          (card) =>
            !card.projectPreviewBounds ||
            (card.buttonBounds.length === 3 &&
              card.buttonBounds.every(
                (button) =>
                  button.width > 0 &&
                  button.height > 0 &&
                  button.centerOffset !== null &&
                  button.centerOffset <= 1 &&
                  button.left >= card.left &&
                  button.right <= card.right &&
                  button.top >= card.top &&
                  button.bottom <= card.bottom,
              ) &&
              new Set(
                card.buttonBounds.map(
                  (button) => `${button.width}x${button.height}`,
                ),
              ).size === 1),
        ),
      ).toBe(true);
      expect(measurement.cardBounds.every((card) => card.height > 0)).toBe(
        true,
      );
    }
    for (let index = 0; index < measurement.cardBounds.length; index += 1) {
      for (
        let otherIndex = index + 1;
        otherIndex < measurement.cardBounds.length;
        otherIndex += 1
      ) {
        const first = measurement.cardBounds[index];
        const second = measurement.cardBounds[otherIndex];
        const overlaps =
          first.left < second.right &&
          first.right > second.left &&
          first.top < second.bottom &&
          first.bottom > second.top;
        expect(overlaps).toBe(false);
      }
    }

    const screenshotPath = join(
      projectCardEvidenceDirectory,
      `projects-${size.width}x${size.height}-aurora-on.png`,
    );
    await page.screenshot({ path: screenshotPath, fullPage: false });
    await chmod(screenshotPath, 0o600);
  }

  await page.setViewportSize({ width: 1600, height: 1000 });
  const previewMetrics = await grid
    .locator('li[class*="project-thumbnail"]')
    .evaluateAll((previews) =>
      previews
        .map((preview) => {
          const canvas = preview.querySelector(
            '[class*="grid-item-thumbnail"]',
          );
          if (!canvas) return null;
          const rect = canvas.getBoundingClientRect();
          return {
            height: Math.round(rect.height),
            source: canvas.querySelector("img")?.getAttribute("src") ?? null,
            width: Math.round(rect.width),
          };
        })
        .filter(
          (preview) => preview && preview.width > 0 && preview.height > 0,
        ),
    );
  const fileThumbnailFixtureAvailable = previewMetrics.length > 0;
  expect(fileThumbnailFixtureAvailable).toBe(true);
  for (const preview of previewMetrics) {
    expect(preview.width / preview.height).toBeCloseTo(1.5, 1);
  }

  const cards = grid.getByRole("article");
  await page.setViewportSize({ width: 720, height: 900 });
  const longNameProject = longNameFixture(page);
  const longNameHeading = longNameProject.getByRole("heading", { level: 2 });
  await expect(longNameHeading).toBeVisible();
  const longProjectName = (await longNameHeading.innerText()).trim();
  await expect(longNameHeading).toHaveAttribute("title", longProjectName);
  const longNameBounds = await longNameProject.evaluate((article) => {
    const card = article.getBoundingClientRect();
    const heading = article.querySelector("h2").getBoundingClientRect();
    const actions = article
      .querySelector('[class*="project-actions"]')
      .getBoundingClientRect();
    const style = getComputedStyle(article.querySelector("h2"));
    const headingElement = article.querySelector("h2");
    return {
      actionsRight: actions.right,
      cardRight: card.right,
      headingRight: heading.right,
      headingClientWidth: headingElement.clientWidth,
      headingScrollWidth: headingElement.scrollWidth,
      headingTextOverflow: style.textOverflow,
      headingWhiteSpace: style.whiteSpace,
    };
  });
  expect(longNameBounds.headingRight).toBeLessThanOrEqual(
    longNameBounds.cardRight,
  );
  expect(longNameBounds.actionsRight).toBeLessThanOrEqual(
    longNameBounds.cardRight,
  );
  expect(longNameBounds.headingTextOverflow).toBe("ellipsis");
  expect(longNameBounds.headingWhiteSpace).toBe("nowrap");
  expect(longNameBounds.headingScrollWidth).toBeGreaterThan(
    longNameBounds.headingClientWidth,
  );

  const projectCard = cards.filter({ hasNotText: "Drafts" }).first();
  const heading = projectCard.getByRole("heading", { level: 2 });
  await expect(heading).toBeVisible();
  const headingText = (await heading.innerText()).trim();
  await expect(heading).toHaveAttribute("title", headingText);
  expect(
    await heading.evaluate((element) => getComputedStyle(element).fontSize),
  ).toBe("20px");
  const metadata = projectCard.locator('[class*="info-wrapper"] > div > span');
  expect(
    await metadata
      .first()
      .evaluate((element) => getComputedStyle(element).fontSize),
  ).toBe("12px");
  const actionGroup = projectCard.locator('[class*="project-actions"]');
  await expect(actionGroup).toBeVisible();
  expect(
    await actionGroup.evaluate((element) => getComputedStyle(element).opacity),
  ).toBe("1");
  await expect(projectCard.getByTestId("project-options")).toBeVisible();
  const actionButtons = actionGroup.getByRole("button");
  expect(await actionButtons.count()).toBe(3);
  await expect(
    actionGroup.getByRole("button", { name: "Pin/Unpin" }),
  ).toBeVisible();
  await expect(
    actionGroup.getByRole("button", { name: "New File" }),
  ).toBeVisible();
  await expect(
    actionGroup.getByRole("button", { name: "Options" }),
  ).toBeVisible();
  const pinButton = actionGroup.getByRole("button", { name: "Pin/Unpin" });
  const originalPinnedState = await pinButton.getAttribute("aria-pressed");
  await pinButton.click();
  await expect(pinButton).toHaveAttribute(
    "aria-pressed",
    originalPinnedState === "true" ? "false" : "true",
  );
  await pinButton.click();
  await expect(pinButton).toHaveAttribute("aria-pressed", originalPinnedState);

  const projectOptions = actionGroup.getByRole("button", { name: "Options" });
  await projectOptions.press("Enter");
  await expect(page.getByRole("menu").last()).toBeVisible();
  await page.keyboard.press("Escape");
  await expect(page.getByRole("menu")).toHaveCount(0);

  const contextHeading = projectCard.getByRole("heading", { level: 2 });
  await contextHeading.click({ button: "right" });
  await expect(page.getByRole("menu").last()).toBeVisible();
  await page.keyboard.press("Escape");
  await expect(page.getByRole("menu")).toHaveCount(0);

  const currentTeamId = new URL(page.url()).searchParams.get("team-id");
  expect(currentTeamId).toBeTruthy();
  await contextHeading.click();
  await expect(page.getByTestId("project-title")).toHaveText(headingText);
  await page.goto(`/?screen=dashboard-recent&team-id=${currentTeamId}`, {
    waitUntil: "domcontentloaded",
  });
  await expect(projectArticle(page, headingText)).toHaveCount(1);

  const recentTab = page.getByTestId("recent-tab");
  const deletedTab = page.getByTestId("deleted-tab");
  await expect(recentTab).toContainText("Recent");
  await expect(recentTab).toHaveClass(/selected/);
  const navStyle = async (tab) =>
    tab.evaluate((element) => {
      const body = document.body;
      const originalClasses = body.className;
      const appearance = document.querySelector(
        '[data-logos-appearance="aurora"]',
      );
      const originalAppearance = appearance?.getAttribute(
        "data-logos-appearance",
      );
      const read = () => {
        const style = getComputedStyle(element);
        return {
          color: style.color,
          background: style.backgroundColor,
          border: style.borderColor,
          outline: style.outline,
          height: Math.round(element.getBoundingClientRect().height),
        };
      };
      const aurora = read();
      appearance?.removeAttribute("data-logos-appearance");
      const auroraOff = read();
      body.classList.remove("default");
      body.classList.add("light");
      const light = read();
      body.className = originalClasses;
      if (appearance && originalAppearance !== null) {
        appearance.setAttribute("data-logos-appearance", originalAppearance);
      }
      return { aurora, auroraOff, light };
    });
  const recentNavStyles = await navStyle(recentTab);
  const recentNavScreenshot = join(
    projectCardEvidenceDirectory,
    "recent-nav.png",
  );
  await page.screenshot({ path: recentNavScreenshot, fullPage: false });
  await chmod(recentNavScreenshot, 0o600);
  await deletedTab.click();
  await expect(page).toHaveURL(/screen=dashboard-deleted/);
  await expect(deletedTab).toHaveClass(/selected/);
  const deletedNavStyles = await navStyle(deletedTab);
  const deletedNavScreenshot = join(
    projectCardEvidenceDirectory,
    "deleted-nav.png",
  );
  await page.screenshot({ path: deletedNavScreenshot, fullPage: false });
  await chmod(deletedNavScreenshot, 0o600);
  await recentTab.click();
  await expect(page).toHaveURL(/screen=dashboard-recent/);

  await page.setViewportSize({ width: 1600, height: 1000 });
  const projectCountBeforeCreate = await cards.count();
  await page.getByTestId("new-project-button").click();
  await expect(cards).toHaveCount(projectCountBeforeCreate + 1);
  const newProjectRow = cards.filter({ has: page.getByRole("textbox") }).last();
  const targetName = `D1C-Drop-Target-${Date.now()}`;
  const projectNameInput = newProjectRow.getByRole("textbox");
  await projectNameInput.fill(targetName);
  await projectNameInput.press("Enter");
  const targetProject = projectArticle(page, targetName);
  await expect(targetProject).toHaveCount(1);

  await targetProject.getByRole("button", { name: /New File/ }).click();
  await page.waitForURL(
    (url) => url.searchParams.get("screen") === "workspace",
    { timeout: 30000 },
  );
  const teamId = new URL(page.url()).searchParams.get("team-id");
  expect(teamId).toBeTruthy();
  await page.goto(`/?screen=dashboard-recent&team-id=${teamId}`, {
    waitUntil: "domcontentloaded",
  });
  await expect(projectArticle(page, targetName)).toHaveCount(1);
  const sourceProject = projectArticle(page, targetName);
  const sourceFile = sourceProject.getByRole("button", {
    name: /^New File \d+$/,
  });
  await expect(sourceFile).toBeVisible();
  const sourceFileName = await sourceFile.getAttribute("aria-label");
  const destinationProject = longNameFixture(page);
  const destinationName = (
    await destinationProject.getByRole("heading", { level: 2 }).innerText()
  ).trim();
  const destination = destinationProject.getByTestId(
    "project-files-drop-target",
  );
  await expect(destination).toBeVisible();
  await sourceFile.scrollIntoViewIfNeeded();
  await destination.scrollIntoViewIfNeeded();
  await expect(sourceFile).toBeVisible();
  await expect(destination).toBeVisible();
  // Playwright scrolls the drop target into view after the mouse button goes
  // down. That in-flight scroll cancels the native drag when the target sits
  // below the fold, so bring both endpoints into view first and aim inside the
  // visible part of the grid.
  const destinationBox = await destination.boundingBox();
  expect(destinationBox).not.toBeNull();
  const viewportHeight = page.viewportSize().height;
  const dropY = Math.max(
    6,
    Math.min(destinationBox.height / 2, viewportHeight - destinationBox.y - 6),
  );
  await sourceFile.dragTo(destination, {
    targetPosition: { x: destinationBox.width / 2, y: dropY },
  });
  // A successful move reorders the recent list, so re-resolve the destination
  // by its heading instead of trusting DOM order after the drop.
  const destinationAfterDrop = page
    .getByRole("article")
    .filter({
      has: page.getByRole("heading", { name: destinationName, exact: true }),
    })
    .first();
  await expect(
    destinationAfterDrop.getByRole("button", {
      name: sourceFileName,
      exact: true,
    }),
  ).toBeVisible({ timeout: 30000 });
  await expect(
    sourceProject.getByRole("button", {
      name: sourceFileName,
      exact: true,
    }),
  ).toHaveCount(0);

  const showAllButton = page.getByRole("button", { name: /Show all files/i });
  const showAllAvailable = (await showAllButton.count()) > 0;
  if (showAllAvailable) {
    const showAllProject = showAllButton
      .first()
      .locator("xpath=ancestor::article");
    const showAllProjectName = await showAllProject
      .getByRole("heading", { level: 2 })
      .innerText();
    await showAllButton.first().click();
    await expect(page.getByTestId("project-title")).toHaveText(
      showAllProjectName,
    );
  }

  await page.goto(`/?screen=dashboard-recent&team-id=${teamId}`, {
    waitUntil: "domcontentloaded",
  });
  await page.getByTestId("dashboard-header").waitFor({ timeout: 30000 });
  if (!gridWasSelected) {
    const listLayoutOption = page.getByTestId("dashboard-files-layout-list");
    if (!(await listLayoutOption.locator("input").isChecked())) {
      await listLayoutOption.click();
    }
    await expect(listLayoutOption.locator("input")).toBeChecked();
  }
  const originalLayoutOption = page.getByTestId(
    gridWasSelected
      ? "dashboard-files-layout-grid"
      : "dashboard-files-layout-list",
  );
  await expect(originalLayoutOption.locator("input")).toBeChecked();

  expect(pageErrors).toEqual([]);
  expect(consoleErrors).toEqual([]);
  const resultPath = join(projectCardEvidenceDirectory, "geometry.json");
  await writeFile(
    resultPath,
    JSON.stringify(
      {
        measurements,
        previewRegions,
        navigation: { recentNavStyles, deletedNavStyles },
        previewMetrics,
        projectIconFixtureAvailable,
        fileThumbnailFixtureAvailable,
        fileImages: {
          auroraGrid: auroraGridImages,
          auroraList: auroraListPresentation,
        },
        baselinePreviewPixelHashes,
        auroraPreviewPixelHashes,
        lightThemeBaseline,
        accessibleRowsBaseline,
        longProjectName,
        sourceFileName,
        fileMoveVerified: true,
        showAllAvailable,
        gridPreferencePreserved: true,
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
