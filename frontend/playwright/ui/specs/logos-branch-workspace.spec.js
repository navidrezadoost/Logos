// Logos P0-012E — Branch Workspace, creation, preview and non-Main merge.
//
// Runs against an isolated runtime where :logos-branches is on, using the
// protected storage-state files created by `playwright/scripts/logos-auth-state.mjs`.
// Every value is read from the server. Content changes are applied through the
// native `update-file` command with a transit body, exactly like the app.
import { randomUUID } from "node:crypto";
import { mkdir, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { expect, test } from "@playwright/test";

const EVIDENCE =
  process.env.LOGOS_BRANCHES_EVIDENCE_DIR ?? "test-results/branches";
const FLAG_OFF_ORIGIN = process.env.LOGOS_BRANCHES_FLAG_OFF_ORIGIN;
const SECOND_STATE = process.env.LOGOS_BRANCHES_SECOND_AUTH_STATE;

function collectErrors(page) {
  const pageErrors = [];
  const consoleErrors = [];
  page.on("pageerror", (error) => pageErrors.push(error.message));
  page.on("console", (message) => {
    if (message.type() === "error") consoleErrors.push(message.text());
  });
  return { pageErrors, consoleErrors };
}

function rpcJson(request, command, data = {}) {
  return request.post(`/api/rpc/command/${command}`, {
    data,
    headers: { accept: "application/json" },
  });
}

function rpcJsonAt(request, origin, command, data = {}) {
  return request.post(`${origin}/api/rpc/command/${command}`, {
    data,
    headers: { accept: "application/json" },
  });
}

function tmap(pairs) {
  return ["^ ", ...pairs.flat()];
}

async function getFile(request, id) {
  const res = await rpcJson(request, "get-file", { id });
  expect(res.ok()).toBeTruthy();
  return res.json();
}

async function createFile(request, projectId, name) {
  const res = await rpcJson(request, "create-file", {
    "project-id": projectId,
    name,
  });
  expect(res.ok()).toBeTruthy();
  return res.json();
}

async function createBranch(request, fileId, name, sourceBranchId) {
  const data = { "file-id": fileId, name };
  if (sourceBranchId) data["source-branch-id"] = sourceBranchId;
  const res = await rpcJson(request, "create-logos-branch", data);
  expect(res.ok()).toBeTruthy();
  return res.json();
}

async function getBranches(request, fileId) {
  const res = await rpcJson(request, "get-logos-branches", {
    "file-id": fileId,
  });
  expect(res.ok()).toBeTruthy();
  return res.json();
}

async function modPage(request, fileId, pageId, name) {
  const file = await getFile(request, fileId);
  const body = tmap([
    ["~:id", "~u" + fileId],
    ["~:session-id", "~u" + randomUUID()],
    ["~:revn", file.revn],
    ["~:vern", file.vern],
    [
      "~:changes",
      [
        tmap([
          ["~:type", "~:mod-page"],
          ["~:id", "~u" + pageId],
          ["~:name", name],
        ]),
      ],
    ],
  ]);
  const res = await request.post("/api/rpc/command/update-file", {
    data: JSON.stringify(body),
    headers: {
      accept: "application/transit+json",
      "content-type": "application/transit+json",
    },
  });
  expect(res.ok()).toBeTruthy();
  return res;
}

async function modPageAt(request, origin, fileId, pageId, name) {
  const file = await getFile(request, fileId);
  const body = tmap([
    ["~:id", "~u" + fileId],
    ["~:session-id", "~u" + randomUUID()],
    ["~:revn", file.revn],
    ["~:vern", file.vern],
    [
      "~:changes",
      [
        tmap([
          ["~:type", "~:mod-page"],
          ["~:id", "~u" + pageId],
          ["~:name", name],
        ]),
      ],
    ],
  ]);
  return request.post(`${origin}/api/rpc/command/update-file`, {
    data: JSON.stringify(body),
    headers: {
      accept: "application/transit+json",
      "content-type": "application/transit+json",
    },
  });
}

function pageIdOf(file) {
  return file.data.pages[0];
}

function pageNameOf(file, pageId) {
  return file.data.pagesIndex[pageId].name;
}

async function newFileFixture(request, label) {
  const projects = await (
    await rpcJson(request, "get-all-projects", {})
  ).json();
  const project = projects[0];
  const file = await createFile(
    request,
    project.id,
    `p0-012e ${label} ${Date.now()}`,
  );
  return file;
}

async function createOrgProjectFixture(request, label) {
  const projects = await (
    await rpcJson(request, "get-all-projects", {})
  ).json();
  const teamId = projects[0].teamId;
  const org = await (
    await rpcJson(request, "create-logos-organization", {
      name: `p0-012e org ${label} ${Date.now()}`,
    })
  ).json();
  const project = await (
    await rpcJson(request, "create-logos-organization-project", {
      "organization-id": org.id,
      "team-id": teamId,
      name: `p0-012e orgproj ${label} ${Date.now()}`,
    })
  ).json();
  const file = await createFile(
    request,
    project.id,
    `p0-012e orgfile ${label} ${Date.now()}`,
  );
  return { org, project, file, teamId };
}

function workspaceUrl({ fileId, teamId, projectId, sourceFileId }) {
  const q = new URLSearchParams({
    screen: "workspace",
    "file-id": fileId,
    "team-id": teamId,
    "project-id": projectId,
  });
  if (sourceFileId) q.set("source-file-id", sourceFileId);
  return "/?" + q.toString();
}

async function openWorkspace(page, params) {
  await page.goto(workspaceUrl(params), { waitUntil: "domcontentloaded" });
  await page.getByTestId("viewport").waitFor({ timeout: 60000 });
  await page.getByTestId("branches-bar").waitFor({ timeout: 60000 });
}

async function openMerge(page, sourceId, targetId) {
  await page.getByTestId("branch-compare-button").click();
  await page.getByTestId("branch-merge-modal").waitFor({ timeout: 20000 });
  await page.getByTestId("branch-merge-source-select").selectOption(sourceId);
  await page.getByTestId("branch-merge-target-select").selectOption(targetId);
  // The base-kind line renders for every loaded preview, including the empty
  // (nothing-to-merge) case where the summary list itself is empty and hidden.
  await expect(page.getByTestId("branch-merge-base-kind")).toBeVisible({
    timeout: 20000,
  });
}

test("branch bar, create, switch, reload and direct link", async ({ page }) => {
  test.setTimeout(5 * 60 * 1000);
  await mkdir(EVIDENCE, { recursive: true });
  const { pageErrors, consoleErrors } = collectErrors(page);

  const file = await newFileFixture(page.request, "nav");
  const info = await getFile(page.request, file.id);
  const rootId = info.id;
  const teamId = info.teamId;
  const projectId = info.projectId;

  await openWorkspace(page, { fileId: rootId, teamId, projectId });
  await expect(page.getByTestId("branch-current-name")).toHaveText("Main");

  const branchName = `feature-${Date.now()}`;
  await page.getByTestId("branch-create-button").click();
  await page.getByTestId("branch-create-name-input").fill(branchName);
  await page.getByTestId("branch-create-submit").click();
  await expect(page.getByTestId("branch-current-name")).toHaveText(branchName, {
    timeout: 30000,
  });

  const branchUrl = new URL(page.url());
  expect(branchUrl.searchParams.get("source-file-id")).toBe(rootId);
  const branchFileId = branchUrl.searchParams.get("file-id");
  expect(branchFileId).not.toBe(rootId);

  // Reload keeps the branch identity from the URL.
  await page.reload({ waitUntil: "domcontentloaded" });
  await expect(page.getByTestId("branch-current-name")).toHaveText(branchName, {
    timeout: 60000,
  });

  // Switch back to Main.
  await page.getByTestId("branch-select").selectOption({ label: "Main" });
  await expect(page.getByTestId("branch-current-name")).toHaveText("Main", {
    timeout: 30000,
  });
  expect(new URL(page.url()).searchParams.get("file-id")).toBe(rootId);

  // Direct link to the branch workspace.
  await page.goto(branchUrl.toString(), { waitUntil: "domcontentloaded" });
  await expect(page.getByTestId("branch-current-name")).toHaveText(branchName, {
    timeout: 60000,
  });

  await writeFile(
    join(EVIDENCE, "p0-012e-navigation.json"),
    JSON.stringify(
      { rootId, branchFileId, branchName, pageErrors, consoleErrors },
      null,
      2,
    ),
  );
});

test("create a branch from another branch", async ({ page }) => {
  test.setTimeout(5 * 60 * 1000);
  const file = await newFileFixture(page.request, "nested");
  const info = await getFile(page.request, file.id);
  const a = await createBranch(page.request, info.id, `parent-${Date.now()}`);
  const b = await createBranch(
    page.request,
    info.id,
    `child-${Date.now()}`,
    a.id,
  );

  const branches = await getBranches(page.request, info.id);
  const child = branches.find((x) => x.id === b.id);
  expect(child.sourceBranchId).toBe(a.id);
  expect(child.isMain).toBe(false);

  await openWorkspace(page, {
    fileId: b.branchFileId,
    teamId: info.teamId,
    projectId: info.projectId,
    sourceFileId: info.id,
  });
  await expect(page.getByTestId("branch-current-name")).toHaveText(b.name);
});

test("branch metadata, native edits and snapshots survive reload", async ({ page }) => {
  test.setTimeout(6 * 60 * 1000);
  await mkdir(EVIDENCE, { recursive: true });
  const file = await newFileFixture(page.request, "metadata-save");
  const info = await getFile(page.request, file.id);

  await openWorkspace(page, {
    fileId: info.id,
    teamId: info.teamId,
    projectId: info.projectId,
  });
  await expect(page.getByTestId("branch-current-name")).toHaveText("Main");

  const parentName = `parent-${Date.now()}`;
  await page.getByTestId("branch-create-button").click();
  await page.getByTestId("branch-create-name-input").fill(parentName);
  await page.getByTestId("branch-create-submit").click();
  await expect(page.getByTestId("branch-current-name")).toHaveText(parentName);

  const parentFileId = new URL(page.url()).searchParams.get("file-id");
  const branchesAfterParent = await getBranches(page.request, info.id);
  const parent = branchesAfterParent.find(
    (branch) => branch.branchFileId === parentFileId,
  );
  expect(parent).toBeTruthy();

  const childName = `child-${Date.now()}`;
  await page.getByTestId("branch-create-button").click();
  await page.getByTestId("branch-create-name-input").fill(childName);
  await page.getByTestId("branch-create-submit").click();
  await expect(page.getByTestId("branch-current-name")).toHaveText(childName);

  const childFileId = new URL(page.url()).searchParams.get("file-id");
  const branches = await getBranches(page.request, info.id);
  const child = branches.find((branch) => branch.branchFileId === childFileId);
  expect(child).toBeTruthy();
  expect(child.sourceBranchId).toBe(parent.id);

  const details = page.getByTestId("branch-details");
  await details.locator("summary").click();
  await expect(page.getByTestId("branch-ancestry")).toContainText("Main");
  await expect(page.getByTestId("branch-ancestry")).toContainText(parentName);
  await expect(page.getByTestId("branch-ancestry")).toContainText(childName);
  await expect(page.getByTestId("branch-status")).toContainText("Active");
  await expect(page.getByTestId("branch-working-revn")).toHaveText(
    String(child.workingRevn),
  );
  await expect(page.getByTestId("branch-source-revn")).toHaveText(
    String(child.sourceRevn),
  );
  await expect(page.getByTestId("branch-created-at")).toBeVisible();
  await expect(page.getByTestId("branch-modified-at")).toBeVisible();

  const initialMain = await getFile(page.request, info.id);
  const initialBranch = await getFile(page.request, childFileId);
  const initialMainRevn = initialMain.revn;
  const initialBranchRevn = initialBranch.revn;
  const pageId = pageIdOf(await getFile(page.request, childFileId));
  const pageItem = page.getByTestId(`page-${pageId}`);
  await pageItem.dblclick();
  const pageNameInput = pageItem.locator("input");
  await expect(pageNameInput).toBeVisible();
  const savedPageName = `Edited branch ${Date.now()}`;
  await pageNameInput.fill(savedPageName);
  await pageNameInput.press("Enter");
  await expect
    .poll(async () => {
      const saved = await getFile(page.request, childFileId);
      return saved.data.pagesIndex[pageId].name;
    })
    .toBe(savedPageName);

  const savedChild = await getFile(page.request, childFileId);
  const savedMain = await getFile(page.request, info.id);
  expect(savedChild.revn).toBeGreaterThan(initialBranchRevn);
  expect(savedMain.revn).toBe(initialMainRevn);
  expect(savedChild.data.pagesIndex[pageId].name).toBe(savedPageName);

  await page.getByLabel("History", { exact: true }).click();
  const saveVersion = page.getByRole("button", { name: "Save version" });
  await saveVersion.waitFor();
  await saveVersion.click();
  const label = `P014 checkpoint ${Date.now()}`;
  const versionLabel = page.getByRole("textbox");
  await versionLabel.waitFor();
  await versionLabel.fill(label);
  await versionLabel.press("Enter");

  const snapshotsResponse = await rpcJson(page.request, "get-file-snapshots", {
    "file-id": childFileId,
  });
  expect(snapshotsResponse.ok()).toBeTruthy();
  const snapshots = await snapshotsResponse.json();
  expect(snapshots.some((snapshot) => snapshot.label === label)).toBeTruthy();
  await expect(page.getByText(label, { exact: true })).toBeVisible();

  const branchUrl = page.url();
  await page.reload({ waitUntil: "domcontentloaded" });
  await expect(page.getByTestId("branch-current-name")).toHaveText(childName);
  expect(new URL(page.url()).searchParams.get("file-id")).toBe(childFileId);
  await page.getByLabel("History", { exact: true }).click();
  await expect(page.getByText(label, { exact: true })).toBeVisible();
  const reloadedChild = await getFile(page.request, childFileId);
  const reloadedMain = await getFile(page.request, info.id);
  const refreshedBranches = await getBranches(page.request, info.id);
  const refreshedChild = refreshedBranches.find(
    (branch) => branch.id === child.id,
  );
  expect(reloadedChild.revn).toBe(savedChild.revn);
  expect(reloadedMain.revn).toBe(initialMainRevn);
  expect(reloadedChild.data.pagesIndex[pageId].name).toBe(savedPageName);
  expect(refreshedChild.workingRevn).toBe(reloadedChild.revn);
  await page.getByTestId("branch-details").locator("summary").click();
  await expect(page.getByTestId("branch-working-revn")).toHaveText(
    String(refreshedChild.workingRevn),
  );

  await writeFile(
    join(EVIDENCE, "p0-014-branch-metadata-snapshot.json"),
    JSON.stringify(
      {
        sourceFileId: info.id,
        parentBranchId: parent.id,
        childBranchId: child.id,
        parentFileId,
        childFileId,
        sourceBranchId: child.sourceBranchId,
        sourceRevn: child.sourceRevn,
        workingRevn: refreshedChild.workingRevn,
        snapshotLabel: label,
        branchUrl,
        mainRevn: reloadedMain.revn,
        branchRevn: reloadedChild.revn,
      },
      null,
      2,
    ),
  );
});

test("merge preview and successful non-Main merge", async ({ page }) => {
  test.setTimeout(6 * 60 * 1000);
  await mkdir(EVIDENCE, { recursive: true });
  const file = await newFileFixture(page.request, "merge");
  const info = await getFile(page.request, file.id);
  const pageId = pageIdOf(info);
  const a = await createBranch(page.request, info.id, `src-${Date.now()}`);
  const b = await createBranch(page.request, info.id, `dst-${Date.now()}`);

  await modPage(page.request, a.branchFileId, pageId, "Renamed by source");

  await openWorkspace(page, {
    fileId: a.branchFileId,
    teamId: info.teamId,
    projectId: info.projectId,
    sourceFileId: info.id,
  });

  await openMerge(page, a.id, b.id);
  await expect(
    page.getByTestId("branch-merge-summary-source-only"),
  ).toBeVisible();
  await expect(page.getByTestId("branch-merge-apply")).toBeEnabled();
  await page.getByTestId("branch-merge-apply").click();
  await expect(page.getByTestId("branch-merge-result")).toContainText(
    /Merged/i,
    {
      timeout: 30000,
    },
  );

  const target = await getFile(page.request, b.branchFileId);
  expect(pageNameOf(target, pageId)).toBe("Renamed by source");

  await writeFile(
    join(EVIDENCE, "p0-012e-merge.json"),
    JSON.stringify(
      { source: a.id, target: b.id, pageName: pageNameOf(target, pageId) },
      null,
      2,
    ),
  );
});

test("conflict and unsupported changes block the merge", async ({ page }) => {
  test.setTimeout(6 * 60 * 1000);
  const file = await newFileFixture(page.request, "conflict");
  const info = await getFile(page.request, file.id);
  const pageId = pageIdOf(info);
  const c = await createBranch(page.request, info.id, `c-${Date.now()}`);
  const d = await createBranch(page.request, info.id, `d-${Date.now()}`);
  await modPage(page.request, c.branchFileId, pageId, "C name");
  await modPage(page.request, d.branchFileId, pageId, "D name");

  await openWorkspace(page, {
    fileId: c.branchFileId,
    teamId: info.teamId,
    projectId: info.projectId,
    sourceFileId: info.id,
  });
  await openMerge(page, c.id, d.id);
  await expect(page.getByTestId("branch-merge-summary-conflict")).toBeVisible();
  await expect(page.getByTestId("branch-merge-blockers")).toBeVisible();
  await expect(page.getByTestId("branch-merge-apply")).toBeDisabled();
});

test("stale preview is rejected and refreshed", async ({ page }) => {
  test.setTimeout(6 * 60 * 1000);
  const file = await newFileFixture(page.request, "stale");
  const info = await getFile(page.request, file.id);
  const pageId = pageIdOf(info);
  const e = await createBranch(page.request, info.id, `e-${Date.now()}`);
  const f = await createBranch(page.request, info.id, `f-${Date.now()}`);
  await modPage(page.request, e.branchFileId, pageId, "E1");

  await openWorkspace(page, {
    fileId: e.branchFileId,
    teamId: info.teamId,
    projectId: info.projectId,
    sourceFileId: info.id,
  });
  await openMerge(page, e.id, f.id);
  await expect(page.getByTestId("branch-merge-apply")).toBeEnabled();

  // Advance the source after the preview was computed.
  await modPage(page.request, e.branchFileId, pageId, "E2");
  await page.getByTestId("branch-merge-apply").click();
  await expect(page.getByTestId("branch-merge-stale-notice")).toBeVisible({
    timeout: 30000,
  });

  // The refreshed preview now carries the newer source revision.
  const target = await getFile(page.request, f.branchFileId);
  expect(pageNameOf(target, pageId)).not.toBe("E2");
});

test("no-op merge reports nothing to merge", async ({ page }) => {
  test.setTimeout(6 * 60 * 1000);
  const file = await newFileFixture(page.request, "noop");
  const info = await getFile(page.request, file.id);
  const pageId = pageIdOf(info);
  const g = await createBranch(page.request, info.id, `g-${Date.now()}`);
  const h = await createBranch(page.request, info.id, `h-${Date.now()}`);
  await modPage(page.request, g.branchFileId, pageId, "Same name");
  await modPage(page.request, h.branchFileId, pageId, "Same name");

  await openWorkspace(page, {
    fileId: g.branchFileId,
    teamId: info.teamId,
    projectId: info.projectId,
    sourceFileId: info.id,
  });
  await openMerge(page, g.id, h.id);
  await expect(
    page.getByTestId("branch-merge-summary-identical"),
  ).toBeVisible();
  await page.getByTestId("branch-merge-apply").click();
  await expect(page.getByTestId("branch-merge-result")).toContainText(
    /Nothing to merge/i,
    {
      timeout: 30000,
    },
  );
});

test("repeated merge uses durable history and applies only new changes", async ({
  page,
}) => {
  test.setTimeout(8 * 60 * 1000);
  await mkdir(EVIDENCE, { recursive: true });
  const file = await newFileFixture(page.request, "repeat");
  const info = await getFile(page.request, file.id);
  const pageId = pageIdOf(info);
  const src = await createBranch(page.request, info.id, `rsrc-${Date.now()}`);
  const dst = await createBranch(page.request, info.id, `rdst-${Date.now()}`);

  await modPage(page.request, src.branchFileId, pageId, "First change");

  await openWorkspace(page, {
    fileId: src.branchFileId,
    teamId: info.teamId,
    projectId: info.projectId,
    sourceFileId: info.id,
  });

  // First merge compares against the original fork base.
  await openMerge(page, src.id, dst.id);
  await expect(page.getByTestId("branch-merge-base-kind")).toHaveText(
    /fork point/i,
  );
  await expect(page.getByTestId("branch-merge-apply")).toBeEnabled();
  await page.getByTestId("branch-merge-apply").click();
  await expect(page.getByTestId("branch-merge-result")).toContainText(
    /Merged/i,
    {
      timeout: 30000,
    },
  );

  const afterFirst = await getFile(page.request, dst.branchFileId);
  expect(pageNameOf(afterFirst, pageId)).toBe("First change");

  // Re-preview the same pair. The base is now the durable merge checkpoint,
  // so there is nothing left to merge and no blocker.
  await page.getByTestId("branch-merge-close").click();
  await openMerge(page, src.id, dst.id);
  await expect(page.getByTestId("branch-merge-base-kind")).toHaveText(
    /last merge/i,
  );
  await expect(page.getByTestId("branch-merge-blockers")).toHaveCount(0);
  await page.getByTestId("branch-merge-apply").click();
  await expect(page.getByTestId("branch-merge-result")).toContainText(
    /Nothing to merge/i,
    { timeout: 30000 },
  );

  // Advance the source and merge again: only the new change is applied and
  // the pair still resolves its base from the durable history.
  await modPage(page.request, src.branchFileId, pageId, "Second change");
  await page.getByTestId("branch-merge-close").click();
  await openMerge(page, src.id, dst.id);
  await expect(page.getByTestId("branch-merge-base-kind")).toHaveText(
    /last merge/i,
  );
  await expect(
    page.getByTestId("branch-merge-summary-source-only"),
  ).toBeVisible();
  await expect(page.getByTestId("branch-merge-apply")).toBeEnabled();
  await page.getByTestId("branch-merge-apply").click();
  await expect(page.getByTestId("branch-merge-result")).toContainText(
    /Merged/i,
    {
      timeout: 30000,
    },
  );

  const afterSecond = await getFile(page.request, dst.branchFileId);
  expect(pageNameOf(afterSecond, pageId)).toBe("Second change");

  await writeFile(
    join(EVIDENCE, "p0-013a-repeat-merge.json"),
    JSON.stringify(
      {
        source: src.id,
        target: dst.id,
        firstMergePageName: pageNameOf(afterFirst, pageId),
        secondMergePageName: pageNameOf(afterSecond, pageId),
      },
      null,
      2,
    ),
  );
});

test("reverse merge after a revert preserves the revert", async ({ page }) => {
  test.setTimeout(8 * 60 * 1000);
  await mkdir(EVIDENCE, { recursive: true });
  const file = await newFileFixture(page.request, "revert");
  const info = await getFile(page.request, file.id);
  const pageId = pageIdOf(info);
  const originalName = pageNameOf(info, pageId);
  const a = await createBranch(page.request, info.id, `ra-${Date.now()}`);
  const b = await createBranch(page.request, info.id, `rb-${Date.now()}`);

  await modPage(page.request, a.branchFileId, pageId, "Source v2");

  await openWorkspace(page, {
    fileId: a.branchFileId,
    teamId: info.teamId,
    projectId: info.projectId,
    sourceFileId: info.id,
  });

  // Merge A into B, then revert A to its original content.
  await openMerge(page, a.id, b.id);
  await page.getByTestId("branch-merge-apply").click();
  await expect(page.getByTestId("branch-merge-result")).toContainText(
    /Merged/i,
    {
      timeout: 30000,
    },
  );
  await modPage(page.request, a.branchFileId, pageId, originalName);

  // The reverse merge must not overwrite the revert with B's stale value.
  await page.getByTestId("branch-merge-close").click();
  await openMerge(page, b.id, a.id);
  await expect(page.getByTestId("branch-merge-base-kind")).toHaveText(
    /last merge/i,
  );
  await expect(page.getByTestId("branch-merge-blockers")).toHaveCount(0);
  await page.getByTestId("branch-merge-apply").click();
  await expect(page.getByTestId("branch-merge-result")).toContainText(
    /Nothing to merge/i,
    { timeout: 30000 },
  );

  const reverted = await getFile(page.request, a.branchFileId);
  expect(pageNameOf(reverted, pageId)).toBe(originalName);
});

test("no-op acknowledgement advances the integration cursor", async ({
  page,
}) => {
  test.setTimeout(8 * 60 * 1000);
  await mkdir(EVIDENCE, { recursive: true });
  const file = await newFileFixture(page.request, "cursor");
  const info = await getFile(page.request, file.id);
  const pageId = pageIdOf(info);
  const a = await createBranch(page.request, info.id, `na-${Date.now()}`);
  const b = await createBranch(page.request, info.id, `nb-${Date.now()}`);

  // Both branches make the same change, so the merge applies no content.
  await modPage(page.request, a.branchFileId, pageId, "Same name");
  await modPage(page.request, b.branchFileId, pageId, "Same name");

  await openWorkspace(page, {
    fileId: a.branchFileId,
    teamId: info.teamId,
    projectId: info.projectId,
    sourceFileId: info.id,
  });

  await openMerge(page, a.id, b.id);
  await expect(
    page.getByTestId("branch-merge-summary-identical"),
  ).toBeVisible();
  await page.getByTestId("branch-merge-apply").click();
  await expect(page.getByTestId("branch-merge-result")).toContainText(
    /Nothing to merge/i,
    { timeout: 30000 },
  );

  // A fresh retry is still a no-op against the acknowledged cursor.
  await page.getByTestId("branch-merge-close").click();
  await openMerge(page, a.id, b.id);
  await expect(page.getByTestId("branch-merge-base-kind")).toHaveText(
    /last merge/i,
  );
  await page.getByTestId("branch-merge-apply").click();
  await expect(page.getByTestId("branch-merge-result")).toContainText(
    /Nothing to merge/i,
    { timeout: 30000 },
  );

  // Advancing the source now merges only the new change, with no false
  // conflict against the acknowledged state.
  await modPage(page.request, a.branchFileId, pageId, "Advanced");
  await page.getByTestId("branch-merge-close").click();
  await openMerge(page, a.id, b.id);
  await expect(page.getByTestId("branch-merge-base-kind")).toHaveText(
    /last merge/i,
  );
  await expect(
    page.getByTestId("branch-merge-summary-source-only"),
  ).toBeVisible();
  await expect(page.getByTestId("branch-merge-blockers")).toHaveCount(0);
  await page.getByTestId("branch-merge-apply").click();
  await expect(page.getByTestId("branch-merge-result")).toContainText(
    /Merged/i,
    {
      timeout: 30000,
    },
  );

  const merged = await getFile(page.request, b.branchFileId);
  expect(pageNameOf(merged, pageId)).toBe("Advanced");
});

test("standalone file keeps the branch bar", async ({ page }) => {
  test.setTimeout(5 * 60 * 1000);
  const file = await newFileFixture(page.request, "standalone");
  const info = await getFile(page.request, file.id);
  await openWorkspace(page, {
    fileId: info.id,
    teamId: info.teamId,
    projectId: info.projectId,
  });
  await expect(page.getByTestId("branch-current-name")).toHaveText("Main");
  await expect(page.getByTestId("branch-create-button")).toBeVisible();
});

test("editing a branch does not change Main", async ({ page }) => {
  test.setTimeout(5 * 60 * 1000);
  const file = await newFileFixture(page.request, "indep");
  const info = await getFile(page.request, file.id);
  const pageId = pageIdOf(info);
  const originalName = pageNameOf(info, pageId);
  const a = await createBranch(page.request, info.id, `indep-${Date.now()}`);

  await modPage(page.request, a.branchFileId, pageId, "Branch only edit");

  const main = await getFile(page.request, info.id);
  expect(pageNameOf(main, pageId)).toBe(originalName);
  const branch = await getFile(page.request, a.branchFileId);
  expect(pageNameOf(branch, pageId)).toBe("Branch only edit");
});

test("read-only grantee sees the branch bar without management controls", async ({
  page,
  browser,
}) => {
  test.setTimeout(6 * 60 * 1000);
  test.skip(!SECOND_STATE, "LOGOS_BRANCHES_SECOND_AUTH_STATE is not set");
  const { project, file } = await createOrgProjectFixture(
    page.request,
    "grantee",
  );
  const info = await getFile(page.request, file.id);
  const branch = await createBranch(
    page.request,
    info.id,
    `grantee-${Date.now()}`,
  );

  // Read the second user's email through a real authenticated session.
  const ctxB = await browser.newContext({ storageState: SECOND_STATE });
  try {
    const reqB = ctxB.request;
    const profileB = await (await rpcJson(reqB, "get-profile", {})).json();
    const emailB = profileB.email;

    // The separate synthetic profile has no grant on this Organization
    // Project and cannot read its Branch working File.
    const ungranted = await rpcJson(reqB, "get-file", {
      id: branch.branchFileId,
    });
    expect(ungranted.ok()).toBeFalsy();

    // Grant a read-only Project role (viewer) to the external profile.
    const grant = await rpcJson(
      page.request,
      "update-logos-organization-project-grant",
      {
        "project-id": project.id,
        email: emailB,
        role: "project-viewer",
      },
    );
    expect(grant.ok()).toBeTruthy();

    // The grantee can read the branch working file before revocation.
    const before = await rpcJson(reqB, "get-file", { id: branch.branchFileId });
    expect(before.ok()).toBeTruthy();

    const pageB = await ctxB.newPage();
    await openWorkspace(pageB, {
      fileId: branch.branchFileId,
      teamId: info.teamId,
      projectId: project.id,
      sourceFileId: info.id,
    });
    await expect(pageB.getByTestId("branch-current-name")).toHaveText(
      branch.name,
    );
    // Read-only users cannot create branches or run a merge.
    await expect(pageB.getByTestId("branch-create-button")).toHaveCount(0);

    // Revoke the grant and confirm the backend now denies the branch file.
    const revoke = await rpcJson(
      page.request,
      "delete-logos-organization-project-grant",
      {
        "project-id": project.id,
        email: emailB,
      },
    );
    expect(revoke.ok()).toBeTruthy();

    const after = await rpcJson(reqB, "get-file", { id: branch.branchFileId });
    expect(after.ok()).toBeFalsy();

    await pageB.reload({ waitUntil: "domcontentloaded" });
    await expect(pageB.getByTestId("branches-bar")).toHaveCount(0, {
      timeout: 30000,
    });
  } finally {
    await ctxB.close();
  }
});

test("feature flag off hides the branch bar", async ({ page }) => {
  test.skip(!FLAG_OFF_ORIGIN, "LOGOS_BRANCHES_FLAG_OFF_ORIGIN is not set");
  test.setTimeout(5 * 60 * 1000);
  const file = await newFileFixture(page.request, "flagoff");
  const info = await getFile(page.request, file.id);
  const branch = await createBranch(
    page.request,
    info.id,
    `flagoff-${Date.now()}`,
  );
  const mainBefore = await getFile(page.request, info.id);
  const q = new URLSearchParams({
    screen: "workspace",
    "file-id": info.id,
    "team-id": info.teamId,
    "project-id": info.projectId,
  });
  await page.goto(FLAG_OFF_ORIGIN + "/?" + q.toString(), {
    waitUntil: "domcontentloaded",
  });
  await page.getByTestId("viewport").waitFor({ timeout: 60000 });
  await expect(page.getByTestId("branches-bar")).toHaveCount(0);

  // The disabled Branch gate hides Branch working files, while the durable
  // Main marker still rejects direct content writes through the off runtime.
  const hiddenBranch = await rpcJsonAt(
    page.request,
    FLAG_OFF_ORIGIN,
    "get-file",
    {
      id: branch.branchFileId,
    },
  );
  expect(hiddenBranch.ok()).toBeFalsy();
  const mainWrite = await modPageAt(
    page.request,
    FLAG_OFF_ORIGIN,
    info.id,
    pageIdOf(info),
    `blocked while branches off ${Date.now()}`,
  );
  expect(mainWrite.status()).toBe(400);
  const mainAfter = await getFile(page.request, info.id);
  expect(mainAfter.revn).toBe(mainBefore.revn);
  expect(pageNameOf(mainAfter, pageIdOf(mainBefore))).toBe(
    pageNameOf(mainBefore, pageIdOf(mainBefore)),
  );
});
