# Aurora R1-D1C.1 Dashboard Cleanup

**Branch:** `logos/ui-aurora-r1d1c1-dashboard-cleanup`
**Base:** `7de4a7898b6efe4582dcb0ed4f7351ba10065b35`

## Scope

Removed promotional and decorative Dashboard surfaces in both the normal and
Aurora appearances. The change removes the Dashboard Templates panel and its
reserved layout, subscription upgrade promotions, duplicate member upgrade
calls to action, the Projects onboarding hero, and the empty-project template
promotion.

The Dashboard still provides project creation and file import. Libraries,
profile and subscription account controls, project and team navigation,
member management, permissions, and the existing import and backend template
support remain available. This change does not alter backend APIs, stored data,
authorization, billing, or licensing behavior. The legitimate manual-license
renewal notice remains available when applicable. The Workspace file-menu
Power Up entry is outside this Dashboard cleanup and remains unchanged.

The `disable-dashboard-templates-section` flag is now a legacy no-op because the
section it controlled has been removed. Its configuration reference was
updated to say so.

## Source changes

- Removed the Dashboard panel mount and its component-only state and layout
  behavior.
- Removed promotional Dashboard components and styles while retaining account
  management and the license-renewal notice.
- Removed the promotional team onboarding hero and duplicate subscription
  calls to action from project, team, and invitation views.
- Kept the empty-project creation and import actions, with a two-action layout.
- Replaced the obsolete templates-flow browser spec with cleanup acceptance
  coverage, including the actual project Options import picker.

No backend source or authentication behavior changed.

## Verification

The authenticated native Playwright suite passed all five specs:

- Dashboard and Workspace acceptance, including editing, save/reload, and PNG
  export.
- Dashboard cleanup in Aurora OFF and ON, Libraries navigation, profile menu,
  project file import picker, and browser/page error checks.
- Dashboard hierarchy, overlay, and responsive project-card regressions.

Dashboard page-width checks passed at 1600x1000, 1280x800, 960x720, and
720x900. The cleanup spec also confirmed no document-level horizontal overflow
at 1280x800, 960x720, and 720x900. At the 390x844 diagnostic width, the existing
fixed-width sidebar leaves the Dashboard content internally wider than its
visible region (`clientWidth` 94px, `scrollWidth` 419px), although the document
itself stays 390px wide. This change does not claim a mobile layout.

The authenticated build and asset pipeline passed with the existing native
toolchain, including main, worker, libraries, and assets. JavaScript and SCSS
format checks and SCSS lint passed. `./scripts/ci --lint frontend` and
`./scripts/ci --fmt frontend` could not run because `clj-kondo` and `cljfmt`
are unavailable in this environment; the production ClojureScript build
compiled the changed frontend source successfully. `git diff --check` passed.

## Browser evidence

Sanitized screenshots and the cleanup result JSON are stored outside the
repository, with restricted local permissions:

`$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1d1c1-dashboard-cleanup/`

The screenshots are `dashboard-aurora-off.png`, `dashboard-aurora-on.png`, and
`dashboard-390x844-diagnostic.png`. `result.json` records responsive dimensions,
preserved entry points, and zero console or page errors observed by the cleanup
spec. The full native acceptance run reported five passed specs.

## Remaining items

- The 390px view remains a diagnostic-only narrow layout with the limitation
  described above.
- A remote template-cloning issue remains tracked separately in the existing
  integration-defect records. Removing the Dashboard panel does not change
  that backend/template integration.
