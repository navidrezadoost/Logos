# Aurora R1-C2 — Dashboard Menu and Dialog Contract

## Scope

R1-C2 styles the Dashboard's existing menu and confirmation surfaces when the
Aurora preview flag is enabled. It preserves their current routes, labels,
actions, open state, keyboard handling, dismissal, and document behavior. The
preview remains opt-in. No global theme tokens or shared UI package styles
change.

## Ownership and portal map

| Surface | Owner and mount | Aurora boundary |
|---|---|---|
| Project action menu | `dashboard/project_menu.cljs` calls the shared `menu*`. The shared UI `Menu` renders its menu in a React Aria Popover portal. | The Dashboard caller passes `logos-aurora-dashboard-menu` through `menu*`'s existing `class` prop. The class lands on the menu element in the portal. The project stylesheet targets that exact class only under `body.default`. |
| Project right-click menu | `dashboard/projects.cljs` calls the shared `context-menu*`; the shared UI `ContextMenu` portals its menu. | The Dashboard caller passes the same explicit menu class through `context-menu*`'s existing `class` prop. |
| Team and organization switcher | `dashboard/organization_team_switch.cljs` renders the custom `dropdown-menu*` below the team-switcher row. The team-options and organization context menus render in the same Dashboard subtree. | The existing Dashboard root attribute scopes these inline menus. Their current custom classes and event handlers stay in place. |
| Confirmation dialogs | `app.main.ui.modal/modal-container*` mounts dialogs in the shared `:modal` container on `document.body`. A dialog component receives its caller props through `modal-wrapper*`. | Dashboard confirmation callers pass `:logos-aurora-dashboard?` through the existing modal props. `confirm.cljs` adds a local class only when that value is true. The confirm stylesheet requires `body.default` and that local class. |
| Workspace menus and dialogs | Workspace menus use the same shared menu components, and Workspace dialogs use the same modal container and confirmation component. | Workspace callers do not pass either Dashboard Aurora marker, so these surfaces retain their existing styles. |

The team dropdown does not use a portal. The project menus and modal container
do. CSS inheritance from the Dashboard root therefore cannot reach the
portaled elements. The explicit menu class and confirmation prop carry only
the presentation opt-in; they do not copy application state or behavior.

## Visual contract

| Element | Aurora presentation |
|---|---|
| Menu surface | Layered indigo surface, indigo border, and the existing Aurora elevation shadow |
| Menu item | High-contrast text; raised indigo surface on hover and focus |
| Separator | Muted indigo border |
| Selected team | Bright current-team label on the raised surface |
| Destructive action | Coral text remains distinct on hover and focus |
| Keyboard focus | Visible pale-indigo outline; no change to focus order or handlers |
| Disabled item | Muted text and disabled cursor where the existing component renders a disabled item |
| Confirmation surface | Indigo surface, border, and shadow; light text for title and muted body copy |
| Confirmation actions | Existing button variants and actions; the secondary action uses Aurora text and focus colors, while destructive color stays semantic |

Aurora menu and dialog selectors apply only in the dark theme. The light theme
uses the existing Design System values. Styling does not change menu or dialog
positioning, size, padding, overflow, or hit areas.

## Implementation boundary

The shared `@penpot/ui/menu` and modal behaviors are unchanged. Dashboard code
uses their existing class and props seams. The shared confirmation component
adds one optional presentation class; unmarked confirmations keep their
existing classes and styles. The styling changes are confined to Dashboard
stylesheets plus the opt-in confirmation stylesheet rule.

Dashboard confirmation call sites mark their existing generic Confirm
dialogs. Other modal types keep their current component-owned presentation.
No modal is made global, and no class is added to `body`, `.default`, or a
shared portal root.

## Verification

Authenticated browser evidence is kept outside Git with owner-only
permissions at:

`$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence/aurora-r1c2/`

| Check | Result |
|---|---|
| Aurora OFF native acceptance | Pass: 2 Playwright tests; Dashboard, genuine Workspace, editing, save/reload, and PNG export completed. |
| Aurora ON native acceptance | Pass: 2 Playwright tests; same genuine Dashboard and Workspace workflow completed. |
| Project action menu and context menu | Pass: both portal menus use the Aurora surface and fit within the viewport. |
| Team switcher menu | Pass: inline menu and selected-team state use Aurora colors and fit within the viewport. |
| Project confirmation dialog | Pass: opt-in Aurora surface and text colors; Escape restores focus. |
| Keyboard open, Escape dismissal, focus return, and outside-click dismissal | Pass for action menu and confirmation dialog; the team menu also closes on Escape and restores focus. |
| Light-theme isolation | Pass: Aurora selectors require `body.default`; the existing light-theme values remain in force. |
| Viewport bounds and clipping | Pass for the tested project action menu, project context menu, team menu, and confirmation dialog at the acceptance viewport. |
| Workspace and saved document isolation | Pass: native acceptance edited a disposable document, saved, reloaded, and exported PNG in both flag states. |
| Stylelint and Prettier | Pass |
| Native frontend release and asset build | Pass: main and worker release plus application asset build. |
| Clojure formatter | Unavailable: `cljfmt` is not installed in this checkout |

The full acceptance results and screenshots remain in the protected local
evidence directory above. Aurora OFF and ON logs are
`/tmp/logos-r1c2-native-off-final.log` and
`/tmp/logos-r1c2-native-on-final.log`. The ON result records measured menu and
dialog geometry, computed colors, focus restoration, and empty page/console
error lists. The runtime flag was restored to its original empty value after
the ON run.

The authenticated acceptance verified that Nginx served the local frontend
build without a service worker. The browser received HTTP 200 for each asset,
and the served SHA-256 matched the compiled file:

| Asset | SHA-256 |
|---|---|
| `/js/main.js` | `9fd9991a11e0562e5558deba2c9d736860445a3be071928c503148f2f09677e1` |
| `/js/main-dashboard.js` | `4b0e39fc658b94e97ad91acf9e99c3565cf2289d248aad82512ad1b8942ebd78` |
| `/css/main.css` | `d9798b0d2b485a147160f446c3e6b41b7db899b6bd4e723285198912a0f32c65` |

The authenticated flow also verified the Projects breadcrumb destination for
the active Team by click and Enter, browser back/forward, project rename,
Drafts restrictions and navigation, creation of a disposable Design File,
Frame/Rectangle/Text editing, save completion and reload persistence, and PNG
export. The tested Team was `Personal Projects`. Screenshots include
`aurora-project-menu-on.png`, `aurora-project-context-menu-on.png`,
`aurora-team-menu-on.png`, and `aurora-project-confirm-on.png`.

## Coverage limits

- The disposable Personal Projects account does not show the conditional team
  management trigger. Its inline menu rules are source-scoped but could not be
  captured in the authenticated browser.
- These menus do not render a disabled action for this account. Disabled-state
  styling follows the existing `data-disabled` and `aria-disabled` states but
  has no live disabled item to verify.
- Confirmation coverage exercises the existing generic Confirm component.
  Custom Dashboard modal types keep their own component styles and are outside
  this R1-C2 visual slice.
