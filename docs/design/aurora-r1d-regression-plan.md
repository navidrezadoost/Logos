# Logos Aurora R1-D0 — Dashboard Regression Plan

- **Status:** D0 proposal; no tests or app code changed in this gate
- **Base:** `147801d85fae5e660e66800d2938a827357327e8`
- **Branch:** `logos/ui-aurora-r1d-dashboard-composition`
- **Runtime:** Native Logos at `http://127.0.0.1:3449/`; no Docker

## Regression goals

R1-D1 changes Dashboard layout and card geometry only when the Aurora
appearance is enabled. Aurora OFF must retain existing DOM behavior and
appearance. Each independently authorized slice must pass its own gate before
the next slice starts. Its visual goal is not pixel identity with the old
Dashboard. Acceptance instead requires
that the new hierarchy matches the approved D0 wireframes, existing
information remains present, all supported actions still work, and unrelated
screens remain unchanged.

Three outcomes are evaluated separately:

1. **Visual improvement:** The page title and primary action are clear; project
   and file items read as separate cards; short pages use their available
   space; the Templates panel does not cover page content.
2. **Behavioral equivalence:** Route targets, team IDs, permission gates,
   actions, keyboard paths, selection, drag/drop, saves, and exports match the
   current application.
3. **Architectural fit:** Changes stay in the current Rumext owners and SCSS
   Modules; no new state store, API, data shape, shared framework, or global
   token override appears.

## Baseline evidence

Use the pre-D1 screenshots and manifests already stored outside Git:

`$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1c1/`

Relevant captures: `projects-after-on.png`, `project-files-after-on.png`,
`drafts-after-on.png`, `libraries-after-on.png`, `team-menu-after-on.png`, and
`workspace-after.png`. The OFF/ON and route manifests are described in
`docs/design/aurora-baseline.md` and the R1-C1 contract. The original baseline
image is `docs/reports/baseline-001/evidence/dashboard.png`.

Before each D1 visual slice, record the current commit, Aurora flag, theme,
viewport, route, team role, project/file fixture, and served asset hashes.
Keep authentication state, screenshots, and user/session data outside Git in
the protected local evidence directory. Use disposable projects/files and
delete them only through the application when the acceptance flow supports it.

## Test matrix

| Area/state | Checks | Evidence | Severity |
|---|---|---|---|
| Runtime and asset identity | Native Nginx/frontend/backend/exporter readiness; request served JS/CSS; confirm the browser uses the compiled files from this checkout. | Build logs, asset SHA-256 comparison, response status. | Blocker |
| Aurora boundary | Flag OFF retains existing DOM behavior and appearance; flag ON styles only Dashboard and C2-marked Dashboard portals; `.light` remains unchanged; Workspace receives no Dashboard marker. | OFF/ON screenshots, root/portal class assertions, theme computed styles. | Blocker |
| Team/Projects overview | Current team title; optional invite hero only for eligible team; Recent/Deleted availability; project list sorted by current modified time; pin state; two/one-column breakpoint; no invented data. | Full-page screenshot with multiple projects and sparse projects. | High |
| Project card | Open project, rename, pin/unpin, New file, project options, import, show all files, right-click menu, keyboard menu, project drag target, file preview count. | Playwright action results and screenshots for rest, hover, focus, and menu-open states. | Blocker |
| Project Files | Team-scoped Projects breadcrumb, long name, New file, pin, project menu, grid/list toggle, persisted layout, files sorted by modified time. | Screenshot in both layouts and route/history assertions. | Blocker |
| File card | Thumbnail load and aspect ratio, title/time, shared-library badge, selected state, open, rename, option menu, multi-select, drag/drop, restore where supported. | Screenshot and real UI actions; verify thumbnail source/pixels are unaltered. | Blocker |
| Drafts | H1 is Drafts; Drafts sidebar state; no Projects breadcrumb or project-only controls; empty and non-empty states; create/open/rename supported files. | Drafts screenshots and locator assertions for absent project-only controls. | Blocker |
| Libraries | Team-scoped shared files; component/color/typography counts and samples; nil loading state; empty state; viewer subtitle; responsive card grid. Libraries currently has no list toggle. | Screenshot for loading, populated, empty, and viewer states. | High |
| Empty states | Editable project actions, compact create tile, viewer empty state, Drafts empty, Libraries empty; same actions, callbacks, analytics metadata, and localization. | Keyboard and click acceptance for Create, Import, and Explore. | High |
| Sidebar | Team picker, search, Projects/Drafts/Fonts/Libraries links, pinned projects, profile menu, comments control, plan/CTA, logout visibility; correct active state. | Keyboard route sequence and full sidebar screenshot. | High |
| Team switching | Open/close picker; current team and organization; select team; correct route/team ID; modifier-click opens new tab; conditional create/admin/leave actions remain permission-gated. | Existing authenticated UI and route assertions. | High |
| Templates panel | Existing collapse preference; focus/Enter toggle; horizontal navigation and imports; new normal-flow placement does not obscure content. | Expanded/collapsed screenshots and template import through the existing confirmation flow. | High |
| Browser history | Projects breadcrumb click and Enter; back/forward; team ID remains correct. | URL assertions after every navigation method. | Blocker |
| Workspace isolation | Open genuine Workspace from Dashboard; toolbar, Layers, Assets, Properties and canvas unchanged; text/frame/rectangle edit; save signal; reload persistence; PNG export. | Existing native Playwright acceptance and smoke manifest. | Blocker |
| Accessibility | Keyboard-only route/actions; visible focus; focus return from menus/dialogs; semantic button keys; active nav announcement; contrast checks; zoom and reduced-motion review. | Playwright keyboard checks plus manual screen-reader review where available. | High |
| Browser quality | No uncaught page errors, console errors, failed Dashboard APIs, or horizontal clipping at supported breakpoints. | Sanitized console/API logs and viewport screenshots. | Blocker |

## Required scenarios

### Data and permission coverage

Run with the existing authorized native acceptance account and use only the
account/team states already available:

- Personal Projects with Drafts and at least one regular project.
- A team where the account can edit, when available, to cover create,
  rename, invitation hero, and team management visibility.
- A view-only team, when available, to cover viewer placeholders and hidden
  management actions.
- Project with zero files, one file, and multiple files.
- Project with a long title and file with a long name.
- Shared library summary with component, color, and typography samples;
  separate empty and loading cases.
- A project with pinned state and one with no pinned state.
- A deleted project/file if the active account already has an authorized Trash
  acceptance fixture.

Do not manufacture permission states by changing roles in PostgreSQL or
mocking store data in the real-app acceptance. If a state is not available,
record it as unverified rather than as passing.

### Breakpoints

Capture and exercise at:

| Viewport | Expected layout |
|---|---|
| 1600×1000 | Reference desktop; two project columns only when actual content width is at least 864px (420px each plus 24px gap); all header actions on one row. |
| 1280×800 | Project columns adapt to actual content-container width; no clipped preview or header action. |
| 960×720 | Use one project column unless actual content width reaches 864px; file grid reflows; header may wrap. |
| 720×900 | Diagnostic; one content column, fixed existing sidebar remains. Record the narrow content area; this is not evidence of supported mobile navigation. |
| 390×844 | Diagnostic only. Record the existing fixed-sidebar limitation; do not claim supported mobile navigation or full mobile acceptance. |

Check both grid and list modes for Project Files and Drafts at desktop and
960px. Libraries remains grid-only. Exercise the full project and file actions
in list mode at least once; a screenshot alone does not prove behavior.

## Behavioral invariants

- Dashboard route remains `?screen=...`; no path, query key, or team identity
  changes.
- Projects breadcrumb `href` and intercepted click target the active Team.
- Browser back/forward and keyboard Enter continue to use existing router
  handlers.
- Project and file sorting, selected state, multi-select rules, and persisted
  grid/list preference do not change.
- Team and project access remains governed by current `team.permissions` and
  eligibility helpers. Styling cannot make a hidden action available.
- Create, import, duplicate, rename, move, pin, restore, and delete callbacks
  retain their existing origin metadata and event names.
- File thumbnail output is generated from the existing revision and remains
  visually unmodified; saved document data and PNG export are unchanged.
- Drafts remains the default project route with its current restricted project
  controls.
- Workspace, viewer, authentication, modal behavior, and shared Design System
  controls remain outside D1, except for existing C2 opt-in Dashboard styles.

## Accessibility acceptance

- All actions can be reached and used by keyboard without pointer input.
- Focus remains visible in normal, hover, selected, and menu-open states.
- Project and file actions do not depend on hover; on touch devices all
  action controls remain visible.
- Empty-state native button conversion is outside the visual slices and requires a separate gate: verify `type="button"`, import input, event propagation, analytics metadata, Enter/Space exactly once, focus, and no nested interactive controls.
- The active route is announced through the semantic link/control when
  supported. Keep heading order valid and do not add nested interactive
  elements.
- Names that visually truncate remain available as full accessible names.
- Text contrast meets WCAG 2.2 AA: 4.5:1 for body text and 3:1 for large text
  and meaningful UI boundaries. Focus indication must be clearly visible.
- No required information is conveyed by color alone. Respect reduced-motion
  settings for any transitions added to the composition.
- At 200% browser zoom, actions remain reachable and the Dashboard does not
  impose horizontal clipping in its supported desktop/tablet range.

## Visual acceptance rules

Visual differences in cards, spacing, density, and grouping are expected and
must match the approved D0 wireframes. Do not use a whole-page zero-diff test
against the old screenshots. Instead:

1. Compare the page to the D0 wireframe for hierarchy, grouping, order, and
   responsive behavior.
2. Compare the OFF build to the pre-R1 Dashboard to verify rollback and theme
   isolation.
3. Compare the Workspace screenshot, renderer output, file thumbnail pixels,
   and exported PNG before and after. Those outputs must remain unchanged for
   the same document.
4. Record intentional geometry changes: card bounds, grid count, page scroll
   height, header height/wrapping, and Templates panel position.
5. Review both dark Aurora and light theme; capture each route and interaction
   state. Do not infer light-theme appearance from dark screenshots.

## Existing coverage gaps to keep visible

Carry forward the R1-C2 limitations in the regression register:

- The conditional team-management menu was not browser-tested because the
  Personal Projects account does not render its trigger.
- A live disabled menu item was not available for browser testing.
- Custom Dashboard modal types retain component-owned appearance and were not
  included in R1-C2 visual acceptance.

D1 should add coverage for these only when an authorized account or safe test
fixture can exercise them. Never report an unavailable state as passing.

## D1-A specific acceptance

D1-A changes only the existing Templates panel placement. Capture authenticated
Aurora ON and OFF states at 1600×1000, 1280×800, 960×720, and 720×900; inspect
390×844 as a diagnostic. With Aurora ON, the same component must follow the
relevant page content in normal scroll flow, stay within the proper scroll
container, and never overlap the header, project rows, or file cards. With
Aurora OFF, retain the existing positioning and appearance. Verify collapse
persistence across route navigation and reload, focus/keyboard operation,
scrolling, template choice, and supported imports. Also verify light theme and
Workspace remain unchanged.

## D1 completion and rollback

Each D1 slice is complete only after its own visual, behavioral, accessibility,
and architecture checks pass; the served assets match the build; Aurora OFF
remains unchanged; and an authenticated visual baseline is recorded outside
Git with owner-only permissions.

Rollback is limited to the reviewed slice: remove its Aurora-scoped styles and
presentation-only wrappers, and restore the prior Templates placement if
D1-A fails. Keep independent accessibility fixes only if their callback and
behavior checks pass. Do not revert R1-C1/C2 or the
certified baseline, change the profile theme, remove user data, or use Docker
as a rollback method.

## D0 validation

This gate inspected source, existing style contracts, and previously captured
native screenshots. It did not change application code, run the application,
execute browser tests, or modify user data. The D1 acceptance tests above are
planned; none are claimed as run in D0.
