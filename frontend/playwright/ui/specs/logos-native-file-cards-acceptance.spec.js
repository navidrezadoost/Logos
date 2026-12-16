import { createHash } from "node:crypto";
import { chmod, mkdir, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { expect, test } from "@playwright/test";
import { evidenceDirectory } from "../../logos-native-test-paths.js";
import { completeOnboardingIfPresent } from "../../helpers/native-onboarding.js";

async function sha256(response) {
  expect(response.ok()).toBe(true);
  return createHash("sha256")
    .update(await response.body())
    .digest("hex");
}

test("authenticated Aurora file cards preserve document behavior", async ({
  page,
}) => {
  test.setTimeout(8 * 60 * 1000);

  const evidencePath = join(
    evidenceDirectory,
    "aurora-r1d1d2c-file-explorer-20261127",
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

  await page.goto("/", { waitUntil: "domcontentloaded" });
  if (page.url().includes("screen=auth-login")) {
    throw new Error("The saved native Logos session has expired.");
  }
  await page.getByTestId("dashboard-header").waitFor({ timeout: 30000 });
  await completeOnboardingIfPresent(page);

  const projectNames = await page
    .getByTestId("project-cards")
    .getByRole("heading", { level: 2 })
    .allTextContents();
  const projectName = projectNames
    .map((name) => name.trim())
    .find((name) => name && name !== "Drafts");
  expect(
    projectName,
    "A regular project is needed for file-card acceptance",
  ).toBeTruthy();
  await page.getByRole("heading", { name: projectName, exact: true }).click();
  await expect(page.getByTestId("project-title")).toHaveText(projectName);
  await page
    .getByTestId("dashboard-files-layout-grid")
    .getByRole("button")
    .click();

  const gridRows = page.locator(
    'ul[class*="grid-row"]:not([class*="list-view"])',
  );
  const fileCards = gridRows.locator(
    'li[class*="project-thumbnail"]:not([class*="library-item"])',
  );
  const existingFileNames = await fileCards
    .getByRole("heading")
    .allTextContents();
  await page.getByTestId("new-file").click();
  await page.waitForURL(
    (url) => url.searchParams.get("screen") === "workspace",
    {
      timeout: 30000,
    },
  );
  await expect(
    page.getByRole("toolbar", { name: "Drawing tools" }),
  ).toBeVisible();
  await page.goBack();
  await expect(page.getByTestId("project-title")).toHaveText(projectName);

  await expect(fileCards.first()).toBeVisible();
  const currentFileNames = await fileCards
    .getByRole("heading")
    .allTextContents();
  const previousCounts = new Map();
  for (const name of existingFileNames) {
    previousCounts.set(name, (previousCounts.get(name) ?? 0) + 1);
  }
  const seenCounts = new Map();
  const testFileName = currentFileNames.find((name) => {
    const seen = (seenCounts.get(name) ?? 0) + 1;
    seenCounts.set(name, seen);
    return seen > (previousCounts.get(name) ?? 0);
  });
  expect(
    testFileName,
    "The new workspace file should appear in its project",
  ).toBeTruthy();
  const firstName = `D1D1-file-card-${Date.now()}`;
  const firstCard = fileCards
    .filter({
      has: page.getByRole("heading", { name: testFileName, exact: true }),
    })
    .last();
  await expect(firstCard).toBeVisible();

  const thumbnail = firstCard.locator('[class*="grid-item-thumbnail"] img');
  await expect(thumbnail).toBeVisible({ timeout: 60000 });
  const thumbnailSource = await thumbnail.getAttribute("src");
  expect(thumbnailSource).toBeTruthy();
  const thumbnailHashBefore = await sha256(
    await page.request.get(thumbnailSource),
  );

  const auroraOffScreenshot = join(evidencePath, "file-cards-aurora-off.png");
  await page.screenshot({ path: auroraOffScreenshot, fullPage: false });
  await chmod(auroraOffScreenshot, 0o600);
  const auroraOffLayoutToggleStyle = await page
    .getByTestId("dashboard-files-layout-grid")
    .getByRole("button")
    .evaluate((button) => {
      const style = getComputedStyle(button);
      return {
        background: style.backgroundColor,
        color: style.color,
        hoverBackground: style
          .getPropertyValue("--button-hover-bg-color")
          .trim(),
      };
    });
  expect(
    await fileCards.evaluateAll((cards) =>
      cards.every((card) => !card.className.includes("aurora-file-card")),
    ),
  ).toBe(true);

  auroraEnabled = true;
  await page.reload({ waitUntil: "domcontentloaded" });
  await expect(page.locator('[data-logos-appearance="aurora"]')).toHaveCount(1);
  await expect(page.getByTestId("project-title")).toHaveText(projectName);

  const auroraRows = page.locator('ul[class*="aurora-file-grid-row"]');
  const auroraCards = page.locator('li[class*="aurora-file-card"]');
  await expect(auroraRows.first()).toBeVisible();
  await expect(auroraCards.first()).toBeVisible();

  const firstAuroraCard = auroraCards
    .filter({
      has: page.getByRole("heading", { name: testFileName, exact: true }),
    })
    .last();
  await expect(firstAuroraCard).toBeVisible();
  const currentThumbnail = firstAuroraCard.locator(
    '[class*="grid-item-thumbnail"] img',
  );
  await expect(currentThumbnail).toHaveAttribute("src", thumbnailSource);
  await currentThumbnail.evaluate((image) => image.decode());
  const auroraOnLayoutToggleStyle = await page
    .getByTestId("dashboard-files-layout-grid")
    .getByRole("button")
    .evaluate((button) => {
      const style = getComputedStyle(button);
      return {
        background: style.backgroundColor,
        color: style.color,
        hoverBackground: style
          .getPropertyValue("--button-hover-bg-color")
          .trim(),
      };
    });
  const thumbnailHashAfter = await sha256(
    await page.request.get(thumbnailSource),
  );
  expect(thumbnailHashAfter).toBe(thumbnailHashBefore);

  const initialCardStyle = await firstAuroraCard.evaluate((card) => {
    const thumbnailFrame = card.querySelector('[class*="grid-item-thumbnail"]');
    const thumbnailImage = thumbnailFrame.querySelector("img");
    const title = card.querySelector("h3");
    const actions = card.querySelector('[class*="project-thumbnail-actions"]');
    const rect = card.getBoundingClientRect();
    const frameRect = thumbnailFrame.getBoundingClientRect();
    const imageRect = thumbnailImage.getBoundingClientRect();
    const frameStyle = getComputedStyle(thumbnailFrame);
    const borderLeft = Number.parseFloat(frameStyle.borderLeftWidth);
    const borderRight = Number.parseFloat(frameStyle.borderRightWidth);
    const borderTop = Number.parseFloat(frameStyle.borderTopWidth);
    const borderBottom = Number.parseFloat(frameStyle.borderBottomWidth);
    return {
      actionsOpacity: getComputedStyle(actions).opacity,
      background: getComputedStyle(card).backgroundColor,
      border: getComputedStyle(card).border,
      frameAspect: frameRect.width / frameRect.height,
      frameBackground: frameStyle.backgroundColor,
      frameBorderWidth: frameStyle.borderTopWidth,
      frameBorderRadius: frameStyle.borderRadius,
      imageAspect: imageRect.width / imageRect.height,
      height: rect.height,
      imageInsideFrame:
        imageRect.left >= frameRect.left + borderLeft - 1 &&
        imageRect.right <= frameRect.right - borderRight + 1 &&
        imageRect.top >= frameRect.top + borderTop - 1 &&
        imageRect.bottom <= frameRect.bottom - borderBottom + 1,
      titleColor: getComputedStyle(title).color,
      titleFontSize: getComputedStyle(title).fontSize,
      sourceAspect: thumbnailImage.naturalWidth / thumbnailImage.naturalHeight,
      width: rect.width,
    };
  });
  expect(initialCardStyle.actionsOpacity).toBe("1");
  expect(initialCardStyle.width).toBeGreaterThanOrEqual(220);
  expect(initialCardStyle.width).toBeLessThanOrEqual(320);
  expect(initialCardStyle.frameAspect).toBeCloseTo(1.5, 1);
  expect(initialCardStyle.frameBorderWidth).toBe("1px");
  expect(initialCardStyle.frameBorderRadius).not.toBe("0px");
  expect(initialCardStyle.frameBackground).not.toBe("rgba(0, 0, 0, 0)");
  expect(initialCardStyle.imageAspect).toBeCloseTo(
    initialCardStyle.sourceAspect,
    2,
  );
  expect(initialCardStyle.imageInsideFrame).toBe(true);

  const responsiveLayouts = [];
  for (const viewport of [
    { width: 1600, height: 1000 },
    { width: 1280, height: 800 },
    { width: 960, height: 720 },
    { width: 720, height: 900 },
  ]) {
    await page.setViewportSize(viewport);
    const gapToken =
      viewport.width <= 720
        ? "--sp-s"
        : viewport.width <= 960
          ? "--sp-l"
          : "--sp-xxl";
    const measurements = await auroraCards.evaluateAll((cards) =>
      cards
        .filter((card) => card.getBoundingClientRect().width > 0)
        .map((card) => {
          const cardBounds = card.getBoundingClientRect();
          const actions = card.querySelector(
            '[class*="project-thumbnail-actions"]',
          );
          const actionBounds = actions.getBoundingClientRect();
          return {
            actionBottom: actionBounds.bottom,
            actionLeft: actionBounds.left,
            actionRight: actionBounds.right,
            actionTop: actionBounds.top,
            cardBottom: cardBounds.bottom,
            cardLeft: cardBounds.left,
            cardRight: cardBounds.right,
            cardTop: cardBounds.top,
            width: cardBounds.width,
          };
        }),
    );
    const gridMetrics = await auroraRows.first().evaluate((row, token) => {
      const style = getComputedStyle(row);
      const probe = document.createElement("div");
      probe.style.display = "grid";
      document.body.append(probe);
      const resolveGapToken = (name) => {
        probe.style.gap = `var(${name})`;
        return getComputedStyle(probe).columnGap;
      };
      const expectedGap = resolveGapToken(token);
      const resolvedTokens = {
        spL: resolveGapToken("--sp-l"),
        spS: resolveGapToken("--sp-s"),
        spXl: resolveGapToken("--sp-xl"),
        spXxl: resolveGapToken("--sp-xxl"),
      };
      probe.remove();
      return {
        columnGap: style.columnGap,
        columns: style.gridTemplateColumns,
        expectedGap,
        resolvedTokens,
        rowGap: style.rowGap,
      };
    }, gapToken);
    const cardGaps = await auroraRows.evaluateAll((rows) =>
      rows.flatMap((row) => {
        const lines = [
          ...row.querySelectorAll(':scope > li[class*="aurora-file-card"]'),
        ]
          .map((card) => card.getBoundingClientRect())
          .filter((rect) => rect.width > 0)
          .reduce((groups, rect) => {
            const line = Math.round(rect.top);
            groups.set(line, [...(groups.get(line) ?? []), rect]);
            return groups;
          }, new Map());

        return [...lines.values()].flatMap((line) => {
          const ordered = line.sort((left, right) => left.left - right.left);
          return ordered
            .slice(1)
            .map((rect, index) => rect.left - ordered[index].right);
        });
      }),
    );
    expect(measurements.length).toBeGreaterThan(0);
    expect(gridMetrics.columnGap).toBe(gridMetrics.expectedGap);
    expect(gridMetrics.rowGap).toBe(gridMetrics.expectedGap);
    expect(gridMetrics.resolvedTokens).toEqual({
      spL: "16px",
      spS: "8px",
      spXl: "20px",
      spXxl: "24px",
    });
    expect(gridMetrics.columns).not.toBe("none");
    if (viewport.width >= 1280) {
      expect(cardGaps.length).toBeGreaterThan(0);
    }
    expect(
      cardGaps.every(
        (gap) =>
          Math.abs(gap - Number.parseFloat(gridMetrics.expectedGap)) <= 1,
      ),
    ).toBe(true);
    expect(
      measurements.every(
        (card) =>
          card.width >= 220 &&
          card.width <= 320 &&
          card.cardLeft >= 0 &&
          card.cardRight <= viewport.width &&
          card.actionLeft >= card.cardLeft &&
          card.actionRight <= card.cardRight &&
          card.actionTop >= card.cardTop &&
          card.actionBottom <= card.cardBottom,
      ),
    ).toBe(true);
    expect(
      await page.evaluate(() => document.documentElement.scrollWidth),
    ).toBeLessThanOrEqual(viewport.width);
    responsiveLayouts.push({ gridMetrics, viewport, measurements });

    const screenshot = join(
      evidencePath,
      `file-cards-${viewport.width}x${viewport.height}-aurora-on.png`,
    );
    await page.screenshot({ path: screenshot, fullPage: false });
    await chmod(screenshot, 0o600);
  }

  await page.setViewportSize({ width: 390, height: 844 });
  const narrowDiagnostic = await page.evaluate(() => {
    const root = document.querySelector('[data-logos-appearance="aurora"]');
    const content = root.querySelector('[class*="dashboard-container"]');
    const grid = content.querySelector('[class*="dashboard-grid"]');
    const card = grid.querySelector('[class*="aurora-file-card"]');
    const contentRect = content.getBoundingClientRect();
    const gridRect = grid.getBoundingClientRect();
    const cardRect = card.getBoundingClientRect();
    const documentWidth = document.documentElement.scrollWidth;
    return {
      card: {
        left: cardRect.left,
        right: cardRect.right,
        width: cardRect.width,
        withinContent:
          cardRect.left >= contentRect.left &&
          cardRect.right <= contentRect.right,
        withinGrid:
          cardRect.left >= gridRect.left && cardRect.right <= gridRect.right,
      },
      content: {
        clientWidth: content.clientWidth,
        scrollWidth: content.scrollWidth,
        internalOverflow: content.scrollWidth > content.clientWidth,
      },
      document: {
        clientWidth: document.documentElement.clientWidth,
        scrollWidth: documentWidth,
        overflow: documentWidth > innerWidth,
        overflowBy: Math.max(0, documentWidth - innerWidth),
      },
      grid: {
        clientWidth: grid.clientWidth,
        scrollWidth: grid.scrollWidth,
        internalOverflow: grid.scrollWidth > grid.clientWidth,
      },
      viewport: { width: innerWidth, height: innerHeight },
    };
  });
  const narrowScreenshot = join(
    evidencePath,
    "file-cards-390x844-diagnostic.png",
  );
  await page.screenshot({ path: narrowScreenshot, fullPage: false });
  await chmod(narrowScreenshot, 0o600);

  await page.setViewportSize({ width: 1600, height: 1000 });
  const appearanceRoot = page.locator('[data-logos-appearance="aurora"]');
  const lightThemeBaseline = await firstAuroraCard.evaluate((card) => {
    const body = document.body;
    const root = document.querySelector('[data-logos-appearance="aurora"]');
    const layoutButton = document.querySelector(
      '[data-testid="dashboard-files-layout-grid"] [class*="icon-button"]',
    );
    const oldClasses = body.className;
    const oldAppearance = root.getAttribute("data-logos-appearance");
    body.classList.remove("default");
    body.classList.add("light");
    root.removeAttribute("data-logos-appearance");
    const readLayoutStyle = () => {
      const style = getComputedStyle(layoutButton);
      return {
        background: style.backgroundColor,
        border: style.borderColor,
        color: style.color,
      };
    };
    const baseline = {
      background: getComputedStyle(card).backgroundColor,
      border: getComputedStyle(card).border,
      layoutToggle: readLayoutStyle(),
      titleColor: getComputedStyle(card.querySelector("h3")).color,
      width: card.getBoundingClientRect().width,
    };
    root.setAttribute("data-logos-appearance", oldAppearance);
    const withAuroraFlag = {
      background: getComputedStyle(card).backgroundColor,
      border: getComputedStyle(card).border,
      layoutToggle: readLayoutStyle(),
      titleColor: getComputedStyle(card.querySelector("h3")).color,
      width: card.getBoundingClientRect().width,
    };
    body.className = oldClasses;
    return { baseline, withAuroraFlag };
  });
  expect(lightThemeBaseline.withAuroraFlag).toEqual(
    lightThemeBaseline.baseline,
  );

  const listToggle = page.getByTestId("dashboard-files-layout-list");
  await listToggle.getByRole("button").click();
  await expect(page.locator('ul[class*="list-view"]')).toBeVisible();
  await expect(page.locator('li[class*="aurora-file-card"]')).toHaveCount(0);
  const projectFilesListStyle = await page
    .locator('ul[class*="list-view"]')
    .first()
    .evaluate((row) => {
      const item = row.querySelector('[class*="list-item-row"]');
      const rowStyle = getComputedStyle(row);
      const itemStyle = getComputedStyle(item);
      return {
        gap: rowStyle.rowGap,
        itemBackground: itemStyle.backgroundColor,
        itemBorder: itemStyle.borderColor,
        itemMinBlockSize: itemStyle.minBlockSize,
        paddingBlockEnd: rowStyle.paddingBlockEnd,
        paddingBlockStart: rowStyle.paddingBlockStart,
      };
    });
  expect(projectFilesListStyle.gap).toBe("8px");
  expect(projectFilesListStyle.paddingBlockStart).toBe("16px");
  expect(projectFilesListStyle.paddingBlockEnd).toBe("16px");
  expect(projectFilesListStyle.itemMinBlockSize).toBe("48px");
  const listScreenshot = join(
    evidencePath,
    "file-cards-list-mode-regression.png",
  );
  await page.screenshot({ path: listScreenshot, fullPage: false });
  await chmod(listScreenshot, 0o600);
  await page
    .getByTestId("dashboard-files-layout-grid")
    .getByRole("button")
    .click();
  await expect(auroraCards.first()).toBeVisible();

  const layoutButton = page
    .getByTestId("dashboard-files-layout-grid")
    .getByRole("button");
  await expect(layoutButton).toHaveAttribute("aria-pressed", "true");
  await layoutButton.press("Tab");
  await page.keyboard.press("Shift+Tab");
  await expect(layoutButton).toBeFocused();
  const layoutFocusStyle = await layoutButton.evaluate((button) => {
    const style = getComputedStyle(button);
    return {
      borderColor: style.borderColor,
      outlineStyle: style.outlineStyle,
    };
  });
  expect(layoutFocusStyle.outlineStyle).toBe("solid");
  const layoutFocusScreenshot = join(
    evidencePath,
    "file-layout-toggle-focus.png",
  );
  await page.screenshot({ path: layoutFocusScreenshot, fullPage: false });
  await chmod(layoutFocusScreenshot, 0o600);

  const cardForActions = auroraCards
    .filter({
      has: page.getByRole("heading", { name: testFileName, exact: true }),
    })
    .last();
  const fileControl = cardForActions.getByRole("button", {
    name: testFileName,
    exact: true,
  });
  const otherCard = auroraCards
    .filter({
      hasNot: page.getByRole("heading", { name: testFileName, exact: true }),
    })
    .first();
  const otherFileControl = otherCard.locator('[role="button"]');
  await expect(otherFileControl).toBeVisible();
  await cardForActions.hover();
  const hoverVisualState = await cardForActions.evaluate((card) => ({
    background: getComputedStyle(card).backgroundColor,
    borderColor: getComputedStyle(card).borderColor,
    boxShadow: getComputedStyle(card).boxShadow,
  }));
  expect(hoverVisualState.boxShadow).not.toBe("none");
  const hoverScreenshot = join(evidencePath, "file-card-hover.png");
  await page.screenshot({ path: hoverScreenshot, fullPage: false });
  await chmod(hoverScreenshot, 0o600);

  await fileControl.focus();
  const fileFocusStyle = await fileControl.evaluate((control) => {
    const style = getComputedStyle(control);
    return {
      outlineStyle: style.outlineStyle,
      outlineWidth: style.outlineWidth,
    };
  });
  expect(fileFocusStyle.outlineStyle).toBe("solid");
  expect(fileFocusStyle.outlineWidth).toBe("2px");
  await fileControl.press("Shift+ArrowDown");
  await expect(fileControl).toHaveClass(/is-selected/);
  await page.evaluate(() => document.activeElement.blur());
  await expect(fileControl).toHaveClass(/is-selected/);
  await page.mouse.move(0, 0);
  await expect(fileControl).toHaveClass(/is-selected/);
  await page.waitForTimeout(200);
  const singleSelectionVisualState = await Promise.all(
    [fileControl, otherFileControl].map((control) =>
      control.evaluate((element) => {
        const card = element.closest("li");
        const style = getComputedStyle(card);
        return {
          background: style.backgroundColor,
          border: style.borderColor,
          cardShadow: style.boxShadow,
          focused: card.matches(":focus-within"),
          selected: element.className.includes("is-selected"),
        };
      }),
    ),
  );
  const [singleSelected, singleUnselected] = singleSelectionVisualState;
  expect(singleSelected.selected).toBe(true);
  expect(singleUnselected.selected).toBe(false);
  expect(singleSelected.focused).toBe(false);
  expect(singleUnselected.focused).toBe(false);
  expect(singleSelected.cardShadow).toContain("inset");
  expect(singleUnselected.cardShadow).toBe("none");

  await otherFileControl.click({ modifiers: ["Shift"] });
  await expect(otherFileControl).toHaveClass(/is-selected/);
  await expect(fileControl).toHaveClass(/is-selected/);
  await page.evaluate(() => document.activeElement.blur());
  await page.mouse.move(0, 0);
  await page.waitForTimeout(200);
  const multiSelectionVisualState = await Promise.all(
    [fileControl, otherFileControl].map((control) =>
      control.evaluate((element) => {
        const card = element.closest("li");
        const style = getComputedStyle(card);
        return {
          background: style.backgroundColor,
          border: style.borderColor,
          cardShadow: style.boxShadow,
          focused: card.matches(":focus-within"),
          selected: element.className.includes("is-selected"),
        };
      }),
    ),
  );
  expect(multiSelectionVisualState.every((state) => state.selected)).toBe(true);
  expect(multiSelectionVisualState.every((state) => !state.focused)).toBe(true);
  expect(multiSelectionVisualState[0]).toEqual(multiSelectionVisualState[1]);

  await fileControl.press("Enter");
  await page.waitForURL(
    (url) => url.searchParams.get("screen") === "workspace",
    {
      timeout: 30000,
    },
  );
  await expect(
    page.getByRole("toolbar", { name: "Drawing tools" }),
  ).toBeVisible();
  await page.goBack();
  await expect(page.getByTestId("project-title")).toHaveText(projectName);

  // Space is the second activation key for role="button". Both Enter and
  // Space must open the focused file from the keyboard.
  const spaceFileControl = page
    .locator('li[class*="aurora-file-card"]')
    .filter({
      has: page.getByRole("heading", { name: testFileName, exact: true }),
    })
    .last()
    .getByRole("button", { name: testFileName, exact: true });
  await spaceFileControl.focus();
  await spaceFileControl.press("Space");
  await page.waitForURL(
    (url) => url.searchParams.get("screen") === "workspace",
    {
      timeout: 30000,
    },
  );
  await expect(
    page.getByRole("toolbar", { name: "Drawing tools" }),
  ).toBeVisible();
  await page.goBack();
  await expect(page.getByTestId("project-title")).toHaveText(projectName);

  const renamedCard = page
    .locator('li[class*="aurora-file-card"]')
    .filter({
      has: page.getByRole("heading", { name: testFileName, exact: true }),
    })
    .last();
  await renamedCard.getByRole("button", { name: "Options" }).click();
  await page.getByRole("menuitem", { name: "Rename" }).click();
  const renameInput = page
    .locator('li[class*="aurora-file-card"] input')
    .last();
  await renameInput.fill(firstName);
  await renameInput.press("Enter");
  await expect(
    page.getByRole("heading", { name: firstName, exact: true }),
  ).toBeVisible();
  await page
    .getByRole("heading", { name: firstName, exact: true })
    .click({ button: "right" });
  const fileContextMenu = page.getByRole("menu").last();
  await expect(fileContextMenu).toBeVisible();
  await expect(
    fileContextMenu.getByRole("menuitem", { name: "Rename" }),
  ).toBeVisible();
  await page.keyboard.press("Escape");

  await page.getByRole("link", { name: "Projects" }).click();
  const projectCards = page.getByTestId("project-cards");
  await expect(projectCards).toBeVisible();
  await expect(page.locator('li[class*="aurora-file-card"]')).toHaveCount(0);
  const projectPreview = projectCards
    .locator('[data-testid="project-preview"]')
    .first();
  await expect(projectPreview).toBeVisible();
  const projectLayoutToggleIsolation = await page
    .getByTestId("dashboard-files-layout-grid")
    .getByRole("button")
    .evaluate((button) => {
      const root = document.querySelector('[data-logos-appearance="aurora"]');
      const appearance = root.getAttribute("data-logos-appearance");
      const readStyles = () => {
        const style = getComputedStyle(button);
        return {
          activeBackground: style
            .getPropertyValue("--button-active-bg-color")
            .trim(),
          color: style.color,
          focusRing: style
            .getPropertyValue("--button-focus-outer-ring-color")
            .trim(),
          hoverBackground: style
            .getPropertyValue("--button-hover-bg-color")
            .trim(),
        };
      };

      root.removeAttribute("data-logos-appearance");
      const auroraOff = readStyles();
      root.setAttribute("data-logos-appearance", appearance);
      const auroraOn = readStyles();
      return { auroraOff, auroraOn };
    });
  expect(projectLayoutToggleIsolation.auroraOn).toEqual(
    projectLayoutToggleIsolation.auroraOff,
  );
  const projectPreviewBeforeList = await projectPreview.evaluate((preview) => {
    const article = preview.closest("article");
    const style = getComputedStyle(preview);
    const articleStyle = getComputedStyle(article);
    return {
      articleBackground: articleStyle.backgroundColor,
      articleBorder: articleStyle.border,
      articlePadding: articleStyle.padding,
      previewAspect: style.aspectRatio,
      previewBackground: style.backgroundColor,
      previewBorderRadius: style.borderRadius,
    };
  });
  await page
    .getByTestId("dashboard-files-layout-list")
    .getByRole("button")
    .click();
  const projectPreviewListRows = projectCards.locator('ul[class*="list-view"]');
  await expect(projectPreviewListRows.first()).toBeVisible();
  const projectPreviewListStyle =
    (await projectPreviewListRows.count()) > 0
      ? await projectPreviewListRows.first().evaluate((row) => {
          const item = row.querySelector('[class*="list-item-row"]');
          const rowStyle = getComputedStyle(row);
          const itemStyle = item ? getComputedStyle(item) : null;
          return {
            gap: rowStyle.rowGap,
            itemMinBlockSize: itemStyle?.minBlockSize ?? null,
            paddingBlockEnd: rowStyle.paddingBlockEnd,
            paddingBlockStart: rowStyle.paddingBlockStart,
          };
        })
      : null;
  if (projectPreviewListStyle) {
    expect(projectPreviewListStyle.gap).toBe("8px");
    expect(projectPreviewListStyle.paddingBlockStart).toBe("8px");
    expect(projectPreviewListStyle.paddingBlockEnd).toBe("8px");
    expect(projectPreviewListStyle.itemMinBlockSize).toBe("auto");
  }
  const projectPreviewAfterList = await projectPreview.evaluate((preview) => {
    const article = preview.closest("article");
    const style = getComputedStyle(preview);
    const articleStyle = getComputedStyle(article);
    return {
      articleBackground: articleStyle.backgroundColor,
      articleBorder: articleStyle.border,
      articlePadding: articleStyle.padding,
      previewAspect: style.aspectRatio,
      previewBackground: style.backgroundColor,
      previewBorderRadius: style.borderRadius,
    };
  });
  expect(projectPreviewAfterList).toEqual(projectPreviewBeforeList);
  const projectPreviewIsolation = {
    listRows: await projectPreviewListRows.count(),
    listStyle: projectPreviewListStyle,
    previewStyle: projectPreviewAfterList,
  };
  await page
    .getByTestId("dashboard-files-layout-grid")
    .getByRole("button")
    .click();
  await page.getByText("Libraries", { exact: true }).click();
  await expect(
    page
      .getByTestId("dashboard-header")
      .getByRole("heading", { name: "Libraries" }),
  ).toBeVisible();
  await expect(page.locator('li[class*="aurora-file-card"]')).toHaveCount(0);

  const libraryItems = page.locator('li[class*="library-item"]');
  const libraryItemCount = await libraryItems.count();
  const libraryIsolation =
    libraryItemCount > 0
      ? await libraryItems.first().evaluate((item) => {
          const root = document.querySelector(
            '[data-logos-appearance="aurora"]',
          );
          const appearance = root.getAttribute("data-logos-appearance");
          const readStyles = () => {
            const style = getComputedStyle(item);
            const thumbnail = item.querySelector(
              '[class*="library-thumbnail"]',
            );
            const thumbnailStyle = getComputedStyle(thumbnail);
            const action = item.querySelector(
              '[class*="project-thumbnail-actions"] [class*="icon-button"]',
            );
            const actionStyle = action ? getComputedStyle(action) : null;
            return {
              actionColor: actionStyle?.color ?? null,
              actionHoverBackground:
                actionStyle
                  ?.getPropertyValue("--button-hover-bg-color")
                  .trim() ?? null,
              background: style.backgroundColor,
              border: style.border,
              padding: style.padding,
              thumbnailBackground: thumbnailStyle.backgroundColor,
              thumbnailBorder: thumbnailStyle.border,
              thumbnailRadius: thumbnailStyle.borderRadius,
            };
          };

          root.removeAttribute("data-logos-appearance");
          const auroraOff = readStyles();
          root.setAttribute("data-logos-appearance", appearance);
          const auroraOn = readStyles();
          return { auroraOff, auroraOn };
        })
      : {
          noLibraryItems: true,
          fileExplorerScopeMatches: await page
            .locator('[data-logos-appearance="aurora"]')
            .evaluate((root) =>
              root.matches(
                ':has(:is([data-logos-dashboard-page-breadcrumb], [id="dashboard-drafts-title"]))',
              ),
            ),
          libraryActions: await page
            .locator('[data-testid="dashboard-header"] [class*="icon-button"]')
            .count(),
        };
  if (libraryIsolation.noLibraryItems) {
    expect(libraryIsolation.fileExplorerScopeMatches).toBe(false);
    expect(libraryIsolation.libraryActions).toBe(0);
  } else {
    expect(libraryIsolation.auroraOn).toEqual(libraryIsolation.auroraOff);
  }

  const sidebar = page.getByTestId("dashboard-sidebar");
  await sidebar.getByText("Drafts", { exact: true }).click();
  await expect(
    page.getByTestId("dashboard-header").getByRole("heading", { level: 1 }),
  ).toHaveText("Drafts");
  await page
    .getByTestId("dashboard-files-layout-grid")
    .getByRole("button")
    .click();
  let draftCards = page.locator('li[class*="aurora-file-card"]');
  let draftFixtureCreated = false;
  if ((await draftCards.count()) === 0) {
    await page.getByTestId("new-file").click();
    await page.waitForURL(
      (url) => url.searchParams.get("screen") === "workspace",
      { timeout: 30000 },
    );
    await expect(
      page.getByRole("toolbar", { name: "Drawing tools" }),
    ).toBeVisible();
    await page.goBack();
    await expect(
      page.getByTestId("dashboard-header").getByRole("heading", { level: 1 }),
    ).toHaveText("Drafts");
    draftCards = page.locator('li[class*="aurora-file-card"]');
    await expect(draftCards.first()).toBeVisible();
    draftFixtureCreated = true;
  } else {
    await expect(draftCards.first()).toBeVisible();
  }
  const draftsGridStyle = await page
    .locator('ul[class*="aurora-file-grid-row"]')
    .first()
    .evaluate((row) => {
      const selectors = [];
      const collectRules = (rules) => {
        for (const rule of rules) {
          if (rule.selectorText) {
            if (
              rule.selectorText.includes("dashboard-drafts-title") &&
              rule.selectorText.includes("list-view")
            ) {
              selectors.push(rule.selectorText);
            }
          } else if (rule.cssRules) {
            collectRules(rule.cssRules);
          }
        }
      };
      for (const sheet of document.styleSheets) {
        try {
          collectRules(sheet.cssRules);
        } catch {
          // Cross-origin stylesheets are not readable through CSSOM.
        }
      }
      const root = document.querySelector('[data-logos-appearance="aurora"]');
      return {
        columnGap: getComputedStyle(row).columnGap,
        compiledSelectors: selectors,
        draftsRootMatches: root.matches(':has([id="dashboard-drafts-title"])'),
        draftsTitleId: document
          .getElementById("dashboard-drafts-title")
          ?.getAttribute("id"),
        rowGap: getComputedStyle(row).rowGap,
      };
    });
  expect(draftsGridStyle.draftsRootMatches).toBe(true);
  expect(draftsGridStyle.draftsTitleId).toBe("dashboard-drafts-title");
  expect(draftsGridStyle.compiledSelectors.length).toBeGreaterThan(0);
  expect(
    draftsGridStyle.compiledSelectors.every((selector) =>
      selector.includes('[id="dashboard-drafts-title"]'),
    ),
  ).toBe(true);
  expect(draftsGridStyle.columnGap).toBe("24px");
  expect(draftsGridStyle.rowGap).toBe("24px");
  await page
    .getByTestId("dashboard-files-layout-list")
    .getByRole("button")
    .click();
  const draftsListStyle = await page
    .locator('ul[class*="list-view"]')
    .first()
    .evaluate((row) => {
      const item = row.querySelector('[class*="list-item-row"]');
      const rowStyle = getComputedStyle(row);
      const itemStyle = getComputedStyle(item);
      return {
        gap: rowStyle.rowGap,
        itemMinBlockSize: itemStyle.minBlockSize,
        paddingBlockEnd: rowStyle.paddingBlockEnd,
        paddingBlockStart: rowStyle.paddingBlockStart,
      };
    });
  expect(draftsListStyle.gap).toBe("8px");
  expect(draftsListStyle.paddingBlockStart).toBe("16px");
  expect(draftsListStyle.paddingBlockEnd).toBe("16px");
  expect(draftsListStyle.itemMinBlockSize).toBe("48px");
  const draftsListScreenshot = join(evidencePath, "drafts-list-mode.png");
  await page.screenshot({ path: draftsListScreenshot, fullPage: false });
  await chmod(draftsListScreenshot, 0o600);

  await expect(pageErrors).toEqual([]);
  await expect(consoleErrors).toEqual([]);
  const evidenceFile = join(evidencePath, "result.json");
  await writeFile(
    evidenceFile,
    JSON.stringify(
      {
        auroraOffScreenshot,
        auroraOffLayoutToggleStyle,
        auroraOnLayoutToggleStyle,
        consoleErrors,
        draftsGridStyle,
        draftsListScreenshot,
        draftsListStyle,
        draftFixtureCreated,
        initialCardStyle,
        hoverVisualState,
        libraryIsolation,
        layoutFocusScreenshot,
        layoutFocusStyle,
        lightThemeBaseline,
        listScreenshot,
        multiSelectionVisualState,
        narrowDiagnostic,
        narrowScreenshot,
        pageErrors,
        projectFilesListStyle,
        projectLayoutToggleIsolation,
        projectPreviewIsolation,
        responsiveLayouts,
        singleSelectionVisualState,
        hoverScreenshot,
        thumbnail: { source: thumbnailSource, hash: thumbnailHashBefore },
        screenshots: [
          auroraOffScreenshot,
          draftsListScreenshot,
          layoutFocusScreenshot,
          hoverScreenshot,
          narrowScreenshot,
        ],
      },
      null,
      2,
    ),
    { mode: 0o600 },
  );
  await chmod(evidenceFile, 0o600);
  await expect(appearanceRoot).toHaveCount(1);
});
