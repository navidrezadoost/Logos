import { expect, test } from "@playwright/test";

const OWNER_EMAIL = process.env.LOGOS_ORGANIZATIONS_OWNER_EMAIL;
const GRANTEE_EMAIL = process.env.LOGOS_ORGANIZATIONS_GRANTEE_EMAIL;
const OWNER_NAME = process.env.LOGOS_ORGANIZATIONS_OWNER_NAME;

function rpc(request, command, data = {}) {
  return request.post(`/api/rpc/command/${command}`, {
    data,
    headers: { accept: "application/json" },
  });
}

function waitForSignal(signal, label) {
  return Promise.race([
    signal,
    new Promise((_, reject) =>
      setTimeout(
        () => reject(new Error(`Timed out waiting for ${label}`)),
        15000,
      ),
    ),
  ]);
}

async function openOrganizations(page) {
  await page.getByTestId("organizations-link-sidebar").click();
  await page.getByTestId("organizations-section").waitFor();
}

async function createOrganization(page, name) {
  await page.getByTestId("create-organization-button").click();
  await page.getByTestId("organization-name-input").fill(name);
  await page.getByTestId("organization-name-input").press("Enter");
  const item = page.locator('[data-testid="organization-item"]', {
    hasText: name,
  });
  await expect(item).toHaveCount(1);
  return {
    id: await item.getAttribute("data-organization-id"),
    item,
  };
}

test("Organization member subscriptions stay isolated across async responses", async ({
  page,
}) => {
  test.setTimeout(5 * 60 * 1000);
  expect(OWNER_EMAIL).toBeTruthy();
  expect(GRANTEE_EMAIL).toBeTruthy();

  await page.goto("/", { waitUntil: "domcontentloaded" });
  await page.getByTestId("organizations-link-sidebar").waitFor();
  await openOrganizations(page);

  const stamp = Date.now();
  const orgA = await createOrganization(page, `P0-013-R3 A ${stamp}`);
  const orgB = await createOrganization(page, `P0-013-R3 B ${stamp}`);

  await orgA.item.getByTestId("organization-members-toggle").click();
  await orgA.item.getByTestId("organization-member-email").fill(GRANTEE_EMAIL);
  await orgA.item
    .getByTestId("organization-member-role-select")
    .selectOption("organization-member");
  await orgA.item.getByTestId("organization-member-add").click();
  await expect(
    orgA.item.locator(
      `[data-testid="organization-member"][data-email="${GRANTEE_EMAIL}"]`,
    ),
  ).toHaveCount(1);

  await page.getByTestId("create-organization-project-button").click();
  const projectName = `P0-013-R3 Project ${stamp}`;
  await page
    .getByTestId("organization-project-organization-select")
    .selectOption(orgA.id);
  await page.getByTestId("organization-project-name-input").fill(projectName);
  await page.getByTestId("organization-project-submit-button").click();
  await page.waitForURL(/screen=dashboard-files/);
  await openOrganizations(page);

  let releaseOldA;
  let signalOldA;
  let signalB;
  let signalHeldA3;
  let releaseHeldA3;
  const oldAReady = new Promise((resolve) => {
    signalOldA = resolve;
  });
  const bReady = new Promise((resolve) => {
    signalB = resolve;
  });
  const heldA3Ready = new Promise((resolve) => {
    signalHeldA3 = resolve;
  });
  const holdOldA = new Promise((resolve) => {
    releaseOldA = resolve;
  });
  const holdA3 = new Promise((resolve) => {
    releaseHeldA3 = resolve;
  });
  const oldAMembersResponse = await rpc(
    page.request,
    "get-logos-organization-members",
    { "organization-id": orgA.id },
  );
  expect(oldAMembersResponse.ok()).toBe(true);
  const oldAMembers = await oldAMembersResponse.json();
  let aRequests = 0;
  let bRequests = 0;
  let failNextBRequest = false;
  let holdNextARequest = false;

  await page.route(
    "**/api/main/methods/get-logos-organization-members?*",
    async (route) => {
      const organizationId = new URL(route.request().url()).searchParams.get(
        "organization-id",
      );
      // Fetch the real response through the context API so disposing the
      // page subscription cannot dispose the response body held by this test.
      const requestHeaders = await route.request().allHeaders();
      const response = await fetch(route.request().url(), {
        headers: { cookie: requestHeaders.cookie ?? "" },
      });
      const body = Buffer.from(await response.arrayBuffer());

      if (organizationId === orgA.id) {
        aRequests += 1;
        if (aRequests === 1) {
          signalOldA();
          await holdOldA;
        } else if (holdNextARequest) {
          holdNextARequest = false;
          signalHeldA3();
          await holdA3;
        }
      }

      if (organizationId === orgB.id) {
        bRequests += 1;
        if (bRequests === 1) signalB();
        if (failNextBRequest) {
          failNextBRequest = false;
          await route.fulfill({
            status: 400,
            contentType: "application/transit+json",
            body: "[]",
          });
          return;
        }
      }

      await route.fulfill({
        status: response.status,
        headers: {
          "content-type": response.headers.get("content-type"),
        },
        body,
      });
    },
  );

  await page.reload({ waitUntil: "domcontentloaded" });
  await openOrganizations(page);
  const currentA = page.locator('[data-testid="organization-item"]', {
    hasText: `P0-013-R3 A ${stamp}`,
  });
  const currentB = page.locator('[data-testid="organization-item"]', {
    hasText: `P0-013-R3 B ${stamp}`,
  });
  await currentA.getByTestId("organization-members-toggle").click();
  await expect(
    currentA.getByTestId("organization-members-panel"),
  ).toBeVisible();
  await currentB.getByTestId("organization-members-toggle").click();
  await Promise.all([
    waitForSignal(oldAReady, "first Organization A member response"),
    waitForSignal(bReady, "first Organization B member response"),
  ]);
  await expect(currentB.getByTestId("organization-members-list")).toBeVisible();
  await expect(
    currentA.getByTestId("organization-members-panel"),
  ).toBeVisible();

  const grantee = oldAMembers.find((member) => member.email === GRANTEE_EMAIL);
  expect(grantee).toBeTruthy();
  const removed = await rpc(page.request, "delete-logos-organization-member", {
    "organization-id": orgA.id,
    "profile-id": grantee["profile-id"] ?? grantee.profileId,
  });
  expect(removed.ok()).toBe(true);

  await currentA.getByTestId("organization-members-toggle").click();
  await expect(currentA.getByTestId("organization-members-panel")).toBeHidden();
  await currentA.getByTestId("organization-members-toggle").click();
  await expect(
    currentA.getByTestId("organization-members-panel"),
  ).toBeVisible();
  await expect(currentA.getByTestId("organization-members-list")).toBeVisible();
  const revokedMember = currentA.locator(
    `[data-testid="organization-member"][data-email="${GRANTEE_EMAIL}"]`,
  );
  await expect(revokedMember).toHaveAttribute("data-status", "removed");
  releaseOldA();
  await expect(revokedMember).toHaveAttribute("data-status", "removed");

  const project = page.locator('[data-testid="organization-project-item"]', {
    hasText: projectName,
  });
  await project.getByTestId("organization-project-access-toggle").click();
  const picker = project.getByTestId(
    "organization-project-grant-member-select",
  );
  await expect(
    picker.locator("option").filter({ hasText: GRANTEE_EMAIL }),
  ).toHaveCount(0);
  await expect(
    picker.locator("option").filter({ hasText: OWNER_EMAIL }),
  ).toHaveCount(1);
  await picker.selectOption(OWNER_EMAIL);
  await expect(picker).toHaveValue(OWNER_EMAIL);

  failNextBRequest = true;
  await currentB.getByTestId("organization-members-toggle").click();
  await expect(currentB.getByTestId("organization-members-panel")).toBeHidden();
  await currentB.getByTestId("organization-members-toggle").click();
  await expect(
    currentB.getByTestId("organization-members-panel"),
  ).toBeVisible();
  await expect(
    currentB.getByTestId("organization-members-load-error"),
  ).toBeVisible();
  await expect(currentA.getByTestId("organization-members-list")).toBeVisible();

  holdNextARequest = true;
  await currentA.getByTestId("organization-members-toggle").click();
  await expect(currentA.getByTestId("organization-members-panel")).toBeHidden();
  await currentA.getByTestId("organization-members-toggle").click();
  await expect(
    currentA.getByTestId("organization-members-panel"),
  ).toBeVisible();
  await waitForSignal(heldA3Ready, "held Organization A repeat response");
  await page.locator('a:has-text("Drafts")').first().click();
  await expect(page.getByTestId("organizations-section")).toHaveCount(0);
  releaseHeldA3();
  await openOrganizations(page);
  const returnedA = page.locator('[data-testid="organization-item"]', {
    hasText: `P0-013-R3 A ${stamp}`,
  });
  await returnedA.getByTestId("organization-members-toggle").click();
  await expect(
    returnedA.locator(
      `[data-testid="organization-member"][data-email="${GRANTEE_EMAIL}"]`,
    ),
  ).toHaveCount(0);
});
