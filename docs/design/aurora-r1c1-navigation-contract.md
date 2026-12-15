# Aurora R1-C1 — Dashboard Navigation and Interaction Contract

## Scope

R1-C1 applies the existing Aurora Dashboard appearance to navigation, the
team-switcher trigger, breadcrumbs, and Dashboard-owned inline actions. The
preview remains opt-in through `enable-logos-aurora-preview` and the existing
Dashboard root attribute. No application state or route handler was added.

The implementation changes only these component stylesheets:

- `frontend/src/app/main/ui/dashboard/sidebar.scss`
- `frontend/src/app/main/ui/dashboard/organization_team_switch.scss`
- `frontend/src/app/main/ui/dashboard/files.scss`
- `frontend/src/app/main/ui/dashboard/projects.scss`

It does not change shared Design System styles, global theme tokens, SVG
assets, portal contents, Workspace styles, or document state.

## Existing state ownership

| Surface              | Existing state source                                                        | Rendered state                                          |
| -------------------- | ---------------------------------------------------------------------------- | ------------------------------------------------------- |
| Projects             | Dashboard section is `:dashboard-recent`                                     | `current` class on the Projects navigation row          |
| Drafts               | Section is `:dashboard-files` and the project ID matches the default project | `current` class on the Drafts row                       |
| Libraries            | Dashboard section is `:dashboard-libraries`                                  | `current` class on the Libraries row                    |
| Fonts                | Dashboard section is `:dashboard-fonts`                                      | `current` class on the Fonts row                        |
| Normal Project Files | Non-default project in `:dashboard-files`                                    | No sidebar row is current                               |
| Team switcher        | Current `team` prop; trigger reports open state with `aria-expanded`         | Existing selected team and expanded menu state          |
| Project pin action   | Project `:is-pinned` value                                                   | Existing `aria-pressed` state                           |
| Project options      | Existing menu-open state                                                     | Existing `aria-pressed` state and row action visibility |

Sidebar navigation uses the `current` class as its active-state source. The
anchors have no `href` or `aria-current`; their existing click and keyboard
handlers own navigation. Projects, Drafts, Fonts, and Libraries contain no SVG
icons in this Dashboard version, so R1-C1 does not add icons. Their inactive
labels use the muted Aurora foreground instead.

The sidebar rows and team controls are not disabled in the tested account.
Dashboard icon buttons retain the shared component's disabled behavior through
local CSS variable fallbacks. The personal-team account does not render the
separate team-options button; its visual state was not available for browser
capture.

## Selector and styling boundary

Aurora navigation rules require the Dashboard root marker and, where dark-mode
tokens are used, `body.default`. Active state still comes from the existing
`current` class. Hover and focus rules respond to `:hover` and
`:focus-visible`; no selector infers a route from DOM position or order.

The sidebar focus ring uses a 2px outline without changing row dimensions.
The team trigger and breadcrumb use the same focus-visible indicator. Inline
icon-button colors are set through component-scoped CSS custom properties;
the shared button implementation remains unchanged. Existing button
`aria-pressed` and `disabled` states continue to work.

All light-theme fallbacks resolve to the prior Design System values. Removing
the Aurora root marker restores the previous Dashboard appearance.

## Contrast measurements

Ratios use the computed representative foreground and surface colors from the
native browser session.

| State                     | Foreground / background | Contrast |
| ------------------------- | ----------------------- | -------: |
| Inactive navigation label | `#C3CCE9` on `#222640`  |   9.25:1 |
| Active navigation label   | `#F7F8FF` on `#2E325C`  |  11.48:1 |
| Navigation focus outline  | `#C3CCE9` on `#222640`  |   9.25:1 |
| Hover navigation label    | `#F7F8FF` on `#2A2F58`  |  12.05:1 |

## Verification

Evidence is stored outside Git with owner-only directory permissions at:

`$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1c1/`

The ON/OFF screenshot pairs cover Team/Projects, Project Files, Drafts,
Libraries, active and inactive navigation hover, keyboard focus, team-trigger
hover and focus, breadcrumb hover and focus, and inline project-action hover
and focus. `r1c1-visual-evidence.json` records the route states, same-page
ON/OFF geometry checks, menu checks, light-theme comparison, Workspace marker,
and browser errors. `focus-style-evidence.json` records the computed focus
styles. `geometry-baseline-result.json` compares navigation row bounds to the
pre-R1-C1 measurements.

| Check                                      | Result                                                                                                                                                       |
| ------------------------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| Aurora OFF authenticated native acceptance | Pass, 1/1                                                                                                                                                    |
| Aurora ON authenticated native acceptance  | Pass, 1/1                                                                                                                                                    |
| Dashboard route states                     | Pass; Projects, Drafts, Libraries active states match their existing section state; normal Project Files has no active sidebar row                           |
| Keyboard navigation                        | Pass; Tab reaches Projects, Enter navigates to the correct Team                                                                                              |
| Team trigger                               | Pass; Enter opens and Escape closes the menu                                                                                                                 |
| Breadcrumb                                 | Pass; click returns to the correct Team                                                                                                                      |
| Hover and focus geometry                   | Pass; all 12 sampled same-page ON/OFF geometry comparisons match                                                                                             |
| Baseline navigation geometry               | Pass; Projects, Project Files, Drafts, and Libraries row bounds match the pre-R1-C1 baseline                                                                 |
| Light theme                                | Pass; full-page Projects screenshots are pixel-identical with Aurora marker present and absent under `body.light`                                            |
| Portal menu                                | Pass; the project options menu is outside the Dashboard root and its ON/OFF screenshots are pixel-identical                                                  |
| Team menu                                  | Pass; it is a child of the team-switcher row, not a portal; its ON/OFF screenshots are pixel-identical                                                       |
| Workspace isolation                        | Pass; the feature-enabled Workspace has no Aurora marker and the genuine Drawing tools toolbar is visible                                                    |
| Save and export                            | Pass; the acceptance smoke confirms persisted Frame, Rectangle, and layer, and exports `Board.png`                                                           |
| Browser errors                             | Pass; no page or console errors in the final authenticated acceptance                                                                                        |
| SCSS lint and format                       | Pass; targeted Stylelint and Prettier checks for all four files                                                                                              |
| Asset build                                | Pass; `pnpm run build:app:assets`                                                                                                                            |
| Served asset identity                      | Pass; Nginx CSS matches SHA-256 `b1b5ab8e2eee85fa6bd50618f496aa92c99ce359962ac6627052f5db9ec54aae`; authenticated runs verified main and dashboard JS hashes |

The team menu and project menu remain visually unchanged. The team menu is
rendered within the switcher row; the project options menu is portaled outside
the Dashboard root. R1-C1 styles neither menu's contents.

## Remaining coverage limits

- The separate team-options trigger is not rendered for the personal-team
  account, so that conditional control was not captured.
- No sidebar navigation icons exist in this version. Icon-specific active
  navigation styling cannot be tested until the application renders such
  icons.
- R1-C1 does not cover portaled menu or dialog styling. That work remains
  deferred to R1-C2.
