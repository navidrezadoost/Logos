// Logos P0-010B1-R1 — Organization creation browser acceptance.
//
// This is the repository-tracked version of the isolated acceptance journey.
// It runs against an isolated Logos runtime where :logos-organizations is on,
// uses the protected storage-state files created by
// `playwright/scripts/logos-auth-state.mjs`, and reads every value from the
// server. No credential, cookie or machine-specific temporary path appears
// here.
import { mkdir, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { expect, test } from "@playwright/test";

const EVIDENCE =
  process.env.LOGOS_ORGANIZATIONS_EVIDENCE_DIR ?? "test-results/organizations";
const SECOND_STATE = process.env.LOGOS_ORGANIZATIONS_SECOND_AUTH_STATE;

function collectErrors(page) {
  const pageErrors = [];
  const consoleErrors = [];
  page.on("pageerror", (error) => pageErrors.push(error.message));
  page.on("console", (message) => {
    if (message.type() === "error") consoleErrors.push(message.text());
  });
  return { pageErrors, consoleErrors };
}

// The isolated runtime has `enable-transit-readable-response` on (inherited
// from the accepted native flag set), so ask for plain JSON at the RPC boundary.
function rpc(request, command, data = {}) {
  return request.post(`/api/rpc/command/${command}`, {
    data,
    headers: { accept: "application/json" },
  });
}

async function openOrganizations(page) {
  await page.getByTestId("organizations-link-sidebar").click();
  await page.getByTestId("organizations-section").waitFor({ timeout: 20000 });
}

test("Logos organization creation, persistence and isolation", async ({
  page,
  browser,
  baseURL,
}) => {
  test.setTimeout(5 * 60 * 1000);
  await mkdir(EVIDENCE, { recursive: true });

  const { pageErrors, consoleErrors } = await collectErrors(page);

  // Genuine dashboard and sidebar entry point.
  await page.goto("/", { waitUntil: "domcontentloaded" });
  await page.getByTestId("dashboard-header").waitFor({ timeout: 40000 });
  await expect(page.getByTestId("organizations-link-sidebar")).toHaveCount(1);
  await openOrganizations(page);

  // Initial state: the section reaches a terminal state. The empty state is
  // asserted only when the server really has no organizations for this user.
  const initialList = await rpc(page.request, "get-logos-organizations");
  expect(initialList.ok()).toBe(true);
  const initialRows = await initialList.json();
  if (initialRows.length === 0) {
    await expect(page.getByTestId("organizations-empty")).toBeVisible();
  } else {
    await expect(page.getByTestId("organizations-list")).toBeVisible();
  }

  // Client validation: a blank name keeps submit disabled.
  await page.getByTestId("create-organization-button").click();
  await page.getByTestId("create-organization-form").waitFor();
  await expect(page.getByTestId("organization-submit-button")).toBeDisabled();

  // Keyboard: Escape cancels.
  await page.getByTestId("organization-name-input").fill("Escape-Me");
  await page.getByTestId("organization-name-input").press("Escape");
  await expect(page.getByTestId("create-organization-form")).toHaveCount(0);

  // Server validation over the real RPC boundary.
  const forged = await rpc(page.request, "create-logos-organization", {
    name: "Forged",
    role: "organization-owner",
  });
  const blank = await rpc(page.request, "create-logos-organization", {
    name: "   ",
  });
  const oversized = await rpc(page.request, "create-logos-organization", {
    name: "x".repeat(200),
  });
  const blankBody = await blank.json();
  await writeFile(
    join(EVIDENCE, "invalid-input.json"),
    JSON.stringify(
      {
        forged: { status: forged.status() },
        blank: { status: blank.status(), code: blankBody.code },
        oversized: { status: oversized.status() },
      },
      null,
      2,
    ),
  );
  expect(forged.ok()).toBe(false);
  expect(blank.status()).toBe(400);
  expect(blankBody.code).toBe("invalid-name");
  expect(oversized.ok()).toBe(false);

  // Create a uniquely identifiable organization through the keyboard.
  const stamp = Date.now();
  const name = `P0-010B1-R1-UI-${stamp}`;
  const description = `Isolated vertical slice check ${stamp}`;
  await page.getByTestId("create-organization-button").click();
  await page.getByTestId("organization-name-input").fill(name);
  await page.getByTestId("organization-description-input").fill(description);
  await page.getByTestId("organization-name-input").press("Enter");
  await expect(page.getByTestId("organization-created-feedback")).toBeVisible({
    timeout: 20000,
  });

  const item = page.locator('[data-testid="organization-item"]', {
    hasText: name,
  });
  await expect(item).toHaveCount(1);
  const organizationId = await item.getAttribute("data-organization-id");
  expect(organizationId).toMatch(/^[0-9a-f-]{36}$/);
  await expect(item).toContainText(description);

  // The role shown is the server role, not a hardcoded label.
  const role = item.getByTestId("organization-role");
  await expect(role).toHaveAttribute("data-role", "organization-owner");
  await expect(role).toHaveText("Owner");

  // The server owns the data, not the browser.
  const listed = await rpc(page.request, "get-logos-organizations");
  expect(listed.ok()).toBe(true);
  const listedIds = (await listed.json()).map((row) => row.id);
  expect(listedIds).toContain(organizationId);
  await writeFile(
    join(EVIDENCE, "created-organization.json"),
    JSON.stringify({ name, description, organizationId, listedIds }, null, 2),
  );

  // Reload: the same UUID, name and description come back from the server.
  await page.reload({ waitUntil: "domcontentloaded" });
  await page
    .getByTestId("organizations-link-sidebar")
    .waitFor({ timeout: 40000 });
  await openOrganizations(page);
  const reloaded = page.locator('[data-testid="organization-item"]', {
    hasText: name,
  });
  await expect(reloaded).toHaveCount(1);
  expect(await reloaded.getAttribute("data-organization-id")).toBe(
    organizationId,
  );
  await expect(reloaded).toContainText(description);

  // Navigate away and back, still server-backed.
  await page.locator('a:has-text("Drafts")').first().click();
  await expect(page.getByTestId("organizations-section")).toHaveCount(0);
  await openOrganizations(page);
  await expect(
    page.locator('[data-testid="organization-item"]', { hasText: name }),
  ).toHaveCount(1);

  // Responsive layout keeps the section usable at a narrow width.
  await page.setViewportSize({ width: 768, height: 900 });
  await expect(page.getByTestId("organizations-section")).toBeVisible();
  await expect(
    page.locator('[data-testid="organization-item"]', { hasText: name }),
  ).toBeVisible();
  await page.screenshot({
    path: join(EVIDENCE, "organizations-narrow.png"),
    fullPage: true,
  });
  await page.setViewportSize({ width: 1600, height: 1000 });

  // A second authenticated user must not see the first user's organization.
  expect(SECOND_STATE, "second authentication state is required").toBeTruthy();
  const contextB = await browser.newContext({
    baseURL,
    storageState: SECOND_STATE,
    viewport: { width: 1600, height: 1000 },
  });
  const pageB = await contextB.newPage();
  const errorsB = await collectErrors(pageB);
  try {
    await pageB.goto("/", { waitUntil: "domcontentloaded" });
    await pageB.getByTestId("dashboard-header").waitFor({ timeout: 40000 });
    await openOrganizations(pageB);
    // This fixture can already belong to other Organizations. Verify the
    // Organization created above stays private without assuming a blank account.
    await expect(
      pageB.locator('[data-testid="organization-item"]', { hasText: name }),
    ).toHaveCount(0);
    const listB = await rpc(pageB.request, "get-logos-organizations");
    const bodyB = await listB.json();
    expect(bodyB.map((row) => row.id)).not.toContain(organizationId);
    await writeFile(
      join(EVIDENCE, "isolation.json"),
      JSON.stringify(
        { userA: listedIds, userB: bodyB.map((row) => row.id) },
        null,
        2,
      ),
    );
  } finally {
    await contextB.close();
  }

  // Feature disabled: strip the flag from the served config and reload. The
  // sidebar entry point must disappear, so the interface is flag-gated in the
  // real Dashboard, not just in the backend.
  const configResponse = await page.request.get(
    "/js/config.js?version=develop",
  );
  const disabledConfig = (await configResponse.text()).replace(
    /\s*enable-logos-organizations\b/,
    "",
  );
  await page.route("**/js/config.js*", (route) =>
    route.fulfill({
      status: 200,
      contentType: "application/javascript; charset=utf-8",
      body: disabledConfig,
    }),
  );
  await page.goto("/", { waitUntil: "domcontentloaded" });
  await page.getByTestId("dashboard-header").waitFor({ timeout: 40000 });
  await expect(page.getByTestId("organizations-link-sidebar")).toHaveCount(0);
  await page.unroute("**/js/config.js*");

  await writeFile(
    join(EVIDENCE, "console-errors.json"),
    JSON.stringify(
      { page: pageErrors, console: consoleErrors, secondUser: errorsB },
      null,
      2,
    ),
  );
  expect(pageErrors).toEqual([]);
  expect(consoleErrors).toEqual([]);
  expect(errorsB.pageErrors).toEqual([]);
  expect(errorsB.consoleErrors).toEqual([]);
});
