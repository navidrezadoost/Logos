// Logos P0-011C — Organization Project dashboard, creation and Workspace.
//
// Runs against an isolated runtime where :logos-organizations and
// :logos-organization-projects are on, using the protected storage-state files
// created by `playwright/scripts/logos-auth-state.mjs`. Every value is read
// from the server; no credential, cookie or machine path appears here.
//
// The external-grantee and team-member fixtures are written straight into the
// isolated database through `LOGOS_ORGANIZATIONS_DB`. Those tests skip when
// the variable is absent.
import { execFileSync } from "node:child_process";
import { randomUUID } from "node:crypto";
import { mkdir, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { expect, test } from "@playwright/test";

const EVIDENCE =
  process.env.LOGOS_ORGANIZATIONS_EVIDENCE_DIR ?? "test-results/organizations";
const SECOND_STATE = process.env.LOGOS_ORGANIZATIONS_SECOND_AUTH_STATE;
const FLAG_OFF_ORIGIN = process.env.LOGOS_ORGANIZATIONS_FLAG_OFF_ORIGIN;
const OWNER_EMAIL =
  process.env.LOGOS_ORGANIZATIONS_OWNER_EMAIL ?? "c-user-a@example.com";
const GRANTEE_EMAIL =
  process.env.LOGOS_ORGANIZATIONS_GRANTEE_EMAIL ?? "c-user-b@example.com";
const OWNER_NAME = process.env.LOGOS_ORGANIZATIONS_OWNER_NAME ?? "C User A";
const GRANTEE_NAME = process.env.LOGOS_ORGANIZATIONS_GRANTEE_NAME ?? "C User B";

function collectErrors(page) {
  const pageErrors = [];
  const consoleErrors = [];
  const httpErrors = [];
  page.on("pageerror", (error) => pageErrors.push(error.message));
  page.on("response", (response) => {
    if (response.status() >= 400) {
      httpErrors.push({
        status: response.status(),
        path: new URL(response.url()).pathname,
      });
    }
  });
  page.on("console", (message) => {
    if (message.type() === "error") consoleErrors.push(message.text());
  });
  return { pageErrors, consoleErrors, httpErrors };
}

function rpc(request, command, data = {}) {
  return request.post(`/api/rpc/command/${command}`, {
    data,
    headers: { accept: "application/json" },
  });
}

async function waitForDashboard(page) {
  // The sidebar entry point exists on every Dashboard section; the
  // `dashboard-header` test id only exists on the project pages.
  await page
    .getByTestId("organizations-link-sidebar")
    .waitFor({ timeout: 40000 });
}

async function openOrganizations(page) {
  await page.getByTestId("organizations-link-sidebar").click();
  await page.getByTestId("organizations-section").waitFor({ timeout: 20000 });
}

function psql(sql) {
  const db = process.env.LOGOS_ORGANIZATIONS_DB;
  if (!db) throw new Error("LOGOS_ORGANIZATIONS_DB is required");
  return execFileSync(
    "psql",
    [
      "-h",
      process.env.LOGOS_ORGANIZATIONS_DB_HOST ?? "127.0.0.1",
      "-p",
      process.env.LOGOS_ORGANIZATIONS_DB_PORT ?? "5544",
      "-U",
      process.env.LOGOS_ORGANIZATIONS_DB_USER ?? "navidrezadoost",
      "-d",
      db,
      "-v",
      "ON_ERROR_STOP=1",
      "-tAc",
      sql,
    ],
    {
      encoding: "utf8",
      env: {
        ...process.env,
        PGPASSWORD: process.env.LOGOS_ORGANIZATIONS_DB_PASSWORD ?? "",
      },
    },
  );
}

function getFileThumbnailId(fileId) {
  return psql(
    `SELECT media_id::text FROM file_thumbnail
      WHERE file_id = ${sqlQuote(fileId)}
        AND deleted_at IS NULL
      ORDER BY revn DESC
      LIMIT 1`,
  ).trim();
}

function sqlQuote(value) {
  return `'${String(value).replace(/'/g, "''")}'`;
}

async function createOrganizationProjectFixture(
  page,
  name,
  { createFile = false } = {},
) {
  await page.goto("/", { waitUntil: "domcontentloaded" });
  await waitForDashboard(page);
  await openOrganizations(page);

  const stamp = Date.now();
  const orgName = `${name} Organization ${stamp}`;
  await page.getByTestId("create-organization-button").click();
  await page.getByTestId("organization-name-input").fill(orgName);
  await page.getByTestId("organization-name-input").press("Enter");

  const orgItem = page.locator('[data-testid="organization-item"]', {
    hasText: orgName,
  });
  await expect(orgItem).toHaveCount(1, { timeout: 20000 });
  const organizationId = await orgItem.getAttribute("data-organization-id");

  const projectName = `${name} Project ${stamp}`;
  await page.getByTestId("create-organization-project-button").click();
  await page
    .getByTestId("organization-project-organization-select")
    .selectOption(organizationId);
  await page.getByTestId("organization-project-name-input").fill(projectName);
  await page.getByTestId("organization-project-submit-button").click();
  await page.waitForURL(/screen=dashboard-files/, { timeout: 30000 });

  let url = new URL(page.url());
  let fileId;
  if (createFile) {
    await page.getByTestId("new-file").click();
    await page.waitForURL(/screen=workspace/, { timeout: 60000 });
    url = new URL(page.url());
    fileId = url.searchParams.get("file-id");
  }

  return {
    orgName,
    organizationId,
    projectName,
    projectId: url.searchParams.get("project-id"),
    teamId: url.searchParams.get("team-id"),
    fileId,
  };
}

async function openOrganizationProjectFiles(page, projectName) {
  await page.goto("/", { waitUntil: "domcontentloaded" });
  await waitForDashboard(page);
  await openOrganizations(page);
  const item = page.locator('[data-testid="organization-project-item"]', {
    hasText: projectName,
  });
  await expect(item).toHaveCount(1, { timeout: 20000 });
  await item.getByTestId("organization-project-open").click();
  await page.waitForURL(/screen=dashboard-files/, { timeout: 30000 });
}

function recordFileThumbnailResponses(page) {
  const responses = [];
  page.on("response", (response) => {
    if (
      new URL(response.url()).pathname.startsWith("/assets/by-file-thumbnail/")
    ) {
      responses.push(response);
    }
  });
  return responses;
}

async function assertFileThumbnailLoaded(
  page,
  fileId,
  responses,
  role = "authorized-user",
) {
  const thumbnailContainer = page
    .locator('li[class*="project-thumbnail"] [class*="grid-item-thumbnail"]')
    .first();
  await thumbnailContainer.scrollIntoViewIfNeeded();
  const image = page.locator(
    `img[class*="grid-item-thumbnail-image"][src*="/${fileId}/"]`,
  );
  await expect(image).toBeVisible({ timeout: 60000 });
  const imageUrl = await image.getAttribute("src");
  await expect
    .poll(
      () => responses.find((response) => response.url() === imageUrl) ?? null,
      { timeout: 20000 },
    )
    .not.toBeNull();
  const browserResponse = responses.find(
    (response) => response.url() === imageUrl,
  );
  expect(browserResponse.status(), JSON.stringify({ imageUrl })).toBe(200);
  await expect
    .poll(() => image.evaluate((element) => element.naturalWidth), {
      timeout: 60000,
    })
    .toBeGreaterThan(0);

  const imageState = await image.evaluate((element) => ({
    src: element.currentSrc,
    naturalWidth: element.naturalWidth,
    naturalHeight: element.naturalHeight,
  }));
  expect(imageState.naturalHeight).toBeGreaterThan(0);
  const url = new URL(imageState.src);
  const parts = url.pathname.split("/");
  const thumbnailId = parts.at(-1);
  expect(parts.slice(-3, -1)).toEqual(["by-file-thumbnail", fileId]);
  expect(thumbnailId).toMatch(/^[0-9a-f-]{36}$/i);

  expect(browserResponse).toBeTruthy();
  expect(browserResponse.status()).toBe(200);
  expect(browserResponse.headers()["content-type"]).toMatch(/^image\//);

  const bodyResponse = await page.request.get(imageState.src);
  const body = await bodyResponse.body();
  expect(bodyResponse.status()).toBe(200);
  expect(bodyResponse.headers()["content-type"]).toMatch(/^image\//);
  expect(bodyResponse.headers()["cache-control"]).toBe("private, no-store");
  expect(body.byteLength).toBeGreaterThan(0);

  return {
    thumbnailId,
    evidence: {
      role,
      path: "/assets/by-file-thumbnail/<file-id>/<thumbnail-id>",
      status: browserResponse.status(),
      contentType: browserResponse.headers()["content-type"],
      byteLength: body.byteLength,
      naturalWidth: imageState.naturalWidth,
      naturalHeight: imageState.naturalHeight,
      cacheControl: bodyResponse.headers()["cache-control"],
    },
  };
}

async function fetchThumbnailStatus(
  page,
  fileId,
  thumbnailId,
  expectedStatus,
  role = "project-grantee",
) {
  const response = await page.request.get(
    `/assets/by-file-thumbnail/${fileId}/${thumbnailId}`,
  );
  const body = await response.body();
  expect(response.status()).toBe(expectedStatus);
  if (expectedStatus === 200) {
    expect(response.headers()["content-type"]).toMatch(/^image\//);
    expect(response.headers()["cache-control"]).toBe("private, no-store");
    expect(body.byteLength).toBeGreaterThan(0);
  }
  return {
    role,
    path: "/assets/by-file-thumbnail/<file-id>/<thumbnail-id>",
    status: response.status(),
    expectedStatus,
    contentType: response.headers()["content-type"] ?? null,
    byteLength: body.byteLength,
  };
}

test("organization project creation, dashboard listing and workspace", async ({
  page,
  baseURL,
}) => {
  test.setTimeout(5 * 60 * 1000);
  await mkdir(EVIDENCE, { recursive: true });

  const { pageErrors, consoleErrors } = collectErrors(page);
  const thumbnailResponses = recordFileThumbnailResponses(page);

  await page.goto("/", { waitUntil: "domcontentloaded" });
  await waitForDashboard(page);
  await openOrganizations(page);

  // The Organization Project surface is gated by both frontend flags.
  await expect(page.getByTestId("organization-projects-section")).toBeVisible();
  const initialProjects = await rpc(
    page.request,
    "get-logos-organization-projects",
  );
  expect(initialProjects.ok()).toBe(true);
  const initialProjectRows = await initialProjects.json();
  if (initialProjectRows.length === 0) {
    await expect(page.getByTestId("organization-projects-empty")).toBeVisible();
  } else {
    await expect(page.getByTestId("organization-projects-list")).toBeVisible();
  }

  // Create the Organization through the UI.
  const stamp = Date.now();
  const orgName = `P0-011C Org ${stamp}`;
  await page.getByTestId("create-organization-button").click();
  await page.getByTestId("organization-name-input").fill(orgName);
  await page.getByTestId("organization-name-input").press("Enter");
  const orgItem = page.locator('[data-testid="organization-item"]', {
    hasText: orgName,
  });
  await expect(orgItem).toHaveCount(1, { timeout: 20000 });
  const organizationId = await orgItem.getAttribute("data-organization-id");
  expect(organizationId).toMatch(/^[0-9a-f-]{36}$/);

  // Create the Organization Project through the UI.
  const projectName = `P0-011C Project ${stamp}`;
  await page.getByTestId("create-organization-project-button").click();
  await page.getByTestId("create-organization-project-form").waitFor();
  await expect(
    page.getByTestId("organization-project-organization-select"),
  ).toHaveValue(organizationId);
  await page.getByTestId("organization-project-name-input").fill(projectName);
  await page.getByTestId("organization-project-submit-button").click();

  // Success navigates to the new Project's files view.
  await page.waitForURL(/screen=dashboard-files/, { timeout: 30000 });
  const url = new URL(page.url());
  const projectId = url.searchParams.get("project-id");
  const teamId = url.searchParams.get("team-id");
  expect(projectId).toMatch(/^[0-9a-f-]{36}$/);
  await expect(page.getByTestId("project-title")).toHaveText(projectName);

  // Create a File and open the Workspace through the native flow.
  await page.getByTestId("new-file").click();
  await page.waitForURL(/screen=workspace/, { timeout: 60000 });
  await expect(page.getByTestId("viewport")).toBeVisible({ timeout: 60000 });
  await expect(page.getByTestId("workspace-toolbar")).toBeVisible();
  const workspaceUrl = page.url();
  const fileId = new URL(workspaceUrl).searchParams.get("file-id");
  expect(fileId).toMatch(/^[0-9a-f-]{36}$/);

  // Server agrees with the browser.
  const listed = await rpc(page.request, "get-logos-organization-projects");
  expect(listed.ok()).toBe(true);
  const rows = await listed.json();
  const row = rows.find((item) => item.id === projectId);
  expect(row).toBeTruthy();
  expect(row.organizationId).toBe(organizationId);
  expect(row.organizationName).toBe(orgName);
  expect(row.teamId).toBe(teamId);
  expect(row.fileCount).toBe(1);
  expect(row.isOwner).toBe(true);

  const fetched = await rpc(page.request, "get-project", { id: projectId });
  expect(fetched.ok()).toBe(true);
  const fetchedFile = await rpc(page.request, "get-file", { id: fileId });
  expect(fetchedFile.ok()).toBe(true);

  // The Project owner can read the grant list; the owner is the only grant.
  const grants = await rpc(
    page.request,
    "get-logos-organization-project-grants",
    { "project-id": projectId },
  );
  expect(grants.ok()).toBe(true);
  const grantRows = await grants.json();
  expect(grantRows.filter((g) => g.isOwner)).toHaveLength(1);

  // Dashboard listing survives a reload, and the access panel is read-only.
  await page.goto("/", { waitUntil: "domcontentloaded" });
  await waitForDashboard(page);
  await openOrganizations(page);
  const projectItem = page.locator(
    '[data-testid="organization-project-item"]',
    {
      hasText: projectName,
    },
  );
  await expect(projectItem).toHaveCount(1, { timeout: 20000 });
  await expect(projectItem).toContainText(orgName);
  await expect(projectItem).toContainText("1 file");
  await expect(projectItem.getByTestId("organization-project-role")).toHaveText(
    "Project owner",
  );

  await projectItem.getByTestId("organization-project-access-toggle").click();
  const panel = page.getByTestId("organization-project-access-panel");
  await expect(panel).toBeVisible();
  await expect(panel.getByTestId("organization-project-grant")).toHaveCount(1);
  // The owner manages access: the single owner row is editable and the
  // grant form is available.
  const ownerGrant = panel.locator(
    '[data-testid="organization-project-grant"][data-role="project-owner"]',
  );
  await expect(ownerGrant).toHaveCount(1);
  await expect(
    ownerGrant.getByTestId("organization-project-grant-role"),
  ).toBeVisible();
  await expect(
    panel.getByTestId("organization-project-grant-form"),
  ).toBeVisible();
  await expect(
    panel.getByTestId("organization-project-grant-email"),
  ).toBeVisible();

  await page.reload({ waitUntil: "domcontentloaded" });
  await waitForDashboard(page);
  await expect(
    page.locator('[data-testid="organization-project-item"]', {
      hasText: projectName,
    }),
  ).toHaveCount(1, { timeout: 20000 });

  // Open the Project from the dashboard list.
  await page
    .locator('[data-testid="organization-project-item"]', {
      hasText: projectName,
    })
    .getByTestId("organization-project-open")
    .click();
  await page.waitForURL(/screen=dashboard-files/, { timeout: 30000 });
  await expect(page.getByTestId("project-title")).toHaveText(projectName);
  const organizationThumbnail = await assertFileThumbnailLoaded(
    page,
    fileId,
    thumbnailResponses,
  );

  // Standalone Project navigation still works in the same Team.
  await page.getByTestId("projects-breadcrumb-link").click();
  const cards = page.getByTestId("project-cards").locator("article");
  await expect(cards.first()).toBeVisible({ timeout: 30000 });
  const drafts = page
    .getByTestId("project-cards")
    .locator("article", { hasText: "Drafts" });
  await expect(drafts).toHaveCount(1);
  await drafts.locator("h2").first().click();
  await page.waitForURL(/screen=dashboard-files/, { timeout: 30000 });
  // The default "Drafts" project renders its own title element.
  await expect(page.locator("#dashboard-drafts-title")).toBeVisible({
    timeout: 30000,
  });
  await expect(page.getByTestId("new-file")).toBeVisible();

  // Standalone Projects use the same File-scoped thumbnail route. A page
  // reload must fetch and render the thumbnail again.
  const standaloneFilesUrl = page.url();
  await page.getByTestId("new-file").click();
  await page.waitForURL(/screen=workspace/, { timeout: 60000 });
  await expect(page.getByTestId("viewport")).toBeVisible({ timeout: 60000 });
  const standaloneFileId = new URL(page.url()).searchParams.get("file-id");
  expect(standaloneFileId).toMatch(/^[0-9a-f-]{36}$/);

  await page.goto(standaloneFilesUrl, { waitUntil: "domcontentloaded" });
  await expect(page.locator("#dashboard-drafts-title")).toBeVisible({
    timeout: 30000,
  });
  const standaloneThumbnail = await assertFileThumbnailLoaded(
    page,
    standaloneFileId,
    thumbnailResponses,
  );

  await page.reload({ waitUntil: "domcontentloaded" });
  const refreshedThumbnail = await assertFileThumbnailLoaded(
    page,
    standaloneFileId,
    thumbnailResponses,
  );
  expect(refreshedThumbnail.thumbnailId).toBe(standaloneThumbnail.thumbnailId);
  expect(getFileThumbnailId(standaloneFileId)).toBe(
    standaloneThumbnail.thumbnailId,
  );

  await writeFile(
    join(EVIDENCE, "p0-011c-fixture.json"),
    JSON.stringify(
      { orgName, organizationId, projectName, projectId, teamId, fileId },
      null,
      2,
    ),
  );
  await writeFile(
    join(EVIDENCE, "p0-011c-created.json"),
    JSON.stringify({ rows, grantRows }, null, 2),
  );
  await writeFile(
    join(EVIDENCE, "thumbnail-delivery.json"),
    JSON.stringify(
      [
        organizationThumbnail.evidence,
        standaloneThumbnail.evidence,
        refreshedThumbnail.evidence,
      ],
      null,
      2,
    ),
  );

  expect(pageErrors).toEqual([]);
  expect(consoleErrors).toEqual([]);
});

test("owner manages Project access through the Access Panel", async ({
  page,
}) => {
  test.setTimeout(5 * 60 * 1000);
  const fixture = await createOrganizationProjectFixture(
    page,
    "P0-013-R2 Access",
  );
  const { projectId, projectName } = fixture;
  test.skip(!process.env.LOGOS_ORGANIZATIONS_DB, "database fixtures required");

  const grantState = () =>
    psql(
      `SELECT count(*), coalesce(bool_or(is_owner), false),
              coalesce(bool_or(is_admin), false),
              coalesce(bool_or(can_edit), false)
         FROM project_profile_rel ppr
         JOIN profile p ON p.id = ppr.profile_id
        WHERE ppr.project_id = ${sqlQuote(projectId)}
          AND p.email = ${sqlQuote(GRANTEE_EMAIL)}`,
    ).trim();

  await page.goto("/", { waitUntil: "domcontentloaded" });
  await waitForDashboard(page);
  await openOrganizations(page);

  const item = page.locator('[data-testid="organization-project-item"]', {
    hasText: projectName,
  });
  await expect(item).toHaveCount(1, { timeout: 20000 });
  await item.getByTestId("organization-project-access-toggle").click();
  const panel = page.getByTestId("organization-project-access-panel");
  await expect(panel).toBeVisible();

  // The last owner cannot remove itself. The server refuses and the panel
  // shows the reason.
  const ownerRow = panel.locator('[data-testid="organization-project-grant"]', {
    hasText: OWNER_NAME,
  });
  await expect(ownerRow).toHaveCount(1);
  await ownerRow.getByTestId("organization-project-grant-remove").click();
  await expect(
    panel.getByTestId("organization-project-grant-error"),
  ).toHaveText("The project must keep at least one owner.");
  expect(
    psql(
      `SELECT count(*) FROM project_profile_rel
        WHERE project_id = ${sqlQuote(projectId)} AND is_owner = true`,
    ).trim(),
  ).toBe("1");

  // Grant User B the editor role through the panel.
  await panel
    .getByTestId("organization-project-grant-email")
    .fill(GRANTEE_EMAIL);
  await panel
    .getByTestId("organization-project-grant-role-select")
    .selectOption("project-editor");
  await panel.getByTestId("organization-project-grant-add").click();

  const rowB = panel.locator('[data-testid="organization-project-grant"]', {
    hasText: GRANTEE_NAME,
  });
  await expect(rowB).toHaveCount(1, { timeout: 20000 });
  await expect(rowB).toHaveAttribute("data-role", "project-editor");
  expect(grantState()).toBe("1|f|f|t");

  // Change the role to viewer.
  await rowB
    .getByTestId("organization-project-grant-role")
    .selectOption("project-viewer");
  await expect(rowB).toHaveAttribute("data-role", "project-viewer", {
    timeout: 20000,
  });
  expect(grantState()).toBe("1|f|f|f");

  // A duplicate grant keeps exactly one row.
  await panel
    .getByTestId("organization-project-grant-email")
    .fill(GRANTEE_EMAIL);
  await panel
    .getByTestId("organization-project-grant-role-select")
    .selectOption("project-editor");
  await panel.getByTestId("organization-project-grant-add").click();
  await expect(rowB).toHaveAttribute("data-role", "project-editor", {
    timeout: 20000,
  });
  expect(grantState()).toBe("1|f|f|t");

  // Revoke through the panel.
  await rowB.getByTestId("organization-project-grant-remove").click();
  await expect(rowB).toHaveCount(0, { timeout: 20000 });
  expect(grantState()).toBe("0|f|f|f");

  // A repeated revocation through the command is a successful no-op.
  const repeated = await rpc(
    page.request,
    "delete-logos-organization-project-grant",
    { "project-id": projectId, email: GRANTEE_EMAIL },
  );
  expect(repeated.ok()).toBe(true);
  expect(grantState()).toBe("0|f|f|f");

  // An unknown email gets a clear validation message.
  await panel
    .getByTestId("organization-project-grant-email")
    .fill("nobody@example.com");
  await panel.getByTestId("organization-project-grant-add").click();
  await expect(
    panel.getByTestId("organization-project-grant-error"),
  ).toHaveText("No active profile uses that email.");

  await writeFile(
    join(EVIDENCE, "p0-011d-grant-panel.json"),
    JSON.stringify({ projectId, finalGrantState: grantState() }, null, 2),
  );
});

test("external grantee without Team membership opens the Workspace", async ({
  page,
  browser,
  baseURL,
}) => {
  test.setTimeout(5 * 60 * 1000);
  const fixture = await createOrganizationProjectFixture(
    page,
    "P0-013-R2 External Grant",
    { createFile: true },
  );
  const { projectId, projectName, teamId, fileId, organizationId } = fixture;
  test.skip(!process.env.LOGOS_ORGANIZATIONS_DB, "database fixtures required");
  const ownerThumbnailResponses = recordFileThumbnailResponses(page);
  await openOrganizationProjectFiles(page, projectName);
  const ownerThumbnail = await assertFileThumbnailLoaded(
    page,
    fileId,
    ownerThumbnailResponses,
  );

  // A second Organization references the same stored image. The read must be
  // scoped to each File so the grantee can render A without reading B.
  const otherFixture = await createOrganizationProjectFixture(
    page,
    "P0-013-R3 Other Organization",
    { createFile: true },
  );
  await openOrganizationProjectFiles(page, otherFixture.projectName);
  const otherThumbnail = await assertFileThumbnailLoaded(
    page,
    otherFixture.fileId,
    ownerThumbnailResponses,
  );
  const linkedRows = psql(
    `UPDATE file_thumbnail SET media_id = ${sqlQuote(ownerThumbnail.thumbnailId)}
      WHERE file_id = ${sqlQuote(otherFixture.fileId)}
        AND deleted_at IS NULL`,
  ).trim();
  expect(linkedRows).toMatch(/^UPDATE [1-9]\d*$/);
  expect(getFileThumbnailId(otherFixture.fileId)).toBe(
    ownerThumbnail.thumbnailId,
  );
  const forgedThumbnailId =
    otherThumbnail.thumbnailId === ownerThumbnail.thumbnailId
      ? randomUUID()
      : otherThumbnail.thumbnailId;

  // The shared synthetic grantee may carry Team links from earlier runs.
  // Clear this Project's Team membership so the test owns its starting state.
  psql(
    `DELETE FROM team_profile_rel
      WHERE team_id = ${sqlQuote(teamId)}
        AND profile_id = (SELECT id FROM profile
                           WHERE email = ${sqlQuote(GRANTEE_EMAIL)})`,
  );
  const initialMembership = psql(
    `SELECT count(*) FROM team_profile_rel tpr
       JOIN profile p ON p.id = tpr.profile_id
      WHERE tpr.team_id = ${sqlQuote(teamId)}
        AND p.email = ${sqlQuote(GRANTEE_EMAIL)}`,
  ).trim();
  expect(initialMembership).toBe("0");

  // The owner grants an explicit Project role to User B through the real
  // command. User B has no Team membership and no Organization membership.
  const grant = await rpc(
    page.request,
    "update-logos-organization-project-grant",
    {
      "project-id": projectId,
      email: GRANTEE_EMAIL,
      role: "project-editor",
    },
  );
  expect(grant.ok()).toBe(true);

  const contextB = await browser.newContext({
    baseURL,
    storageState: SECOND_STATE,
    viewport: { width: 1600, height: 1000 },
  });
  const pageB = await contextB.newPage();
  const errorsB = collectErrors(pageB);
  const granteeThumbnailResponses = recordFileThumbnailResponses(pageB);
  try {
    // Direct Project access must not grant the Team-scoped project listing.
    const teamList = await rpc(pageB.request, "get-projects", {
      "team-id": teamId,
    });
    expect(teamList.status()).toBe(404);

    // The explicit grant is enough to bootstrap the Team metadata.
    const team = await rpc(pageB.request, "get-team", { id: teamId });
    expect(team.ok()).toBe(true);
    const teamBody = await team.json();
    expect(teamBody.permissions.canEdit).toBe(false);
    expect(teamBody.permissions.isOwner).toBe(false);
    expect(teamBody.features).toBeTruthy();

    // No Team membership row was created.
    const membership = psql(
      `SELECT count(*) FROM team_profile_rel tpr
         JOIN profile p ON p.id = tpr.profile_id
        WHERE tpr.team_id = ${sqlQuote(teamId)}
          AND p.email = ${sqlQuote(GRANTEE_EMAIL)}`,
    ).trim();
    expect(membership).toBe("0");

    await pageB.goto("/", { waitUntil: "domcontentloaded" });
    await waitForDashboard(pageB);
    await openOrganizations(pageB);
    const item = pageB.locator('[data-testid="organization-project-item"]', {
      hasText: projectName,
    });
    await expect(item).toHaveCount(1, { timeout: 20000 });
    await expect(item.getByTestId("organization-project-role")).toHaveText(
      "Project editor",
    );
    // A grantee that is not an owner or admin sees no access panel.
    await expect(
      item.getByTestId("organization-project-access-toggle"),
    ).toHaveCount(0);

    // Open the Workspace through the granted Project.
    await item.getByTestId("organization-project-open").click();
    await pageB.waitForURL(/screen=dashboard-files/, { timeout: 30000 });
    const granteeThumbnail = await assertFileThumbnailLoaded(
      pageB,
      fileId,
      granteeThumbnailResponses,
      "direct-project-grantee",
    );
    expect(granteeThumbnail.thumbnailId).toBe(ownerThumbnail.thumbnailId);
    const ownerSharedThumbnail = await fetchThumbnailStatus(
      page,
      otherFixture.fileId,
      ownerThumbnail.thumbnailId,
      200,
      "owner",
    );
    const crossOrganizationDenied = await fetchThumbnailStatus(
      pageB,
      otherFixture.fileId,
      ownerThumbnail.thumbnailId,
      404,
    );
    const forgedAssociationDenied = await fetchThumbnailStatus(
      pageB,
      fileId,
      forgedThumbnailId,
      404,
    );
    const fileCard = pageB.locator('li[class*="grid-item"]').first();
    await expect(fileCard).toBeVisible({ timeout: 30000 });
    // File cards open on double click, exactly as for a native Team member.
    await fileCard.locator('[class*="grid-item-button"]').first().dblclick();
    await pageB.waitForURL(/screen=workspace/, { timeout: 60000 });
    try {
      await expect(pageB.getByTestId("viewport")).toBeVisible({
        timeout: 60000,
      });
    } catch (error) {
      await writeFile(
        join(EVIDENCE, "p0-011c-workspace-errors.json"),
        JSON.stringify({ url: pageB.url(), ...errorsB }, null, 2),
      );
      throw error;
    }
    await expect(pageB.getByTestId("workspace-toolbar")).toBeVisible();

    // Direct reads succeed for the grantee.
    expect((await rpc(pageB.request, "get-file", { id: fileId })).ok()).toBe(
      true,
    );

    // Revocation through the real command: the next navigation and read are
    // denied.
    const revoke = await rpc(
      page.request,
      "delete-logos-organization-project-grant",
      { "project-id": projectId, email: GRANTEE_EMAIL },
    );
    expect(revoke.ok()).toBe(true);
    const revokedThumbnailDenied = await fetchThumbnailStatus(
      pageB,
      fileId,
      ownerThumbnail.thumbnailId,
      404,
    );

    expect(
      (await rpc(pageB.request, "get-file", { id: fileId })).status(),
    ).toBe(404);
    expect(
      (await rpc(pageB.request, "get-team", { id: teamId })).status(),
    ).toBe(404);

    await pageB.goto("/", { waitUntil: "domcontentloaded" });
    await waitForDashboard(pageB);
    await openOrganizations(pageB);
    await expect(
      pageB.locator('[data-testid="organization-project-item"]', {
        hasText: projectName,
      }),
    ).toHaveCount(0, { timeout: 20000 });

    const listed = await rpc(pageB.request, "get-logos-organization-projects");
    const listedIds = (await listed.json()).map((row) => row.id);
    expect(listedIds).not.toContain(projectId);

    await writeFile(
      join(EVIDENCE, "p0-011c-external-grantee.json"),
      JSON.stringify(
        { organizationId, projectId, teamId, fileId, membership, teamBody },
        null,
        2,
      ),
    );
    await writeFile(
      join(EVIDENCE, "thumbnail-authorization.json"),
      JSON.stringify(
        [
          ownerThumbnail.evidence,
          otherThumbnail.evidence,
          {
            role: "owner",
            path: "/assets/by-file-thumbnail/<file-id>/<thumbnail-id>",
            status: ownerSharedThumbnail.status,
            expectedStatus: ownerSharedThumbnail.expectedStatus,
            byteLength: ownerSharedThumbnail.byteLength,
          },
          crossOrganizationDenied,
          forgedAssociationDenied,
          revokedThumbnailDenied,
        ],
        null,
        2,
      ),
    );
  } finally {
    await contextB.close();
  }

  expect(errorsB.pageErrors).toEqual([]);
  expect(errorsB.consoleErrors).toEqual([]);
});

test("Team member without a Project grant cannot reach the Project", async ({
  page,
  browser,
  baseURL,
}) => {
  test.setTimeout(5 * 60 * 1000);
  const fixture = await createOrganizationProjectFixture(
    page,
    "P0-013-R2 Team Scope",
  );
  const { projectId, projectName, teamId, organizationId } = fixture;
  test.skip(!process.env.LOGOS_ORGANIZATIONS_DB, "database fixtures required");

  // Fixture: User B joins the Team and the Organization as a plain member,
  // with no Project grant.
  psql(
    `DELETE FROM project_profile_rel ppr
       USING profile p
      WHERE ppr.profile_id = p.id
        AND ppr.project_id = ${sqlQuote(projectId)}
        AND p.email = ${sqlQuote(GRANTEE_EMAIL)}`,
  );
  psql(
    `INSERT INTO team_profile_rel (team_id, profile_id, is_owner, is_admin, can_edit)
     SELECT ${sqlQuote(teamId)}, p.id, false, false, false
       FROM profile p WHERE p.email = ${sqlQuote(GRANTEE_EMAIL)}
     ON CONFLICT DO NOTHING`,
  );
  psql(
    `INSERT INTO logos_organization_member
       (id, organization_id, profile_id, role, membership_status, created_at, modified_at)
     SELECT gen_random_uuid(), ${sqlQuote(organizationId)}, p.id,
            'organization-member', 'active', clock_timestamp(), clock_timestamp()
       FROM profile p WHERE p.email = ${sqlQuote(GRANTEE_EMAIL)}
     ON CONFLICT DO NOTHING`,
  );

  const contextB = await browser.newContext({
    baseURL,
    storageState: SECOND_STATE,
    viewport: { width: 1600, height: 1000 },
  });
  const pageB = await contextB.newPage();
  try {
    // Organization membership is visible, Project access is not.
    const orgs = await rpc(pageB.request, "get-logos-organizations");
    expect(orgs.ok()).toBe(true);
    expect((await orgs.json()).map((row) => row.id)).toContain(organizationId);

    expect(
      (await rpc(pageB.request, "get-project", { id: projectId })).status(),
    ).toBe(404);

    const teamProjects = await rpc(pageB.request, "get-projects", {
      "team-id": teamId,
    });
    expect(teamProjects.ok()).toBe(true);
    expect((await teamProjects.json()).map((row) => row.id)).not.toContain(
      projectId,
    );

    // The dashboard shows the Organization but no Organization Project.
    await pageB.goto("/", { waitUntil: "domcontentloaded" });
    await waitForDashboard(pageB);
    await openOrganizations(pageB);
    await expect(
      pageB.locator('[data-testid="organization-item"]', {
        hasText: fixture.orgName,
      }),
    ).toHaveCount(1);
    await expect(
      pageB.getByTestId("organization-projects-empty"),
    ).toBeVisible();
    await expect(
      pageB.locator('[data-testid="organization-project-item"]', {
        hasText: projectName,
      }),
    ).toHaveCount(0);
    // A plain member cannot create Organization Projects here.
    await expect(
      pageB.getByTestId("create-organization-project-button"),
    ).toHaveCount(0);
    // A Team member with Organization membership still cannot manage Project
    // access without a Project grant. The backend, not the UI, denies it.
    await expect(
      pageB.locator('[data-testid="organization-project-access-toggle"]'),
    ).toHaveCount(0);
    const deniedGrant = await rpc(
      pageB.request,
      "update-logos-organization-project-grant",
      {
        "project-id": projectId,
        email: GRANTEE_EMAIL,
        role: "project-owner",
      },
    );
    expect(deniedGrant.status()).toBe(404);
    const deniedRevoke = await rpc(
      pageB.request,
      "delete-logos-organization-project-grant",
      { "project-id": projectId, email: OWNER_EMAIL },
    );
    expect(deniedRevoke.status()).toBe(404);
    expect(
      psql(
        `SELECT count(*) FROM project_profile_rel ppr
           JOIN profile p ON p.id = ppr.profile_id
          WHERE ppr.project_id = ${sqlQuote(projectId)}
            AND p.email = ${sqlQuote(GRANTEE_EMAIL)}`,
      ).trim(),
    ).toBe("0");

    await writeFile(
      join(EVIDENCE, "p0-011c-team-member.json"),
      JSON.stringify({ organizationId, projectId, teamId }, null, 2),
    );
  } finally {
    await contextB.close();
  }
});

test("fresh login and Organization selection", async ({
  page,
  browser,
  baseURL,
}) => {
  test.setTimeout(3 * 60 * 1000);
  const email = process.env.LOGOS_ORGANIZATIONS_USER_A_EMAIL;
  const password = process.env.LOGOS_ORGANIZATIONS_USER_A_PASSWORD;
  test.skip(!email || !password, "normal-login credentials required");

  const fixture = await createOrganizationProjectFixture(
    page,
    "P0-013-R2 Login",
  );
  // A new context with no stored session: the login below is a real
  // password login against the isolated runtime.
  const context = await browser.newContext({
    baseURL,
    viewport: { width: 1600, height: 1000 },
  });
  const loginPage = await context.newPage();
  const errors = collectErrors(loginPage);
  try {
    await loginPage.goto("/?screen=auth-login", {
      waitUntil: "domcontentloaded",
    });
    await loginPage.getByLabel("Email").fill(email);
    await loginPage.getByLabel("Password").fill(password);
    await loginPage.getByRole("button", { name: "Continue" }).click();
    await loginPage.waitForURL(/screen=dashboard/, { timeout: 60000 });
    await waitForDashboard(loginPage);

    await openOrganizations(loginPage);
    await expect(
      loginPage.locator('[data-testid="organization-item"]', {
        hasText: fixture.orgName,
      }),
    ).toHaveCount(1, { timeout: 20000 });
    await expect(
      loginPage.locator('[data-testid="organization-project-item"]', {
        hasText: fixture.projectName,
      }),
    ).toHaveCount(1, { timeout: 20000 });

    // The session is a normal signed session backed by the database.
    const profile = await rpc(loginPage.request, "get-profile");
    expect(profile.ok()).toBe(true);
    expect((await profile.json()).email).toBe(email);

    await writeFile(
      join(EVIDENCE, "p0-011c-login.json"),
      JSON.stringify(
        {
          email,
          organizationId: fixture.organizationId,
          projectId: fixture.projectId,
        },
        null,
        2,
      ),
    );
  } finally {
    await context.close();
  }
  expect(errors.pageErrors).toEqual([]);
  expect(errors.consoleErrors, JSON.stringify(errors.httpErrors)).toEqual([]);
});

test("viewer grantee discovers and opens the granted Project", async ({
  page,
  browser,
  baseURL,
}) => {
  test.setTimeout(5 * 60 * 1000);
  const fixture = await createOrganizationProjectFixture(
    page,
    "P0-013-R2 Viewer",
    { createFile: true },
  );
  const { projectId, projectName, teamId } = fixture;
  test.skip(!process.env.LOGOS_ORGANIZATIONS_DB, "database fixtures required");

  // The owner grants the viewer role through the real command.
  const grant = await rpc(
    page.request,
    "update-logos-organization-project-grant",
    {
      "project-id": projectId,
      email: GRANTEE_EMAIL,
      role: "project-viewer",
    },
  );
  expect(grant.ok()).toBe(true);
  expect(
    psql(
      `SELECT is_owner, is_admin, can_edit
         FROM project_profile_rel ppr
         JOIN profile p ON p.id = ppr.profile_id
        WHERE ppr.project_id = ${sqlQuote(projectId)}
          AND p.email = ${sqlQuote(GRANTEE_EMAIL)}`,
    ).trim(),
  ).toBe("f|f|f");

  const contextB = await browser.newContext({
    baseURL,
    storageState: SECOND_STATE,
    viewport: { width: 1600, height: 1000 },
  });
  const pageB = await contextB.newPage();
  const errorsB = collectErrors(pageB);
  try {
    // Discovery through the Organization listing.
    const listed = await rpc(
      pageB.request,
      "get-logos-organization-projects",
      {},
    );
    expect(listed.ok()).toBe(true);
    const rows = await listed.json();
    const row = rows.find((item) => item.id === projectId);
    expect(row).toBeTruthy();
    expect(row.isOwner).toBe(false);
    expect(row.isAdmin).toBe(false);
    expect(row.canEdit).toBe(false);

    // Discovery through the flat listing, with no Team membership.
    const all = await rpc(pageB.request, "get-all-projects", {});
    expect(all.ok()).toBe(true);
    expect((await all.json()).map((item) => item.id)).toContain(projectId);

    await pageB.goto("/", { waitUntil: "domcontentloaded" });
    await waitForDashboard(pageB);
    await openOrganizations(pageB);
    const item = pageB.locator('[data-testid="organization-project-item"]', {
      hasText: projectName,
    });
    await expect(item).toHaveCount(1, { timeout: 20000 });
    await expect(item.getByTestId("organization-project-role")).toHaveText(
      "Project viewer",
    );
    await expect(
      item.getByTestId("organization-project-access-toggle"),
    ).toHaveCount(0);

    // The files view opens read-only: no create-file control.
    await item.getByTestId("organization-project-open").click();
    await pageB.waitForURL(/screen=dashboard-files/, { timeout: 30000 });
    const fileCard = pageB.locator('li[class*="grid-item"]').first();
    await expect(fileCard).toBeVisible({ timeout: 30000 });
    await expect(pageB.getByTestId("new-file")).toHaveCount(0);

    // The viewer opens the File in the Workspace.
    await fileCard.locator('[class*="grid-item-button"]').first().dblclick();
    await pageB.waitForURL(/screen=workspace/, { timeout: 60000 });
    await expect(pageB.getByTestId("viewport")).toBeVisible({
      timeout: 60000,
    });

    // The viewer cannot manage grants or edit content.
    expect(
      (
        await rpc(pageB.request, "get-logos-organization-project-grants", {
          "project-id": projectId,
        })
      ).status(),
    ).toBe(404);
    expect(
      (
        await rpc(pageB.request, "create-file", {
          "project-id": projectId,
          name: "viewer-denied",
        })
      ).status(),
    ).toBe(404);

    await writeFile(
      join(EVIDENCE, "p0-011e-viewer.json"),
      JSON.stringify({ projectId, teamId, row }, null, 2),
    );
  } finally {
    await contextB.close();
  }

  // Revocation removes discovery for the viewer.
  const revoke = await rpc(
    page.request,
    "delete-logos-organization-project-grant",
    { "project-id": projectId, email: GRANTEE_EMAIL },
  );
  expect(revoke.ok()).toBe(true);
  expect(errorsB.pageErrors).toEqual([]);
});

test("owner manages the Organization member directory", async ({ page }) => {
  test.setTimeout(5 * 60 * 1000);
  const fixture = await createOrganizationProjectFixture(
    page,
    "P0-013-R2 Picker",
  );
  const { organizationId } = fixture;
  test.skip(!process.env.LOGOS_ORGANIZATIONS_DB, "database fixtures required");

  const memberState = (email) =>
    psql(
      `SELECT role || '|' || membership_status
         FROM logos_organization_member m
         JOIN profile p ON p.id = m.profile_id
        WHERE m.organization_id = ${sqlQuote(organizationId)}
          AND p.email = ${sqlQuote(email)}`,
    ).trim();

  await page.goto("/", { waitUntil: "domcontentloaded" });
  await waitForDashboard(page);
  await openOrganizations(page);

  const orgItem = page.locator('[data-testid="organization-item"]', {
    hasText: fixture.orgName,
  });
  await expect(orgItem).toHaveCount(1, { timeout: 20000 });
  await orgItem.getByTestId("organization-members-toggle").click();
  const panel = orgItem.getByTestId("organization-members-panel");
  await expect(panel).toBeVisible();

  // The owner cannot remove itself.
  const ownerRow = panel.locator('[data-testid="organization-member"]', {
    hasText: OWNER_NAME,
  });
  await expect(ownerRow).toHaveCount(1);
  await expect(ownerRow).toHaveAttribute("data-role", "organization-owner");
  await expect(ownerRow.getByTestId("organization-member-remove")).toHaveCount(
    0,
  );

  // The last active owner cannot demote itself.
  await ownerRow
    .getByTestId("organization-member-role")
    .selectOption("organization-admin");
  await expect(panel.getByTestId("organization-member-error")).toHaveText(
    "The organization must keep at least one active owner.",
  );
  expect(memberState(OWNER_EMAIL)).toBe("organization-owner|active");

  // Add User B as a plain member.
  await panel.getByTestId("organization-member-email").fill(GRANTEE_EMAIL);
  await panel
    .getByTestId("organization-member-role-select")
    .selectOption("organization-member");
  await panel.getByTestId("organization-member-add").click();

  const rowB = panel.locator('[data-testid="organization-member"]', {
    hasText: GRANTEE_NAME,
  });
  await expect(rowB).toHaveCount(1, { timeout: 20000 });
  await expect(rowB).toHaveAttribute("data-role", "organization-member");
  expect(memberState(GRANTEE_EMAIL)).toBe("organization-member|active");

  // Change the role to admin.
  await rowB
    .getByTestId("organization-member-role")
    .selectOption("organization-admin");
  await expect(rowB).toHaveAttribute("data-role", "organization-admin", {
    timeout: 20000,
  });
  expect(memberState(GRANTEE_EMAIL)).toBe("organization-admin|active");

  // Remove the membership; the row records the removed state.
  await rowB.getByTestId("organization-member-remove").click();
  await expect(rowB).toHaveAttribute("data-status", "removed", {
    timeout: 20000,
  });
  expect(memberState(GRANTEE_EMAIL)).toBe("organization-admin|removed");

  // Re-adding the removed profile reactivates it as a member.
  await panel.getByTestId("organization-member-email").fill(GRANTEE_EMAIL);
  await panel
    .getByTestId("organization-member-role-select")
    .selectOption("organization-member");
  await panel.getByTestId("organization-member-add").click();
  await expect(rowB).toHaveAttribute("data-status", "active", {
    timeout: 20000,
  });
  expect(memberState(GRANTEE_EMAIL)).toBe("organization-member|active");

  await writeFile(
    join(EVIDENCE, "p0-011e-members.json"),
    JSON.stringify(
      { organizationId, memberB: memberState(GRANTEE_EMAIL) },
      null,
      2,
    ),
  );
});

test("Project grant can be chosen from the Organization directory", async ({
  page,
}) => {
  test.setTimeout(5 * 60 * 1000);
  const fixture = await createOrganizationProjectFixture(
    page,
    "P0-013-R2 Picker",
  );
  const { projectId, projectName } = fixture;
  test.skip(!process.env.LOGOS_ORGANIZATIONS_DB, "database fixtures required");

  await page.goto("/", { waitUntil: "domcontentloaded" });
  await waitForDashboard(page);
  await openOrganizations(page);

  const orgItem = page.locator('[data-testid="organization-item"]', {
    hasText: fixture.orgName,
  });
  await orgItem.getByTestId("organization-members-toggle").click();
  await orgItem.getByTestId("organization-member-email").fill(GRANTEE_EMAIL);
  await orgItem
    .getByTestId("organization-member-role-select")
    .selectOption("organization-member");
  await orgItem.getByTestId("organization-member-add").click();
  await expect(
    orgItem.locator(
      `[data-testid="organization-member"][data-email="${GRANTEE_EMAIL}"]`,
    ),
  ).toHaveCount(1);

  const item = page.locator('[data-testid="organization-project-item"]', {
    hasText: projectName,
  });
  await expect(item).toHaveCount(1, { timeout: 20000 });
  await item.getByTestId("organization-project-access-toggle").click();
  const panel = page.getByTestId("organization-project-access-panel");
  await expect(panel).toBeVisible();

  // The picker lists the Organization members added by the directory test.
  const picker = panel.getByTestId("organization-project-grant-member-select");
  await expect(picker).toBeVisible();
  await picker.selectOption(GRANTEE_EMAIL);
  await expect(
    panel.getByTestId("organization-project-grant-email"),
  ).toHaveValue(GRANTEE_EMAIL);
  await panel
    .getByTestId("organization-project-grant-role-select")
    .selectOption("project-editor");
  await panel.getByTestId("organization-project-grant-add").click();

  const rowB = panel.locator('[data-testid="organization-project-grant"]', {
    hasText: GRANTEE_NAME,
  });
  await expect(rowB).toHaveCount(1, { timeout: 20000 });
  await expect(rowB).toHaveAttribute("data-role", "project-editor");

  // Organization membership alone still grants no content access: the grant
  // row is the only source, and revoking it removes access.
  await rowB.getByTestId("organization-project-grant-remove").click();
  await expect(rowB).toHaveCount(0, { timeout: 20000 });
  expect(
    psql(
      `SELECT count(*) FROM project_profile_rel ppr
         JOIN profile p ON p.id = ppr.profile_id
        WHERE ppr.project_id = ${sqlQuote(projectId)}
          AND p.email = ${sqlQuote(GRANTEE_EMAIL)}`,
    ).trim(),
  ).toBe("0");

  await writeFile(
    join(EVIDENCE, "p0-011e-directory-grant.json"),
    JSON.stringify({ projectId }, null, 2),
  );
});

test("feature flag OFF hides the Organization surface", async ({ page }) => {
  test.setTimeout(3 * 60 * 1000);
  await page.goto("/", { waitUntil: "domcontentloaded" });
  await page.getByTestId("dashboard-header").waitFor({ timeout: 40000 });

  const configResponse = await page.request.get(
    "/js/config.js?version=develop",
  );
  const config = await configResponse.text();
  const disabled = config
    .replace(/\s*enable-logos-organizations\b/, "")
    .replace(/\s*enable-logos-organization-projects\b/, "");
  expect(disabled).not.toContain("enable-logos-organizations");

  await page.route("**/js/config.js*", (route) =>
    route.fulfill({
      status: 200,
      contentType: "application/javascript; charset=utf-8",
      body: disabled,
    }),
  );
  await page.goto("/", { waitUntil: "domcontentloaded" });
  await page.getByTestId("dashboard-header").waitFor({ timeout: 40000 });
  await expect(page.getByTestId("organizations-link-sidebar")).toHaveCount(0);
  await page.unroute("**/js/config.js*");

  if (FLAG_OFF_ORIGIN) {
    // A second runtime started with the Logos flags off: the backend refuses
    // the Organization Project commands outright.
    const response = await page.request.post(
      `${FLAG_OFF_ORIGIN}/api/rpc/command/get-logos-organization-projects`,
      { data: {}, headers: { accept: "application/json" } },
    );
    expect(response.status()).toBe(400);
    expect((await response.json()).code).toBe("feature-disabled");
  }
});
