import { test, expect } from "@playwright/test";
import { readFile } from "node:fs/promises";
import DashboardPage from "../pages/DashboardPage";

async function openLibraries(page, fixture, aurora = true, viewer = false) {
  await DashboardPage.init(page);
  await page.unroute("**/js/config.js*");
  if (viewer) {
    await page.unroute("**/api/main/methods/get-teams");
    await DashboardPage.mockRPC(
      page,
      "get-teams",
      "logged-in-user/get-teams-role-viewer.json",
    );
  }
  await DashboardPage.mockConfigFlags(page, [
    "disable-onboarding",
    ...(aurora ? ["enable-logos-aurora-preview"] : []),
  ]);
  await page.route(
    "**/api/main/methods/get-team-shared-files?team-id=**",
    (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/transit+json",
        ...(typeof fixture === "string"
          ? { path: `playwright/data/${fixture}` }
          : { body: JSON.stringify(fixture) }),
      }),
  );
  await page.route("**/api/main/methods/get-all-projects", (route) =>
    route.fulfill({
      status: 200,
      contentType: "application/transit+json",
      path: "playwright/data/dashboard/get-all-projects.json",
    }),
  );
  await page.goto(
    `/?screen=dashboard-libraries&team-id=${DashboardPage.anyTeamId}`,
  );
  await expect(page.getByRole("heading", { name: "Libraries" })).toBeVisible();
}

test("Aurora Library cards fit the responsive viewports and expose evidence", async ({
  page,
}, testInfo) => {
  await openLibraries(page, "dashboard/get-team-shared-files-10142.json");

  const card = page.locator('li[class*="library-item"]').first();
  await expect(card).toBeVisible();
  await expect(card.locator('[class*="library-asset-section"]')).toHaveCount(1);
  await expect(card.locator('[class*="library-color-name"]')).toContainText(
    "#0087ff",
  );
  await expect(
    card.locator('[class*="project-thumbnail-actions"] button'),
  ).toBeVisible();
  await expect(card.locator('[class*="grid-item-button"]')).toHaveAttribute(
    "draggable",
    "true",
  );
  const measurements = [];
  for (const width of [1600, 1280, 960, 720, 390]) {
    await page.setViewportSize({ width, height: 1000 });
    await page.waitForTimeout(100);

    const current = await card.evaluate((element) => {
      const bounds = (node) => {
        const rect = node.getBoundingClientRect();
        return {
          x: Math.round(rect.x),
          y: Math.round(rect.y),
          width: Math.round(rect.width),
          height: Math.round(rect.height),
          scrollWidth: node.scrollWidth,
          clientWidth: node.clientWidth,
          scrollHeight: node.scrollHeight,
          clientHeight: node.clientHeight,
        };
      };
      const info = element.querySelector('[class*="grid-item-info"]');
      const title = element.querySelector('[class*="grid-item-title"]');
      const surface = getComputedStyle(element);
      const foreground = getComputedStyle(title).color;
      const background = surface.backgroundColor;
      const luminance = (color) => {
        const channels = color
          .match(/[\d.]+/g)
          .slice(0, 3)
          .map(Number);
        const linear = channels.map((value) => {
          const channel = value / 255;
          return channel <= 0.04045
            ? channel / 12.92
            : ((channel + 0.055) / 1.055) ** 2.4;
        });
        return linear.reduce(
          (sum, value, index) => sum + value * [0.2126, 0.7152, 0.0722][index],
          0,
        );
      };
      const l1 = luminance(foreground);
      const l2 = luminance(background);

      return {
        bodyClass: document.body.className,
        appearance: document
          .querySelector("main")
          ?.getAttribute("data-logos-appearance"),
        card: bounds(element),
        preview: bounds(element.querySelector('[class*="library-thumbnail"]')),
        previewBackground: getComputedStyle(
          element.querySelector('[class*="library-thumbnail"]'),
        ).backgroundColor,
        info: bounds(info),
        colors: { foreground, background },
        typography: {
          fontSize: getComputedStyle(title).fontSize,
          fontWeight: getComputedStyle(title).fontWeight,
          lineHeight: getComputedStyle(title).lineHeight,
          textOverflow: getComputedStyle(title).textOverflow,
        },
        contrast: Number(
          ((Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05)).toFixed(2),
        ),
        viewportOverflow: document.documentElement.scrollWidth > innerWidth,
      };
    });
    expect(current.typography.fontWeight).toBe("600");
    expect(current.typography.textOverflow).toBe("ellipsis");
    measurements.push({ width, aurora: current });
    await page.screenshot({
      path: testInfo.outputPath(`libraries-aurora-${width}.png`),
      fullPage: false,
    });

    await page
      .locator('[data-logos-appearance="aurora"]')
      .evaluate((root) => root.removeAttribute("data-logos-appearance"));
    const offColors = await card.evaluate((element) => ({
      card: getComputedStyle(element).backgroundColor,
      title: getComputedStyle(
        element.querySelector('[class*="grid-item-title"]'),
      ).color,
    }));
    measurements[measurements.length - 1].auroraOff = offColors;
    await page.screenshot({
      path: testInfo.outputPath(`libraries-aurora-off-${width}.png`),
      fullPage: false,
    });
    await page
      .locator("main")
      .evaluate((root) => root.setAttribute("data-logos-appearance", "aurora"));
  }

  await page.setViewportSize({ width: 1600, height: 1000 });
  await card.hover();
  await page.waitForTimeout(160);
  const hoverEvidence = await card.evaluate((element) => ({
    background: getComputedStyle(element).backgroundColor,
    border: getComputedStyle(element).borderColor,
  }));
  expect(hoverEvidence.background).toBe("rgb(46, 50, 92)");
  expect(hoverEvidence.border).toBe("rgb(195, 204, 233)");
  await page.screenshot({
    path: testInfo.outputPath("libraries-hover-1600.png"),
    fullPage: false,
  });
  await page.mouse.move(1, 1);

  await page.setViewportSize({ width: 390, height: 1000 });
  await card.locator('[class*="project-thumbnail-actions"] button').focus();
  await expect(
    card.locator('[class*="project-thumbnail-actions"] button'),
  ).toBeFocused();
  const focusEvidence = await card.evaluate((element) => {
    const button = element.querySelector(
      '[class*="project-thumbnail-actions"] button',
    );
    return {
      outline: getComputedStyle(button).outlineStyle,
      outlineColor: getComputedStyle(button).outlineColor,
      boxShadow: getComputedStyle(button).boxShadow,
      bounds: (() => {
        const rect = button.getBoundingClientRect();
        return {
          width: Math.round(rect.width),
          height: Math.round(rect.height),
        };
      })(),
    };
  });
  console.log(
    "LIBRARIES_VISUAL_MEASUREMENTS",
    JSON.stringify({ measurements, hoverEvidence, focusEvidence }),
  );
  expect(focusEvidence.outlineColor).not.toBe("rgba(0, 0, 0, 0)");
  expect(focusEvidence.bounds).toEqual({ width: 32, height: 32 });
  await page.screenshot({
    path: testInfo.outputPath("libraries-focus-390.png"),
    fullPage: false,
  });

  const bodyDefault = await page
    .locator("body")
    .evaluate((element) => element.classList.contains("default"));
  if (bodyDefault) {
    await card
      .locator('[class*="project-thumbnail-actions"] button')
      .evaluate((element) => element.blur());
    await page.mouse.move(1, 1);
    await page.locator("body").evaluate((element) => {
      element.classList.remove("default");
      element.classList.add("light");
    });
    const lightIsolation = await card.evaluate((element) => ({
      background: getComputedStyle(element).backgroundColor,
      foreground: getComputedStyle(
        element.querySelector('[class*="grid-item-title"]'),
      ).color,
      bodyClass: document.body.className,
    }));
    console.log("LIBRARIES_LIGHT_ISOLATION", JSON.stringify(lightIsolation));
    expect(lightIsolation.background).toBe(measurements.at(-1).auroraOff.card);
    expect(lightIsolation.foreground).not.toBe("rgb(247, 248, 255)");
    await page.screenshot({
      path: testInfo.outputPath("libraries-aurora-theme-fallback-390.png"),
      fullPage: false,
    });
    await page.locator("body").evaluate((element) => {
      element.classList.remove("light");
      element.classList.add("default");
    });
  }

  const dragTypes = await card
    .locator('[class*="grid-item-button"]')
    .evaluate((element) => {
      const dataTransfer = new DataTransfer();
      element.dispatchEvent(
        new DragEvent("dragstart", { bubbles: true, dataTransfer }),
      );
      return [...dataTransfer.types];
    });
  expect(dragTypes).toContain("penpot/files");
  await expect(card.locator('[class*="grid-item-button"]')).toHaveClass(
    /is-selected/,
  );
  await page.waitForTimeout(160);
  const selectionEvidence = await card.evaluate((element) => ({
    background: getComputedStyle(element).backgroundColor,
    border: getComputedStyle(element).borderColor,
    shadow: getComputedStyle(element).boxShadow,
  }));
  console.log("LIBRARIES_SELECTED_STATE", JSON.stringify(selectionEvidence));
  await page.setViewportSize({ width: 1600, height: 1000 });
  await page.screenshot({
    path: testInfo.outputPath("libraries-selected-1600.png"),
    fullPage: false,
  });
});

test("Library summary fixtures cover components, empty content and rename", async ({
  page,
}, testInfo) => {
  const componentFixture = JSON.parse(
    await readFile(
      new URL(
        "../../data/workspace/get-team-shared-files-14214.json",
        import.meta.url,
      ),
      "utf8",
    ),
  );
  componentFixture["~#set"][0]["~:team-id"] = `~u${DashboardPage.anyTeamId}`;
  await openLibraries(page, componentFixture);
  const card = page.locator('li[class*="library-item"]').first();
  await expect(card).toBeVisible();
  await expect(card.locator('[class*="grid-item-thumbnail"]')).toHaveCount(0);
  await expect(card.locator('[class*="library-asset-section"]')).toContainText(
    "Components",
  );
  await expect(card.locator('[class*="library-name-block"]')).toContainText(
    "Rectangle",
  );
  await page.screenshot({
    path: testInfo.outputPath("libraries-component-sample-1600.png"),
    fullPage: false,
  });

  await card.getByRole("button", { name: "Options" }).click();
  await expect(page.getByText("Rename")).toBeVisible();
});

test("empty Library renders its existing empty state", async ({
  page,
}, testInfo) => {
  await openLibraries(page, "dashboard/get-shared-files-empty.json");
  await expect(page.getByText("No libraries yet.")).toBeVisible();
  await page.screenshot({ path: testInfo.outputPath("libraries-empty.png") });
});

test("viewer Library cards keep the existing read-only presentation", async ({
  page,
}, testInfo) => {
  await openLibraries(
    page,
    "dashboard/get-team-shared-files-10142.json",
    true,
    true,
  );
  const card = page.locator('li[class*="library-item"]').first();
  await expect(card).toBeVisible();
  await expect(card.locator('[class*="grid-item-button"]')).toHaveAttribute(
    "draggable",
    "false",
  );
  await page.screenshot({
    path: testInfo.outputPath("libraries-viewer-1600.png"),
    fullPage: false,
  });
});

// Aurora file cards (Drafts / Project Files) must stay usable at every tested
// width. The dashboard shell keeps its fixed navigation column, so at a small
// viewport the content column is narrow; the card must shrink its inner
// content to that width instead of overflowing. This asserts the card frame,
// preview and info box never overflow and the title stays readable (ellipsis
// with a non-zero visible width) at 390, 720, 960, 1280 and 1600.
test("Aurora file cards stay usable across viewport widths", async ({
  page,
}, testInfo) => {
  await DashboardPage.init(page);
  await page.unroute("**/js/config.js*");
  await DashboardPage.mockConfigFlags(page, [
    "disable-onboarding",
    "enable-logos-aurora-preview",
  ]);
  const dashboardPage = new DashboardPage(page);
  await dashboardPage.setupDrafts();
  await dashboardPage.goToDrafts();

  const card = page.locator('li[class*="aurora-file-card"]').first();
  await expect(card).toBeVisible();
  await expect(card.locator('[class*="grid-item-button"]')).toHaveAttribute(
    "draggable",
    "true",
  );

  const measurements = [];
  for (const width of [1600, 1280, 960, 720, 390]) {
    await page.setViewportSize({ width, height: 1000 });
    await page.waitForTimeout(100);

    const geometry = await card.evaluate((element) => {
      const box = (node) => {
        const rect = node.getBoundingClientRect();
        return {
          width: Math.round(rect.width),
          scrollWidth: node.scrollWidth,
          clientWidth: node.clientWidth,
        };
      };
      const thumb = element.querySelector('[class*="grid-item-thumbnail"]');
      const info = element.querySelector('[class*="grid-item-info"]');
      const title = element.querySelector('[class*="grid-item-title"]');
      return {
        card: box(element),
        thumbnail: box(thumb),
        info: box(info),
        titleWidth: Math.round(title.getBoundingClientRect().width),
        titleScrollWidth: title.scrollWidth,
        titleEllipsis: getComputedStyle(title).textOverflow,
        cardOverflow: element.scrollWidth > element.clientWidth + 1,
        thumbnailOverflow: thumb.scrollWidth > thumb.clientWidth + 1,
        infoOverflow: info.scrollWidth > info.clientWidth + 1,
        viewportOverflow: document.documentElement.scrollWidth > innerWidth,
      };
    });

    expect(geometry.titleEllipsis).toBe("ellipsis");
    // The card must never overflow its own box or the viewport.
    expect(geometry.cardOverflow).toBe(false);
    expect(geometry.thumbnailOverflow).toBe(false);
    expect(geometry.infoOverflow).toBe(false);
    expect(geometry.viewportOverflow).toBe(false);
    // The title must keep a usable visible width, not collapse to nothing.
    // When truncated its scroll width exceeds the visible width; when it fits
    // they agree (allow sub-pixel rounding either way).
    expect(geometry.titleWidth).toBeGreaterThan(8);
    expect(geometry.titleScrollWidth).toBeGreaterThanOrEqual(
      geometry.titleWidth - 4,
    );

    measurements.push({ width, ...geometry });
    await page.screenshot({
      path: testInfo.outputPath(`file-cards-aurora-${width}.png`),
      fullPage: false,
    });
  }

  // The file card button must stay keyboard reachable at the narrowest width.
  await page.setViewportSize({ width: 390, height: 1000 });
  const button = card.locator('[class*="grid-item-button"]');
  await button.focus();
  await expect(button).toBeFocused();

  console.log(
    "FILE_CARDS_USABILITY_MEASUREMENTS",
    JSON.stringify(measurements),
  );
});
