import { chmod, mkdir, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { expect, test } from "@playwright/test";
import {
  evidenceDirectory,
  nativeOrigin,
} from "../../logos-native-test-paths.js";
import { completeOnboardingIfPresent } from "../../helpers/native-onboarding.js";

test("authenticated native Dashboard overlay appearance and behavior", async ({
  page,
}) => {
  const r1c2EvidenceDirectory = join(evidenceDirectory, "aurora-r1c2");
  await mkdir(r1c2EvidenceDirectory, { recursive: true, mode: 0o700 });
  await chmod(r1c2EvidenceDirectory, 0o700);
  await page.goto("/", { waitUntil: "domcontentloaded" });
  await page.getByTestId("dashboard-header").waitFor({ timeout: 30000 });
  await completeOnboardingIfPresent(page);

  const pageErrors = [];
  const consoleErrors = [];
  page.on("pageerror", (error) => pageErrors.push(error.message));
  page.on("console", (message) => {
    if (message.type() === "error") consoleErrors.push(message.text());
  });

  const auroraEnabled =
    (await page.locator('[data-logos-appearance="aurora"]').count()) === 1;
  const projectOptions = page
    .getByRole("article")
    .filter({ has: page.getByTestId("project-options") })
    .filter({ hasNotText: "Drafts" })
    .first()
    .getByTestId("project-options");
  await expect(projectOptions).toBeVisible();

  const projectRow = projectOptions.locator("xpath=ancestor::article");
  await projectRow.locator("h2").click({ button: "right" });
  const contextMenu = page.getByRole("menu").last();
  await expect(contextMenu).toBeVisible();
  await expect
    .poll(() =>
      contextMenu.evaluate((element) =>
        element.classList.contains("logos-aurora-dashboard-menu"),
      ),
    )
    .toBe(auroraEnabled);
  expect(
    await contextMenu.evaluate((element) => element.closest("main") !== null),
  ).toBe(false);
  const contextMenuGeometry = await contextMenu.boundingBox();
  expect(contextMenuGeometry.x).toBeGreaterThanOrEqual(0);
  expect(contextMenuGeometry.y).toBeGreaterThanOrEqual(0);
  expect(contextMenuGeometry.x + contextMenuGeometry.width).toBeLessThanOrEqual(
    page.viewportSize().width,
  );
  expect(
    contextMenuGeometry.y + contextMenuGeometry.height,
  ).toBeLessThanOrEqual(page.viewportSize().height);
  const contextMenuScreenshot = join(
    r1c2EvidenceDirectory,
    `aurora-project-context-menu-${auroraEnabled ? "on" : "off"}.png`,
  );
  await contextMenu.screenshot({ path: contextMenuScreenshot });
  await chmod(contextMenuScreenshot, 0o600);
  await page.keyboard.press("Escape");
  await expect(contextMenu).toHaveCount(0);

  await projectOptions.press("Enter");
  const projectMenu = page.getByRole("menu").last();
  await expect(projectMenu).toBeVisible();
  await expect
    .poll(() =>
      projectMenu.evaluate((element) =>
        element.classList.contains("logos-aurora-dashboard-menu"),
      ),
    )
    .toBe(auroraEnabled);

  const menuGeometry = await projectMenu.boundingBox();
  const viewport = page.viewportSize();
  expect(menuGeometry.x).toBeGreaterThanOrEqual(0);
  expect(menuGeometry.y).toBeGreaterThanOrEqual(0);
  expect(menuGeometry.x + menuGeometry.width).toBeLessThanOrEqual(
    viewport.width,
  );
  expect(menuGeometry.y + menuGeometry.height).toBeLessThanOrEqual(
    viewport.height,
  );
  const menuScreenshot = join(
    r1c2EvidenceDirectory,
    `aurora-project-menu-${auroraEnabled ? "on" : "off"}.png`,
  );
  await projectMenu.screenshot({ path: menuScreenshot });
  await chmod(menuScreenshot, 0o600);
  const menuBackground = await projectMenu.evaluate(
    (element) => getComputedStyle(element).backgroundColor,
  );
  if (auroraEnabled) {
    expect(menuBackground).toBe("rgb(42, 47, 88)");

    const body = page.locator("body");
    const originalClasses = await body.getAttribute("class");
    const lightMenuBackground = await projectMenu.evaluate((element) => {
      document.body.classList.remove("default");
      document.body.classList.add("light");
      return getComputedStyle(element).backgroundColor;
    });
    expect(lightMenuBackground).not.toBe(menuBackground);
    await body.evaluate((element, className) => {
      element.setAttribute("class", className ?? "");
    }, originalClasses);
  }

  const deleteItem = projectMenu.getByTestId("project-delete");
  await expect(deleteItem).toBeVisible();
  const firstMenuItem = projectMenu.getByRole("menuitem").first();
  await expect(firstMenuItem).toBeFocused();
  const focusOutlineColor = await firstMenuItem.evaluate(
    (element) => getComputedStyle(element).outlineColor,
  );
  if (auroraEnabled) {
    expect(focusOutlineColor).toBe("rgb(195, 204, 233)");
  }
  await deleteItem.hover();
  if (auroraEnabled) {
    await expect(deleteItem).toHaveCSS("background-color", "rgb(46, 50, 92)");
    await expect(deleteItem).toHaveCSS("color", "rgb(255, 143, 163)");
  }
  await page.keyboard.press("Escape");
  await expect(projectMenu).toHaveCount(0);
  const focusRestoredAfterMenuEscape = await projectOptions.evaluate(
    (element) => element === document.activeElement,
  );
  expect(focusRestoredAfterMenuEscape).toBe(true);

  await projectOptions.press("Enter");
  await expect(projectMenu).toBeVisible();
  await page.getByTestId("dashboard-header").click();
  await expect(projectMenu).toHaveCount(0);

  await projectOptions.press("Enter");
  await expect(projectMenu).toBeVisible();
  await projectMenu.getByTestId("project-delete").click();
  const confirmation = page.locator('[class*="modal-container"]').last();
  await expect(confirmation).toBeVisible();
  await expect
    .poll(() =>
      confirmation.evaluate((element) =>
        Array.from(element.classList).some((name) =>
          name.includes("aurora-dashboard-confirm"),
        ),
      ),
    )
    .toBe(auroraEnabled);
  const confirmationGeometry = await confirmation.boundingBox();
  expect(confirmationGeometry.x).toBeGreaterThanOrEqual(0);
  expect(confirmationGeometry.y).toBeGreaterThanOrEqual(0);
  expect(
    confirmationGeometry.x + confirmationGeometry.width,
  ).toBeLessThanOrEqual(viewport.width);
  expect(
    confirmationGeometry.y + confirmationGeometry.height,
  ).toBeLessThanOrEqual(viewport.height);
  const confirmationBackground = await confirmation.evaluate(
    (element) => getComputedStyle(element).backgroundColor,
  );
  const confirmationTitleColor = await confirmation
    .locator('[class*="modal-title"]')
    .evaluate((element) => getComputedStyle(element).color);
  const confirmationMessageColor = await confirmation
    .locator('[class*="modal-msg"]')
    .evaluate((element) => getComputedStyle(element).color);
  const cancelAction = confirmation
    .locator('[class*="modal-footer"] button')
    .first();
  const cancelActionColor = await cancelAction.evaluate(
    (element) => getComputedStyle(element).color,
  );
  if (auroraEnabled) {
    expect(confirmationBackground).toBe("rgb(42, 47, 88)");
    expect(confirmationTitleColor).toBe("rgb(247, 248, 255)");
    expect(confirmationMessageColor).toBe("rgb(195, 204, 233)");
    expect(cancelActionColor).toBe("rgb(195, 204, 233)");

    const body = page.locator("body");
    const originalClasses = await body.getAttribute("class");
    const lightConfirmationBackground = await confirmation.evaluate(
      (element) => {
        document.body.classList.remove("default");
        document.body.classList.add("light");
        return getComputedStyle(element).backgroundColor;
      },
    );
    expect(lightConfirmationBackground).not.toBe(confirmationBackground);
    await body.evaluate((element, className) => {
      element.setAttribute("class", className ?? "");
    }, originalClasses);
  }
  const confirmationScreenshot = join(
    r1c2EvidenceDirectory,
    `aurora-project-confirm-${auroraEnabled ? "on" : "off"}.png`,
  );
  await confirmation.screenshot({ path: confirmationScreenshot });
  await chmod(confirmationScreenshot, 0o600);
  await page.keyboard.press("Escape");
  await expect(confirmation).toHaveCount(0);
  const focusRestoredAfterDialogEscape = await projectOptions.evaluate(
    (element) => element === document.activeElement,
  );
  expect(focusRestoredAfterDialogEscape).toBe(true);

  const teamTrigger = page.locator('[class*="current-selection"]').first();
  await teamTrigger.press("Enter");
  const teamName = (await teamTrigger.innerText()).trim();
  const teamMenu = page.getByRole("menu").filter({ hasText: teamName }).last();
  await expect(teamMenu).toBeVisible();
  const teamMenuGeometry = await teamMenu.boundingBox();
  expect(teamMenuGeometry.x).toBeGreaterThanOrEqual(0);
  expect(teamMenuGeometry.y).toBeGreaterThanOrEqual(0);
  expect(teamMenuGeometry.x + teamMenuGeometry.width).toBeLessThanOrEqual(
    viewport.width,
  );
  expect(teamMenuGeometry.y + teamMenuGeometry.height).toBeLessThanOrEqual(
    viewport.height,
  );
  expect(
    await teamMenu.evaluate((element) => element.closest("main") !== null),
  ).toBe(true);
  const selectedTeam = teamMenu.locator('[class*="team-current"]');
  await expect(selectedTeam).toBeVisible();
  await expect(selectedTeam).toHaveText(teamName);
  const selectedTeamColor = await selectedTeam.evaluate(
    (element) => getComputedStyle(element).color,
  );
  if (auroraEnabled) {
    expect(selectedTeamColor).toBe("rgb(247, 248, 255)");
  }
  const teamMenuBackground = await teamMenu.evaluate(
    (element) => getComputedStyle(element).backgroundColor,
  );
  const teamMenuScreenshot = join(
    r1c2EvidenceDirectory,
    `aurora-team-menu-${auroraEnabled ? "on" : "off"}.png`,
  );
  await teamMenu.screenshot({ path: teamMenuScreenshot });
  await chmod(teamMenuScreenshot, 0o600);
  if (auroraEnabled) {
    expect(teamMenuBackground).toBe("rgb(34, 38, 64)");

    const body = page.locator("body");
    const originalClasses = await body.getAttribute("class");
    const lightTeamMenuBackground = await teamMenu.evaluate((element) => {
      document.body.classList.remove("default");
      document.body.classList.add("light");
      return getComputedStyle(element).backgroundColor;
    });
    expect(lightTeamMenuBackground).not.toBe(teamMenuBackground);
    await body.evaluate((element, className) => {
      element.setAttribute("class", className ?? "");
    }, originalClasses);
  }
  await page.keyboard.press("Escape");
  await expect(teamMenu).toHaveCount(0);
  await expect(teamTrigger).toBeFocused();

  expect(pageErrors).toEqual([]);
  expect(consoleErrors).toEqual([]);

  const resultPath = join(
    r1c2EvidenceDirectory,
    `aurora-overlay-${auroraEnabled ? "on" : "off"}-result.json`,
  );
  await writeFile(
    resultPath,
    JSON.stringify(
      {
        origin: nativeOrigin,
        auroraEnabled,
        menuBackground,
        teamMenuBackground,
        menuGeometry,
        contextMenuGeometry,
        teamMenuGeometry,
        confirmationGeometry,
        confirmationBackground,
        confirmationTitleColor,
        confirmationMessageColor,
        cancelActionColor,
        selectedTeamColor,
        menuScreenshot,
        contextMenuScreenshot,
        teamMenuScreenshot,
        confirmationScreenshot,
        focusRestoredAfterMenuEscape,
        focusRestoredAfterDialogEscape,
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
