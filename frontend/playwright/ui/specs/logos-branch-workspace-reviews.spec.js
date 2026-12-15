// Logos P0-013B — Branch Review & Approval in the Workspace.
//
// Runs against the isolated runtime where :logos-branches and
// :logos-branch-reviews are on. Every value is read from the server; content
// changes go through the native `update-file` command with a transit body.
// Two real users authenticate through the normal password flow and their
// protected storage states.
import { randomUUID } from "node:crypto";
import { mkdir, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { expect, test } from "@playwright/test";

const EVIDENCE =
  process.env.LOGOS_BRANCHES_EVIDENCE_DIR ?? "test-results/branches";
const FLAG_OFF_ORIGIN = process.env.LOGOS_BRANCHES_REVIEWS_OFF_ORIGIN;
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

async function createBranch(request, fileId, name) {
  const res = await rpcJson(request, "create-logos-branch", {
    "file-id": fileId,
    name,
  });
  expect(res.ok()).toBeTruthy();
  return res.json();
}

async function modPageRaw(request, fileId, pageId, name) {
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
  return request.post("/api/rpc/command/update-file", {
    data: JSON.stringify(body),
    headers: {
      accept: "application/transit+json",
      "content-type": "application/transit+json",
    },
  });
}

async function modPageRawAt(request, origin, fileId, pageId, name) {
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

async function modPage(request, fileId, pageId, name) {
  const res = await modPageRaw(request, fileId, pageId, name);
  expect(res.ok()).toBeTruthy();
  return res;
}

function pageIdOf(file) {
  return file.data.pages[0];
}

function pageNameOf(file, pageId) {
  return file.data.pagesIndex[pageId].name;
}

async function createOrgProjectFixture(request, label) {
  const projects = await (
    await rpcJson(request, "get-all-projects", {})
  ).json();
  const teamId = projects[0].teamId;
  const org = await (
    await rpcJson(request, "create-logos-organization", {
      name: `p0-013b org ${label} ${Date.now()}`,
    })
  ).json();
  const project = await (
    await rpcJson(request, "create-logos-organization-project", {
      "organization-id": org.id,
      "team-id": teamId,
      name: `p0-013b orgproj ${label} ${Date.now()}`,
    })
  ).json();
  const file = await createFile(
    request,
    project.id,
    `p0-013b orgfile ${label} ${Date.now()}`,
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

async function openReview(page) {
  await page.getByTestId("branch-review-button").click();
  await page.getByTestId("review-modal").waitFor({ timeout: 20000 });
}

async function secondUserEmail(browser) {
  const ctx = await browser.newContext({ storageState: SECOND_STATE });
  try {
    const profile = await (
      await rpcJson(ctx.request, "get-profile", {})
    ).json();
    return { email: profile.email, id: profile.id };
  } finally {
    await ctx.close();
  }
}

async function grantOwner(request, projectId, email) {
  const res = await rpcJson(
    request,
    "update-logos-organization-project-grant",
    {
      "project-id": projectId,
      email,
      role: "project-owner",
    },
  );
  expect(res.ok()).toBeTruthy();
}

test("create review, assign reviewer and approve through the UI", async ({
  page,
  browser,
}) => {
  test.setTimeout(8 * 60 * 1000);
  test.skip(!SECOND_STATE, "LOGOS_BRANCHES_SECOND_AUTH_STATE is not set");
  await mkdir(EVIDENCE, { recursive: true });
  const { pageErrors, consoleErrors } = collectErrors(page);

  const { project, file } = await createOrgProjectFixture(
    page.request,
    "approve",
  );
  const info = await getFile(page.request, file.id);
  const pageId = pageIdOf(info);
  const branch = await createBranch(
    page.request,
    info.id,
    `review-${Date.now()}`,
  );
  const mainBefore = await getFile(page.request, info.id);
  await modPage(
    page.request,
    branch.branchFileId,
    pageId,
    "Reviewed by branch",
  );

  const reviewer = await secondUserEmail(browser);
  await grantOwner(page.request, project.id, reviewer.email);

  await openWorkspace(page, {
    fileId: branch.branchFileId,
    teamId: info.teamId,
    projectId: project.id,
    sourceFileId: info.id,
  });

  await openReview(page);
  await expect(page.getByTestId("review-empty")).toBeVisible({
    timeout: 20000,
  });
  await page.getByTestId("review-create").click();
  await expect(page.getByTestId("review-status")).toContainText(/Open/i, {
    timeout: 30000,
  });

  await page.getByTestId("review-email-input").fill(reviewer.email);
  await page.getByTestId("review-assign").click();
  await expect(page.getByTestId("review-reviewer")).toContainText(reviewer.id, {
    timeout: 30000,
  });

  // The assigned reviewer opens the same branch and approves.
  const ctxB = await browser.newContext({ storageState: SECOND_STATE });
  try {
    const pageB = await ctxB.newPage();
    await openWorkspace(pageB, {
      fileId: branch.branchFileId,
      teamId: info.teamId,
      projectId: project.id,
      sourceFileId: info.id,
    });
    await openReview(pageB);
    await expect(pageB.getByTestId("review-status")).toContainText(/Open/i, {
      timeout: 30000,
    });
    await expect(pageB.getByTestId("review-approve")).toBeEnabled();
    await pageB.getByTestId("review-approve").click();
    await expect(pageB.getByTestId("review-status")).toContainText(
      /Approved/i,
      {
        timeout: 30000,
      },
    );
    await expect(pageB.getByTestId("review-history")).toBeVisible();
    await pageB.getByTestId("review-close").click();
  } finally {
    await ctxB.close();
  }

  // The requester sees the approval after reloading the review list.
  await page.getByTestId("review-close").click();
  await openReview(page);
  await expect(page.getByTestId("review-status")).toContainText(/Approved/i, {
    timeout: 30000,
  });

  // Review RPCs never mutate Main.
  const mainAfter = await getFile(page.request, info.id);
  expect(mainAfter.revn).toBe(mainBefore.revn);
  expect(pageNameOf(mainAfter, pageId)).toBe(pageNameOf(mainBefore, pageId));

  await writeFile(
    join(EVIDENCE, "p0-013b-review-approval.json"),
    JSON.stringify(
      {
        branchId: branch.id,
        reviewerId: reviewer.id,
        mainRevisions: [mainBefore.revn, mainAfter.revn],
        pageErrors,
        consoleErrors,
      },
      null,
      2,
    ),
  );
});

test("direct Main write is denied over HTTP", async ({ page }) => {
  test.setTimeout(5 * 60 * 1000);
  const { file } = await createOrgProjectFixture(page.request, "protect");
  const info = await getFile(page.request, file.id);
  const pageId = pageIdOf(info);
  // Creating the first Branch makes the Main File protected.
  await createBranch(page.request, info.id, `protect-${Date.now()}`);
  const before = await getFile(page.request, info.id);

  // A direct native write to the protected Main is rejected by the backend,
  // not merely hidden in the UI. The same user owns the Organization Project.
  const denied = await modPageRaw(
    page.request,
    info.id,
    pageId,
    "Direct Main edit",
  );
  expect(denied.status()).toBe(400);
  // The editor negotiates transit, so the restriction error is transit-encoded.
  expect(await denied.text()).toContain("main-protected");

  const after = await getFile(page.request, info.id);
  expect(after.revn).toBe(before.revn);
  expect(pageNameOf(after, pageId)).toBe(pageNameOf(before, pageId));
});

test("approve review and merge to Main through the UI", async ({
  page,
  browser,
}) => {
  test.setTimeout(8 * 60 * 1000);
  test.skip(!SECOND_STATE, "LOGOS_BRANCHES_SECOND_AUTH_STATE is not set");
  await mkdir(EVIDENCE, { recursive: true });
  const { pageErrors, consoleErrors } = collectErrors(page);

  const { project, file } = await createOrgProjectFixture(
    page.request,
    "merge",
  );
  const info = await getFile(page.request, file.id);
  const pageId = pageIdOf(info);
  const branch = await createBranch(
    page.request,
    info.id,
    `merge-${Date.now()}`,
  );
  const mainBefore = await getFile(page.request, info.id);
  await modPage(
    page.request,
    branch.branchFileId,
    pageId,
    "Merged from branch",
  );

  const reviewer = await secondUserEmail(browser);
  await grantOwner(page.request, project.id, reviewer.email);

  await openWorkspace(page, {
    fileId: branch.branchFileId,
    teamId: info.teamId,
    projectId: project.id,
    sourceFileId: info.id,
  });
  await openReview(page);
  await page.getByTestId("review-create").click();
  await expect(page.getByTestId("review-status")).toContainText(/Open/i, {
    timeout: 30000,
  });
  await page.getByTestId("review-email-input").fill(reviewer.email);
  await page.getByTestId("review-assign").click();
  await expect(page.getByTestId("review-reviewer")).toContainText(reviewer.id, {
    timeout: 30000,
  });
  await page.getByTestId("review-close").click();

  // The independent reviewer approves; approval alone must not touch Main.
  const ctxB = await browser.newContext({ storageState: SECOND_STATE });
  try {
    const pageB = await ctxB.newPage();
    await openWorkspace(pageB, {
      fileId: branch.branchFileId,
      teamId: info.teamId,
      projectId: project.id,
      sourceFileId: info.id,
    });
    await openReview(pageB);
    await expect(pageB.getByTestId("review-approve")).toBeEnabled();
    await pageB.getByTestId("review-approve").click();
    await expect(pageB.getByTestId("review-status")).toContainText(
      /Approved/i,
      {
        timeout: 30000,
      },
    );
    await pageB.getByTestId("review-close").click();
  } finally {
    await ctxB.close();
  }

  // Reopen so the requester sees the fresh approval state.
  await openReview(page);
  await expect(page.getByTestId("review-status")).toContainText(/Approved/i, {
    timeout: 30000,
  });
  const mainApproved = await getFile(page.request, info.id);
  expect(mainApproved.revn).toBe(mainBefore.revn);

  // The requester executes the only authorized Main write path.
  await expect(page.getByTestId("review-merge-main")).toBeEnabled();
  await page.getByTestId("review-merge-main").click();
  await expect(page.getByTestId("review-merge-result")).toContainText(
    /Merged to Main/i,
    { timeout: 30000 },
  );
  await expect(page.getByTestId("review-status")).toContainText(
    /Merged to Main/i,
    {
      timeout: 30000,
    },
  );

  const mainAfter = await getFile(page.request, info.id);
  expect(mainAfter.revn).toBe(mainBefore.revn + 1);
  expect(pageNameOf(mainAfter, pageId)).toBe("Merged from branch");

  // Main stays protected after the merge.
  const denied = await modPageRaw(
    page.request,
    info.id,
    pageId,
    "After merge edit",
  );
  expect(denied.status()).toBe(400);
  expect(await denied.text()).toContain("main-protected");

  await writeFile(
    join(EVIDENCE, "p0-013c-main-merge.json"),
    JSON.stringify(
      {
        branchId: branch.id,
        reviewerId: reviewer.id,
        mainRevisions: [mainBefore.revn, mainAfter.revn],
        pageErrors,
        consoleErrors,
      },
      null,
      2,
    ),
  );
});

test("read-only grantee cannot create a review", async ({ page, browser }) => {
  test.setTimeout(8 * 60 * 1000);
  test.skip(!SECOND_STATE, "LOGOS_BRANCHES_SECOND_AUTH_STATE is not set");
  const { project, file } = await createOrgProjectFixture(
    page.request,
    "viewer",
  );
  const info = await getFile(page.request, file.id);
  const branch = await createBranch(
    page.request,
    info.id,
    `viewer-${Date.now()}`,
  );
  const reviewer = await secondUserEmail(browser);

  const grant = await rpcJson(
    page.request,
    "update-logos-organization-project-grant",
    {
      "project-id": project.id,
      email: reviewer.email,
      role: "project-viewer",
    },
  );
  expect(grant.ok()).toBeTruthy();

  const ctxB = await browser.newContext({ storageState: SECOND_STATE });
  try {
    const pageB = await ctxB.newPage();
    await openWorkspace(pageB, {
      fileId: branch.branchFileId,
      teamId: info.teamId,
      projectId: project.id,
      sourceFileId: info.id,
    });
    await openReview(pageB);
    await expect(pageB.getByTestId("review-empty")).toBeVisible({
      timeout: 20000,
    });
    await expect(pageB.getByTestId("review-create")).toBeDisabled();
  } finally {
    await ctxB.close();
  }
});

test("feature flag off hides the review controls", async ({
  page,
  browser,
}) => {
  test.skip(!FLAG_OFF_ORIGIN, "LOGOS_BRANCHES_REVIEWS_OFF_ORIGIN is not set");
  test.setTimeout(5 * 60 * 1000);
  const { project, file } = await createOrgProjectFixture(
    page.request,
    "flagoff",
  );
  const info = await getFile(page.request, file.id);
  const branch = await createBranch(
    page.request,
    info.id,
    `flagoff-${Date.now()}`,
  );
  const pageId = pageIdOf(info);
  await modPage(
    page.request,
    branch.branchFileId,
    pageId,
    "Approved while enabled",
  );

  // Prepare a real approved review through the enabled runtime. The OFF
  // runtime must reject execution without consuming the approval.
  const created = await rpcJson(page.request, "create-logos-branch-review", {
    "source-branch-id": branch.id,
    "target-branch-id": info.id,
  });
  expect(created.ok()).toBeTruthy();
  const review = await created.json();
  const reviewer = await secondUserEmail(browser);
  await grantOwner(page.request, project.id, reviewer.email);
  const assigned = await rpcJson(
    page.request,
    "assign-logos-branch-review-reviewer",
    {
      "review-id": review.id,
      email: reviewer.email,
    },
  );
  expect(assigned.ok()).toBeTruthy();

  const ctxB = await browser.newContext({ storageState: SECOND_STATE });
  try {
    const approved = await rpcJson(
      ctxB.request,
      "approve-logos-branch-review",
      {
        "review-id": review.id,
        generation: review.generation,
      },
    );
    expect(approved.ok()).toBeTruthy();
  } finally {
    await ctxB.close();
  }

  const mainBefore = await getFile(page.request, info.id);
  const q = new URLSearchParams({
    screen: "workspace",
    "file-id": branch.branchFileId,
    "team-id": info.teamId,
    "project-id": project.id,
    "source-file-id": info.id,
  });
  await page.goto(FLAG_OFF_ORIGIN + "/?" + q.toString(), {
    waitUntil: "domcontentloaded",
  });
  await page.getByTestId("viewport").waitFor({ timeout: 60000 });
  await expect(page.getByTestId("branches-bar")).toBeVisible();
  await expect(page.getByTestId("branch-review-button")).toHaveCount(0);

  const disabledMerge = await rpcJsonAt(
    page.request,
    FLAG_OFF_ORIGIN,
    "merge-approved-logos-branch-review",
    { "review-id": review.id, generation: review.generation },
  );
  expect(disabledMerge.status()).toBe(400);

  const disabledDirectWrite = await modPageRawAt(
    page.request,
    FLAG_OFF_ORIGIN,
    info.id,
    pageId,
    "Direct Main write with Reviews off",
  );
  expect(disabledDirectWrite.status()).toBe(400);

  const mainAfterDeniedAttempts = await getFile(page.request, info.id);
  expect(mainAfterDeniedAttempts.revn).toBe(mainBefore.revn);

  // The still-valid approval can execute through the enabled runtime.
  const enabledMerge = await rpcJson(
    page.request,
    "merge-approved-logos-branch-review",
    {
      "review-id": review.id,
      generation: review.generation,
    },
  );
  expect(enabledMerge.ok()).toBeTruthy();
  const mainAfterMerge = await getFile(page.request, info.id);
  expect(mainAfterMerge.revn).toBe(mainBefore.revn + 1);
  expect(pageNameOf(mainAfterMerge, pageId)).toBe("Approved while enabled");
});
