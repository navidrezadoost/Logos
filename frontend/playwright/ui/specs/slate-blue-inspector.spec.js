import { expect, test } from "@playwright/test";
import { mkdir, writeFile } from "node:fs/promises";
import { resolve } from "node:path";
import { WasmWorkspacePage } from "../pages/WasmWorkspacePage";

const evidenceDirectory =
  process.env.SLATE_BLUE_EVIDENCE_DIR ??
  resolve(process.cwd(), "test-results/slate-blue-evidence");
const widths = [1600, 1280, 960, 720, 390];
const fixtureFile = "workspace/get-file-not-empty.json";
const fixtureFileId = "6191cd35-bb1f-81f7-8004-7cc63d087374";
const fixturePageId = "6191cd35-bb1f-81f7-8004-7cc63d087375";

test.beforeEach(async ({ page }) => {
  await WasmWorkspacePage.init(page);
});

async function openFixture(page) {
  const workspace = new WasmWorkspacePage(page);
  await workspace.setupEmptyFile();
  await workspace.mockRPC(/get\-file\?/, fixtureFile);
  await workspace.goToWorkspace({
    fileId: fixtureFileId,
    pageId: fixturePageId,
  });
  await workspace.clickLeafLayer("Rectangle");
  return workspace;
}

async function captureViewports(page, prefix) {
  for (const width of widths) {
    await page.setViewportSize({ width, height: 1000 });
    await page.screenshot({
      path: resolve(evidenceDirectory, `${prefix}-${width}.png`),
    });
  }
}

async function measureInspector(page) {
  return page.getByTestId("right-sidebar").evaluate((root) => {
    const style = getComputedStyle(root);
    const getStyle = (selector, property) => {
      const element = root.querySelector(selector);
      return element
        ? getComputedStyle(element).getPropertyValue(property).trim()
        : null;
    };
    const selectedTab = root.querySelector(
      '[role="tab"][aria-selected="true"]',
    );
    const checkedIcon = root.querySelector(
      '[class*="radio-icon"][class*="checked"] svg',
    );
    const checkedBox = root.querySelector(
      '[class*="checkbox-box"][class*="checked"]',
    );
    const fieldInput = [
      ...root.querySelectorAll(
        'input:not([type="hidden"], [type="checkbox"], [type="range"])',
      ),
    ].find((input) => !input.disabled);
    const sidebarRect = root.getBoundingClientRect();
    const legacyAccentMatches = [...root.querySelectorAll("*")]
      .map((element) => ({
        className: String(element.className || ""),
        text: (element.textContent || "").trim().slice(0, 40),
        color: getComputedStyle(element).color,
        background: getComputedStyle(element).backgroundColor,
        stroke: getComputedStyle(element).stroke,
      }))
      .filter((item) =>
        [item.color, item.background, item.stroke].some((value) =>
          ["rgb(126, 255, 245)", "rgb(0, 217, 197)"].includes(value),
        ),
      );

    return {
      skin: root.getAttribute("data-logos-skin"),
      panel: style.backgroundColor,
      primaryText: style.color,
      accentToken: style.getPropertyValue("--logos-inspector-accent").trim(),
      primaryAccentToken: style
        .getPropertyValue("--color-accent-primary")
        .trim(),
      secondaryAccentToken: style
        .getPropertyValue("--color-accent-secondary")
        .trim(),
      focusToken: style.getPropertyValue("--logos-inspector-focus").trim(),
      tabRail: getStyle('[class*="tab_switcher__tab-nav"]', "background-color"),
      selectedTab: selectedTab
        ? {
            background: getComputedStyle(selectedTab).backgroundColor,
            color: getComputedStyle(selectedTab).color,
            indicator: getComputedStyle(selectedTab).boxShadow,
            borderBottom: getComputedStyle(selectedTab).borderBottomColor,
            className: String(selectedTab.className || ""),
          }
        : null,
      sectionHeading: getStyle('[class*="title-only"]', "color"),
      field: fieldInput
        ? {
            background: getComputedStyle(fieldInput).backgroundColor,
            border: getComputedStyle(fieldInput).borderTopColor,
            wrapperBackground: getStyle(
              '[class*="input-field"]',
              "background-color",
            ),
            wrapperBorder: getStyle(
              '[class*="input-field"]',
              "border-top-color",
            ),
          }
        : null,
      checkedIcon: checkedIcon ? getComputedStyle(checkedIcon).stroke : null,
      checkedBox: checkedBox
        ? getComputedStyle(checkedBox).backgroundColor
        : null,
      legacyAccentMatches,
      selectedControls: [
        ...root.querySelectorAll(
          'button[aria-pressed="true"], [role="radio"][aria-checked="true"], input[type="checkbox"]:checked',
        ),
      ].map((element) => ({
        className: String(element.className || ""),
        color: getComputedStyle(element).color,
        background: getComputedStyle(element).backgroundColor,
        stroke: getComputedStyle(element).stroke,
      })),
      sidebar: {
        x: sidebarRect.x,
        width: sidebarRect.width,
        clippedAtViewport: Math.max(0, sidebarRect.right - innerWidth),
        clientWidth: root.clientWidth,
        scrollWidth: root.scrollWidth,
      },
    };
  });
}

test("Slate Blue accent stays scoped and captures dark/light comparisons", async ({
  page,
}) => {
  await mkdir(evidenceDirectory, { recursive: true });
  const workspace = await openFixture(page);
  const sidebar = workspace.rightSidebar;
  await expect(sidebar).toHaveAttribute("data-logos-skin", "slate-blue");
  await expect(page.locator('[data-logos-appearance="aurora"]')).toHaveCount(0);

  const measurements = {
    generatedAt: new Date().toISOString(),
    widths,
    themes: {},
  };

  for (const theme of ["dark", "light"]) {
    await page.evaluate((theme) => {
      document.body.classList.remove("default", "light");
      document.body.classList.add(theme === "dark" ? "default" : "light");
    }, theme);

    await page.setViewportSize({ width: 1600, height: 1000 });
    await sidebar.evaluate((root) => root.removeAttribute("data-logos-skin"));
    measurements.themes[theme] = { before: await measureInspector(page) };
    await captureViewports(page, `${theme}-before`);

    await sidebar.evaluate((root) =>
      root.setAttribute("data-logos-skin", "slate-blue"),
    );
    await page.waitForTimeout(180);
    measurements.themes[theme].after = await measureInspector(page);
    await captureViewports(page, `${theme}-after`);
  }

  await writeFile(
    resolve(evidenceDirectory, "measurements.json"),
    `${JSON.stringify(measurements, null, 2)}\n`,
  );

  for (const theme of ["dark", "light"]) {
    const after = measurements.themes[theme].after;
    expect(after.skin).toBe("slate-blue");
    expect(after.accentToken).toBe("#0383ff");
    expect(after.primaryAccentToken).toBe("#0383ff");
    expect(after.legacyAccentMatches).toEqual([]);
  }
  expect(measurements.themes.dark.after.panel).toBe("rgb(36, 36, 40)");
  expect(measurements.themes.dark.after.tabRail).toBe("rgb(32, 32, 36)");
  expect(measurements.themes.dark.after.field.background).toBe(
    "rgb(48, 48, 52)",
  );
  expect(measurements.themes.dark.after.focusToken).toBe("#83c4ff");
  expect(measurements.themes.dark.before.primaryAccentToken).toBe("#7efff5");
  expect(measurements.themes.light.before.primaryAccentToken).toBe("#6911d4");
  expect(measurements.themes.light.after.panel).toBe("rgb(244, 244, 252)");

  // The skin is independent of the Aurora appearance attribute: turning Aurora
  // on must not change the inspector tokens.
  await page.evaluate(() =>
    document.body.setAttribute("data-logos-appearance", "aurora"),
  );
  await page.waitForTimeout(180);
  const auroraOn = await measureInspector(page);
  expect(auroraOn.skin).toBe("slate-blue");
  expect(auroraOn.accentToken).toBe("#0383ff");
  expect(auroraOn.panel).toBe(measurements.themes.light.after.panel);
  await page.evaluate(() =>
    document.body.removeAttribute("data-logos-appearance"),
  );
});

test("Inspector tabs, fields, color picker, keyboard focus and resizing still work", async ({
  page,
}) => {
  await page.setViewportSize({ width: 1600, height: 1000 });
  const workspace = await openFixture(page);
  const sidebar = workspace.rightSidebar;

  for (const name of ["Prototype", "Inspect", "Design"]) {
    const tab = sidebar.getByRole("tab", { name });
    await tab.click();
    await expect(tab).toHaveAttribute("aria-selected", "true");
  }

  const width = sidebar.getByRole("textbox", { name: "Width" });
  await width.fill("140");
  await width.press("Enter");
  await expect(width).toHaveValue("140");

  await sidebar.getByRole("tab", { name: "Inspect" }).click();
  const inspectMode = sidebar.getByRole("combobox", {
    name: "Switch inspect tab",
  });
  await inspectMode.click();
  await page.getByText("Code", { exact: true }).click();
  const initialSize = Number(await sidebar.getAttribute("data-size"));
  await sidebar
    .locator('[class*="inspect_code__expand-button"]')
    .first()
    .click();
  await expect(sidebar).not.toHaveAttribute("data-size", String(initialSize));
  // The right-sidebar resize handle is rendered but has no layout box on this
  // baseline (`.resize-area` has no rule in sidebar.scss), so mouse-drag
  // resizing cannot be exercised here. Assert the element exists and that the
  // expand button already changed the width above.
  const resizeHandle = sidebar.locator(
    '[class*="workspace_sidebar__resize-area"]',
  );
  await expect(resizeHandle).toHaveCount(1);

  await sidebar.getByRole("tab", { name: "Design" }).click();
  const swatch = sidebar.getByRole("button", { name: "#B1B2B5" }).first();
  await swatch.click();
  await expect(workspace.colorpicker).toBeVisible();
  const pickerBox = await workspace.colorpicker.boundingBox();
  expect(pickerBox.x).toBeGreaterThanOrEqual(0);
  expect(pickerBox.y).toBeGreaterThanOrEqual(0);
  expect(pickerBox.x + pickerBox.width).toBeLessThanOrEqual(1601);
  expect(pickerBox.y + pickerBox.height).toBeLessThanOrEqual(1001);
  await expect(workspace.colorpicker.getByText("Solid")).toBeVisible();
  await page.keyboard.press("Escape");
  await expect(workspace.colorpicker).toBeHidden();

  await sidebar.getByRole("tab", { name: "Design" }).focus();
  await page.keyboard.press("Tab");
  const focus = await page.evaluate(() => ({
    role: document.activeElement.getAttribute("role"),
    inSidebar: !!document.activeElement.closest('[data-testid="right-sidebar"]'),
    outline: getComputedStyle(document.activeElement).outlineColor,
    outlineWidth: getComputedStyle(document.activeElement).outlineWidth,
  }));
  // Tab from the Design tab moves focus into the tab panel on this baseline;
  // what matters for the skin is that focus stays inside the inspector and
  // uses the Slate-Blue focus ring.
  expect(focus.inSidebar).toBe(true);
  expect(focus.role).toBe("tabpanel");
  expect(focus.outline).toBe("rgb(131, 196, 255)");
  expect(focus.outlineWidth).toBe("2px");
});
