# LOGOS V1-F2 — File Explorer Functional Gap Qualification

Status: authoring candidate ready for independent review. Not pushed, not
merged, not deployed.

Baseline: `74f4e307977f132f3b06fa011bd5abe4c92281b9`
(`logos/ui-aurora-r1d1d2c-file-explorer`).

Branch: `logos/v1-f2-file-explorer-gap`
Worktree: `/home/navidrezadoost/logos-wt/v1-f2-file-explorer-gap`

## Scope

This report closes the one functional gap found in the File Explorer
keyboard path and records native build and test evidence for it. It does not
claim full File Explorer acceptance; that needs an independent review.

The File Explorer code lives in the base commit across these files:

- `frontend/src/app/main/ui/dashboard/files.cljs`
- `frontend/src/app/main/ui/dashboard/grid.cljs`
- `frontend/src/app/main/ui/dashboard/placeholder.cljs`
- `frontend/src/app/main/ui/dashboard/file_menu.cljs`

Committed acceptance spec:
`frontend/playwright/ui/specs/logos-native-file-cards-acceptance.spec.js`.

## Functional matrix

| # | Capability                | State | Evidence |
|---|---------------------------|-------|----------|
| 1 | Display files/projects    | ok    | grid.cljs grid/line-grid; committed spec |
| 2 | Folder/hierarchy          | partial | Drafts/Projects nav only; no nested folders (out of V1-F2 scope) |
| 3 | Create / rename           | ok    | files.cljs create; inline-edition rename; spec |
| 4 | Open in workspace         | ok    | Enter, double-click, global Enter; spec |
| 5 | Delete / restore          | ok    | file_menu.cljs actions |
| 6 | Selection state           | ok    | toggle-file-select; shift range; spec |
| 7 | Loading / empty / error   | ok    | placeholder.cljs loaders/empty; errors via notifications |
| 8 | Permissions               | ok    | `can-edit` gating across actions |
| 9 | Responsive                | ok    | measured at 1600/1280/960/720 in spec |
| 10| Keyboard / a11y           | **fixed** | this report |

## Defect and fix

### Defect

In `grid-item*` `on-key-down` (`grid.cljs`), the handler called
`dom/stop-propagation` on every key, activated the card only on `Enter`, and
carried a `;; TODO Fix this` for arrow handling. A card with `role="button"`
must activate on both `Enter` and `Space`. Before the fix `Space` did
nothing, and the blanket `stop-propagation` swallowed `Tab` and `Escape`.

### Fix (minimal)

`on-key-down` now:

- activates (navigates) on `Enter` **or** `Space`, calling
  `stop-propagation` and `prevent-default` only for those two keys;
- keeps range selection on `Shift`+arrow, swallowing only those events;
- lets `Tab`, `Escape`, and other keys keep their default behavior.

No other file logic changed. The change is orthogonal to the uncommitted
Dashboard `grid.scss` / `placeholder.scss` (Aurora Libraries styling), so it
merges cleanly with that work.

### Regression test

Added a `Space`-activation step to the committed spec
`logos-native-file-cards-acceptance.spec.js`, next to the existing `Enter`
step: focus the card, press `Space`, and assert the workspace opens.

## Changeset

Tracked files changed (2):

- `frontend/src/app/main/ui/dashboard/grid.cljs`
  (sha256 `c245a0d3d09d32267e5b3beaa7e0d4f6c2813086c55f6fa6bbf2c21f31523617`)
- `frontend/playwright/ui/specs/logos-native-file-cards-acceptance.spec.js`
  (sha256 `7fcedc0319e73f97d4fb9b0f59f74592f0ac26cad882220867998544ea057bfe`)

`git diff --stat`:

```
...logos-native-file-cards-acceptance.spec.js | 23 +++++++++++++
frontend/src/app/main/ui/dashboard/grid.cljs  | 15 +++++++++++---
2 files changed, 35 insertions(+), 3 deletions(-)
```

## Native qualification

Environment: node v24.13.1, pnpm 12.16.1, JDK 27, emcc 4.0.6
(`~/.cache/logos-p014b1-r3/emsdk`).

Build steps run in the worktree:

- `pnpm install --ignore-scripts` — ok.
- `@penpot/ui` build — ok; `dist/ui.css` copied to
  `resources/public/css/ui.css`.
- `plugins-runtime` build — ok.
- render-wasm via `.q3-build-wrapper.sh frontend` — ok.
- `build:app:assets` — ok.
- `build:app:main` (`release main worker`) — ok, 0 warnings.
- `build:app:libs` — ok, 0 warnings.

Build note: the base commit fails `build:app:assets` with
"Undefined variable" because `workspace/branches.scss` references
`deprecated.$s-600`, which `spacing.scss` never defined. V1-Q3
(`e2d728f66d`) fixes this with a one-line `$s-600` token. For this
qualification the token was added in the working tree only and is **not**
part of the V1-F2 commit; Q3 owns that change.

### Frontend test suite

`clojure -M:dev:shadow-cljs compile test` then `node target/tests/test.js`:

```
Ran 1482 tests containing 6231 assertions.
0 failures, 0 errors.
```

### Keyboard contract (jsdom)

The patched handler conditionals were exercised in jsdom against the same
`kbd` predicates (`is-key?` compares `event.key` with `===`). 14 of 14
assertions passed:

- `Enter` -> navigate, preventDefault;
- `Space` -> navigate, preventDefault (the fix);
- `Tab` -> no navigate, not prevented, not stopPropagation;
- `Escape` -> not prevented;
- `Shift+ArrowDown` -> select;
- `ArrowDown` -> no select, not prevented.

Control run of the original handler logic confirmed the defect: `Space` did
not navigate and `Tab` was stop-propagated.

The full authenticated Playwright spec needs a live backend plus a saved
native session (state at `127.0.0.1:3449`). No backend was running for this
authoring pass, and the saved session is older than the run date, so the
authenticated browser run is **NOT VERIFIED** here. It is the required next
step in an environment with the native runtime up.

## Remaining UX / a11y work

- Roving focus / arrow-key focus movement across cards (the old `TODO`). The
  current model keeps a focusable card only when the Aurora preview flag is on;
  range selection is anchored on the focused card. A full roving-tabindex model
  is a follow-up, tracked here.
- Nested folder hierarchy (matrix row 2) remains out of scope for V1-F2.

## Safe integration strategy

- The F2 commit touches only `grid.cljs` and the spec. It does not touch the
  self-contained CSS commits (`grid.scss`, `placeholder.scss`) or the
  workspace/toolbar files, so it can land before or after those independently.
- Q3's `$s-600` token must land for the asset build to succeed on this base;
  F2 does not duplicate it.

## Guarantees

- No push, no merge, no deploy, no Docker.
- No change to the protected primary checkout or its dirty entries.
- No change to frozen branches (V1-F1, Q2, Q3, RC1) or their commits.
