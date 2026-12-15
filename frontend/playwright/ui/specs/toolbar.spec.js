import { test, expect } from "@playwright/test";
import { WasmWorkspacePage } from "../pages/WasmWorkspacePage";
import WorkspacePage from "../pages/WorkspacePage";

test.beforeEach(async ({ page }) => {
  await WasmWorkspacePage.init(page);
});

const expectLayerNamed = async (workspacePage, name) => {
  await expect(workspacePage.layers.getByText(name).last()).toBeVisible();
};

test("User creates a frame with the toolbar frame tool", async ({ page }) => {
  const workspacePage = new WasmWorkspacePage(page);
  await workspacePage.setupEmptyFile();
  await workspacePage.goToWorkspace();

  await workspacePage.selectToolbarTool(workspacePage, "Board (B)");
  await workspacePage.clickWithDragViewportAt(100, 100, 180, 120);
  await expectLayerNamed(workspacePage, "Board");
});

test("User creates a rectangle with the toolbar rect tool", async ({
  page,
}) => {
  const workspacePage = new WasmWorkspacePage(page);
  await workspacePage.setupEmptyFile();
  await workspacePage.goToWorkspace();

  await workspacePage.selectToolbarTool(workspacePage, "Rectangle (R)");
  await workspacePage.clickWithDragViewportAt(350, 100, 120, 80);
  await expectLayerNamed(workspacePage, "Rectangle");
});

test("User creates an ellipse from the shapes flyout", async ({ page }) => {
  const workspacePage = new WasmWorkspacePage(page);
  await workspacePage.setupEmptyFile();
  await workspacePage.goToWorkspace();

  await workspacePage.selectToolFromFlyout(workspacePage, {
    triggerToolName: "Rectangle (R)",
    targetToolName: "Ellipse (E)",
  });
  await workspacePage.clickWithDragViewportAt(520, 100, 100, 100);
  await expectLayerNamed(workspacePage, "Ellipse");
});

test("User can choose a labeled shape with keyboard navigation", async ({
  page,
}) => {
  const workspacePage = new WasmWorkspacePage(page);
  await workspacePage.setupEmptyFile();
  await workspacePage.goToWorkspace();

  const shapeMenuButton = page.getByRole("button", {
    name: "Choose shape tool",
  });
  await expect(shapeMenuButton).toBeVisible();

  await shapeMenuButton.click();

  const menu = page.getByRole("menu", { name: /Rectangle/ });
  await expect(menu).toBeVisible();
  await expect(
    page.getByRole("menuitemradio", { name: /Rectangle/ }),
  ).toBeFocused();
  await expect(
    page.getByRole("menuitemradio", { name: /Polygon/ }),
  ).toBeVisible();
  await expect(page.getByRole("menuitemradio", { name: /Star/ })).toBeVisible();

  await page.keyboard.press("ArrowDown");
  await expect(page.getByRole("menuitemradio", { name: /Line/ })).toBeFocused();
  await page.keyboard.press("Enter");
  await expect(
    page
      .getByTestId("workspace-toolbar")
      .locator('[role="group"] [data-tool="line"]'),
  ).toHaveAttribute("aria-pressed", "true");

  await shapeMenuButton.click();
  await expect(
    page.getByRole("menuitemradio", { name: /Rectangle/ }),
  ).toBeFocused();
  await page.keyboard.press("Tab");
  await expect(page.getByRole("menuitemradio", { name: /Line/ })).toBeFocused();
  for (let i = 0; i < 7; i += 1) {
    await page.keyboard.press("Tab");
  }
  const focusEscapedMenu = await page.evaluate(
    () => document.activeElement?.closest('[role="menu"]') === null,
  );
  expect(focusEscapedMenu).toBe(true);
});

test("User draws closed Polygon and Star paths with drawing modifiers", async ({
  page,
}) => {
  const workspacePage = new WasmWorkspacePage(page);
  await workspacePage.setupEmptyFile();
  await workspacePage.goToWorkspace();

  await page.getByRole("button", { name: "Choose shape tool" }).click();
  await page.getByRole("menuitemradio", { name: /Polygon/ }).click();
  await page.keyboard.down("Shift");
  await workspacePage.clickWithDragViewportAt(360, 260, 140, 90);
  await page.keyboard.up("Shift");
  await expectLayerNamed(workspacePage, "Path");

  await page.getByRole("button", { name: "Choose shape tool" }).click();
  await page.getByRole("menuitemradio", { name: /Star/ }).click();
  await page.keyboard.down("Alt");
  await workspacePage.clickWithDragViewportAt(650, 480, -140, -100);
  await page.keyboard.up("Alt");
  await expect(workspacePage.layers.getByText("Path")).toHaveCount(2);

  await page.keyboard.press("ControlOrMeta+z");
  await expect(workspacePage.layers.getByText("Path")).toHaveCount(1);
  await page.keyboard.press("ControlOrMeta+Shift+z");
  await expect(workspacePage.layers.getByText("Path")).toHaveCount(2);
});

test("User docks the toolbar in every corner and orientation", async ({
  page,
}, testInfo) => {
  const workspacePage = new WasmWorkspacePage(page);
  await workspacePage.setupEmptyFile();
  await workspacePage.goToWorkspace();

  const toolbar = page.getByTestId("workspace-toolbar");
  const viewport = workspacePage.viewport;
  const orientationButton = page.getByRole("button", {
    name: "Switch to vertical toolbar",
  });
  const dragHandle = page.getByRole("button", { name: /Move toolbar/ });

  for (const orientation of ["horizontal", "vertical"]) {
    if (orientation === "vertical") {
      await orientationButton.click();
    }
    await expect(toolbar).toHaveAttribute("aria-orientation", orientation);

    for (const corner of [
      "top-left",
      "top-right",
      "bottom-left",
      "bottom-right",
    ]) {
      const viewportBox = await viewport.boundingBox();
      const toolbarBox = await toolbar.boundingBox();
      const handleBox = await dragHandle.boundingBox();
      expect(viewportBox).not.toBeNull();
      expect(toolbarBox).not.toBeNull();
      expect(handleBox).not.toBeNull();

      const left = corner.endsWith("left");
      const top = corner.startsWith("top");
      const targetCenterX =
        viewportBox.x + viewportBox.width * (left ? 0.2 : 0.8);
      const targetCenterY =
        viewportBox.y + viewportBox.height * (top ? 0.2 : 0.8);
      const handleX = handleBox.x + handleBox.width / 2;
      const handleY = handleBox.y + handleBox.height / 2;
      const toolbarCenterX = toolbarBox.x + toolbarBox.width / 2;
      const toolbarCenterY = toolbarBox.y + toolbarBox.height / 2;
      const endX = handleX + targetCenterX - toolbarCenterX;
      const endY = handleY + targetCenterY - toolbarCenterY;

      await page.mouse.move(handleX, handleY);
      await page.mouse.down();
      await page.mouse.move(endX, endY, { steps: 8 });
      await page.mouse.up();
      await expect(toolbar).toHaveAttribute("data-corner", corner);

      const dockedBox = await toolbar.boundingBox();
      expect(dockedBox.x).toBeGreaterThanOrEqual(viewportBox.x);
      expect(dockedBox.y).toBeGreaterThanOrEqual(viewportBox.y);
      expect(dockedBox.x + dockedBox.width).toBeLessThanOrEqual(
        viewportBox.x + viewportBox.width,
      );
      expect(dockedBox.y + dockedBox.height).toBeLessThanOrEqual(
        viewportBox.y + viewportBox.height,
      );
      await page.screenshot({
        path: testInfo.outputPath(`toolbar-${orientation}-${corner}.png`),
      });
    }
  }
});

test("User creates a text shape with the toolbar text tool", async ({
  page,
}) => {
  const workspacePage = new WorkspacePage(page);
  await workspacePage.setupEmptyFile();
  await workspacePage.goToWorkspace();

  await workspacePage.selectToolbarTool(workspacePage, "Text (T)");
  await workspacePage.clickAndMove(120, 320, 300, 380);
  await workspacePage.waitForSelectedShapeName("Text");
  await workspacePage.page.keyboard.type("toolbar test");
  await workspacePage.page.keyboard.press("Escape");
  await expectLayerNamed(workspacePage, "Text");
});

test.skip("User creates a path with the toolbar path tool", async ({
  page,
}) => {
  const workspacePage = new WasmWorkspacePage(page);
  await workspacePage.setupEmptyFile();
  await workspacePage.goToWorkspace();

  await workspacePage.selectToolbarTool(workspacePage, "Path (P)");
  await workspacePage.clickAndMove(120, 320, 300, 380);
  await workspacePage.page.keyboard.press("Enter");
  await expectLayerNamed(workspacePage, "Path");
});

test("User creates a curve from the path flyout", async ({ page }) => {
  const workspacePage = new WasmWorkspacePage(page);
  await workspacePage.setupEmptyFile();
  await workspacePage.goToWorkspace();

  await workspacePage.selectToolFromFlyout(workspacePage, {
    triggerToolName: "Path (P)",
    targetToolName: "Curve (Shift+C)",
  });
  await workspacePage.clickAndMove(120, 320, 300, 380);
  await workspacePage.page.keyboard.press("Enter");
  await expectLayerNamed(workspacePage, "Path");
});
