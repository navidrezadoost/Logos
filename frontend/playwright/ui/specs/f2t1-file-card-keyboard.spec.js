import { test, expect } from "@playwright/test";
import { mkdir, writeFile, chmod } from "node:fs/promises";
import { join } from "node:path";
import DashboardPage from "../pages/DashboardPage";

// V1-F2-T1 — File-card keyboard acceptance against the real compiled dashboard.
//
// WHAT THIS IS
//   A real Chromium run of the compiled `app.main.ui.dashboard.grid` component,
//   driven by real Playwright keyboard events. The dashboard is the production
//   build served by `playwright/f2t1-server.mjs`; only its RPC/websocket traffic
//   is faked with the existing DashboardPage fixtures.
//
// WHAT THIS IS NOT
//   Real authenticated backend acceptance. No real backend, session, database,
//   worker, or websocket is involved. This is "mocked-RPC browser" evidence.
//
// The SAME spec runs against the pre-F2 baseline (Q3 `e2d728f66d`) and the
// post-F2 correction (`a7d5df4e5c`) so the before/after delta is measured, not
// asserted from source.
//
// Evidence per run is written to F2T1_EVIDENCE_DIR (default
// `<repo>/f2t1-evidence/<label>`). Each run records which build it tested.

const EVIDENCE_DIR =
  process.env.F2T1_EVIDENCE_DIR ?? join(process.cwd(), "f2t1-evidence", "run");
const LABEL = process.env.F2T1_LABEL ?? "run";
const FILE_NAME = "New File 1"; // present in the `get-project-files.json` fixture

// Serial by default so the evidence files stay ordered. Set F2T1_SERIAL=0 for a
// before/after baseline run where a known failure (pre-F2 Space) must not stop
// the remaining checks from measuring their own outcome.
test.describe.configure({ mode: process.env.F2T1_SERIAL === "0" ? "default" : "serial" });

test.beforeEach(async ({ page }) => {
  await DashboardPage.init(page);
});

// Turn on the Aurora appearance flag so the grid card is a `role="button"` with
// `tabindex="0"` (the keyboard-focusable variant under test).
async function enableAurora(page) {
  await page.route("**/js/config.js*", async (route) => {
    const response = await route.fetch();
    const body = (await response.text()).replace(
      /var penpotFlags\s*=\s*["'][^"']*["'];/,
      'var penpotFlags = "enable-logos-aurora-preview disable-onboarding";',
    );
    await route.fulfill({ response, body });
  });
}

// Deterministic bootstrap: mock the few dashboard-shell RPCs that the shared
// DashboardPage POM does not cover. Without them the boot order between
// `get-profile` and the shell RPCs is timing-dependent and the header sometimes
// never renders. These do not touch file behaviour; they only make boot
// reproducible.
async function mockBootstrap(page) {
  const transit = { contentType: "application/transit+json" };
  await page.route("**/api/main/methods/get-environment-data*", (route) =>
    route.fulfill({ status: 200, ...transit, body: '{"~:flags":{"~#set":[]}}' }),
  );
  await page.route("**/api/main/methods/check-nitrate-sso*", (route) =>
    route.fulfill({ status: 200, ...transit, body: '{"~:authorized":true}' }),
  );
  await page.route("**/api/main/methods/push-audit-events*", (route) =>
    route.fulfill({ status: 200, ...transit, body: "nil" }),
  );
}

async function openDrafts(page) {
  const dashboardPage = new DashboardPage(page);
  await mockBootstrap(page);
  await dashboardPage.setupDrafts();
  await enableAurora(page);
  await page.goto(
    `/?screen=dashboard-files&team-id=${DashboardPage.anyTeamId}&project-id=${DashboardPage.draftProjectId}`,
    { waitUntil: "domcontentloaded" },
  );
  await expect(dashboardPage.mainHeading).toHaveText("Drafts");
  const card = page
    .locator('[role="button"]')
    .filter({ hasText: FILE_NAME })
    .first();
  await expect(card).toBeVisible();
  return card;
}

// Count how many times the app tries to open the file (get-file RPC fires when
// the workspace route loads). This is the "activation count" the directive asks
// us to verify is exactly one for Enter and Space.
function countGetFile(page) {
  const state = { count: 0, urls: [] };
  // Match only the exact `get-file` endpoint (GET with query params). A bare
  // `get-file**` glob also matches `get-file-object-thumbnails`, which would
  // inflate the count and confuse "activated twice" with "workspace fetched
  // thumbnails".
  page.route(
    /\/api\/main\/methods\/get-file(\?.*)?$/,
    (route) => {
      state.count += 1;
      state.urls.push(`${route.request().method()} ${route.request().url()}`);
      // Fulfil with a deliberately invalid body: navigation is proven by the
      // URL change and the RPC, not by a successful workspace render.
      return route.fulfill({
        status: 200,
        contentType: "application/transit+json",
        body: "not-a-real-file",
      });
    },
  );
  return state;
}

function workspaceOpened(page, fileId) {
  return page.waitForURL(
    (url) =>
      url.searchParams.get("screen") === "workspace" &&
      (!fileId || url.searchParams.get("file-id") === fileId),
    { timeout: 15000 },
  );
}

async function saveEvidence(name, data) {
  await mkdir(EVIDENCE_DIR, { recursive: true });
  const file = join(EVIDENCE_DIR, `${name}.json`);
  await writeFile(file, JSON.stringify(data, null, 2));
  await chmod(file, 0o600);
  return file;
}

test("F2T1-01 card is keyboard-focusable and reachable", async ({ page }) => {
  const card = await openDrafts(page);

  // The card exposes an activation role and label.
  await expect(card).toHaveAttribute("role", "button");
  await expect(card).toHaveAttribute("aria-label", FILE_NAME);
  // It is in the tab order (roving tabindex=0 on the focused card variant).
  await expect(card).toHaveAttribute("tabindex", "0");

  // Focus moves to the card when focused programmatically.
  await card.focus();
  const focused = await page.evaluate(
    () => document.activeElement?.getAttribute("aria-label") ?? null,
  );
  expect(focused).toBe(FILE_NAME);

  // Focus via a real Tab from the document body reaches an interactive element
  // (not the body); whether it is the card depends on tab order before it.
  await page.evaluate(() => document.body.focus());
  await page.keyboard.press("Tab");
  const afterTab = await page.evaluate(() =>
    document.activeElement === document.body
      ? "BODY"
      : document.activeElement?.getAttribute("aria-label") ??
        document.activeElement?.tagName ??
        null,
  );
  expect(afterTab).not.toBe("BODY");

  await saveEvidence(`${LABEL}-01-focus`, {
    label: LABEL,
    role: await card.getAttribute("role"),
    ariaLabel: await card.getAttribute("aria-label"),
    tabindex: await card.getAttribute("tabindex"),
    programmaticFocus: focused,
    tabReached: afterTab,
  });
});

test("F2T1-02 Enter activates exactly once and opens the file", async ({
  page,
}) => {
  const card = await openDrafts(page);
  const getFile = countGetFile(page);

  await card.focus();
  const opened = workspaceOpened(page).then(() => "opened");
  await card.press("Enter");

  const outcome = await Promise.race([
    opened,
    page.waitForTimeout(8000).then(() => "timeout"),
  ]);
  // Give the route a moment to fire any duplicate activations.
  await page.waitForTimeout(1000);

  expect(outcome).toBe("opened");
  expect(getFile.count).toBe(1);

  await saveEvidence(`${LABEL}-02-enter`, {
    label: LABEL,
    outcome,
    url: page.url(),
    getFileCalls: getFile.count,
    expectExactlyOne: getFile.count === 1,
  });
});

test("F2T1-03 Space activates exactly once and opens the file", async ({
  page,
}) => {
  const card = await openDrafts(page);
  const getFile = countGetFile(page);

  // Prevent the native Space scroll from being attributed to the app: we only
  // care here whether the app opens the file. Scroll is asserted separately.
  await card.focus();
  const opened = workspaceOpened(page).then(() => "opened");
  await card.press("Space");

  const outcome = await Promise.race([
    opened,
    page.waitForTimeout(8000).then(() => "timeout"),
  ]);
  await page.waitForTimeout(1000);

  expect(outcome).toBe("opened");
  expect(getFile.count).toBe(1);

  await saveEvidence(`${LABEL}-03-space`, {
    label: LABEL,
    outcome,
    url: page.url(),
    getFileCalls: getFile.count,
    expectExactlyOne: getFile.count === 1,
  });
});

test("F2T1-04 Tab moves focus off the card (not swallowed)", async ({
  page,
}) => {
  const card = await openDrafts(page);
  await card.focus();
  expect(
    await page.evaluate(() => document.activeElement?.getAttribute("aria-label")),
  ).toBe(FILE_NAME);

  await page.keyboard.press("Tab");
  const after = await page.evaluate(() => {
    const el = document.activeElement;
    return {
      isCard: el?.getAttribute("aria-label") === "New File 1",
      tag: el?.tagName ?? null,
      ariaLabel: el?.getAttribute("aria-label") ?? null,
    };
  });

  // The old handler stop-propagated Tab. If the browser default were swallowed,
  // focus would stay on the card. It must move.
  expect(after.isCard).toBe(false);

  await saveEvidence(`${LABEL}-04-tab`, {
    label: LABEL,
    focusLeftCard: !after.isCard,
    activeAfterTab: after,
  });
});

test("F2T1-05 Escape does not activate the card", async ({ page }) => {
  const card = await openDrafts(page);
  const getFile = countGetFile(page);
  const startUrl = page.url();

  await card.focus();
  await card.press("Escape");
  await page.waitForTimeout(1000);

  // Escape must neither navigate nor open a file.
  expect(page.url()).toBe(startUrl);
  expect(getFile.count).toBe(0);
  // Focus is not trapped on the card; Escape keeps default behavior. We only
  // assert it did not stay swallowed into an activation.
  const stillOnDashboard = await page
    .getByTestId("dashboard-header")
    .getByRole("heading", { level: 1 })
    .isVisible();
  expect(stillOnDashboard).toBe(true);

  await saveEvidence(`${LABEL}-05-escape`, {
    label: LABEL,
    urlUnchanged: page.url() === startUrl,
    getFileCalls: getFile.count,
    stillOnDashboard,
  });
});

test("F2T1-06 Shift+Arrow selects the focused card without navigating", async ({
  page,
}) => {
  const card = await openDrafts(page);
  const getFile = countGetFile(page);
  const startUrl = page.url();

  await card.focus();
  // A plain ArrowDown is NOT handled by the card (the old code swallowed all
  // arrow keys; the fix swallows only Shift+Arrow). It must not activate.
  await page.keyboard.press("ArrowDown");
  await page.waitForTimeout(300);

  // Shift+ArrowDown runs range selection: the card gains the `is-selected`
  // class. It must not navigate.
  await page.keyboard.press("Shift+ArrowDown");
  await page.waitForTimeout(500);

  const selectedClass = await card.evaluate((el) =>
    el.className.includes("is-selected"),
  );

  expect(page.url()).toBe(startUrl);
  expect(getFile.count).toBe(0);
  expect(selectedClass).toBe(true);

  await saveEvidence(`${LABEL}-06-shift-arrow`, {
    label: LABEL,
    urlUnchanged: page.url() === startUrl,
    getFileCalls: getFile.count,
    selectedAfterShiftArrow: selectedClass,
  });
});

test("F2T1-07 Space default is prevented and the page does not scroll", async ({
  page,
}) => {
  const card = await openDrafts(page);
  await card.focus();

  // Observe the keydown on the card: a correct handler calls preventDefault on
  // Space so the browser does not page-scroll. We read the actual event's
  // defaultPrevented flag after dispatch instead of inferring scroll.
  await page.evaluate(() => {
    window.__f2t1 = { spacePrevented: null, scrollBefore: null };
  });
  const before = await page.evaluate(() => ({
    x: window.scrollX,
    y: window.scrollY,
  }));
  await page.evaluate(() => {
    window.__f2t1.scrollBefore = { x: window.scrollX, y: window.scrollY };
  });

  const navigated = workspaceOpened(page)
    .then(() => true)
    .catch(() => false);
  // Dispatch the key and capture defaultPrevented from the same event object.
  const prevented = await card.evaluate((el) => {
    const ev = new KeyboardEvent("keydown", {
      key: " ",
      code: "Space",
      bubbles: true,
      cancelable: true,
    });
    el.dispatchEvent(ev);
    return ev.defaultPrevented;
  });

  const wentToWorkspace = await Promise.race([
    navigated,
    page.waitForTimeout(500).then(() => false),
  ]);

  // The card must call preventDefault on Space (activation path), which is what
  // stops the native scroll. Scroll position must not change.
  const after = await page.evaluate(() => ({
    x: window.scrollX,
    y: window.scrollY,
  }));

  expect(prevented).toBe(true);
  expect(after).toEqual(before);

  await saveEvidence(`${LABEL}-07-scroll`, {
    label: LABEL,
    spaceDefaultPrevented: prevented,
    activated: wentToWorkspace,
    before,
    after,
    unchanged: after.x === before.x && after.y === before.y,
  });
});

test("F2T1-08 focus is not trapped: Tab advances through multiple cards", async ({
  page,
}) => {
  const card = await openDrafts(page);
  await card.focus();

  const visited = [];
  for (let i = 0; i < 6; i += 1) {
    await page.keyboard.press("Tab");
    visited.push(
      await page.evaluate(
        () =>
          document.activeElement?.getAttribute("aria-label") ??
          document.activeElement?.tagName ??
          null,
      ),
    );
  }

  // At least one Tab press must have landed somewhere other than the same card,
  // i.e. focus left the card and was not trapped on it.
  const stuckOnCard = visited.every((v) => v === FILE_NAME);
  expect(stuckOnCard).toBe(false);

  await saveEvidence(`${LABEL}-08-no-trap`, {
    label: LABEL,
    visited,
    leftCard: !stuckOnCard,
  });
});
