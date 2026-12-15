# P0-008C-R3 runtime and regression baseline

Recorded 2026-11-30. Repository HEAD: `b4d2efc006153572f178f82a25181aa191d8ae59`;
branch `logos/ui-aurora-r1d1d2c-file-explorer`. The worktree is not clean: staged
architecture documents and unrelated unstaged Aurora, Workspace, Playwright and
design-system changes are present, so HEAD alone does not describe the served
assets or the working tree. No service was restarted and no renderer rebuild ran
during this iteration.

## Runtime evidence

The documented native configuration was used. PostgreSQL and Valkey were already
running; Nginx, backend and exporter had been started from the documented local
configuration in the previous iteration and were left untouched.

| Service | Evidence | Status |
|---|---|---|
| Nginx | PID 151997, port 3449. Serves `frontend/resources/public` from this checkout. | PASS |
| Backend | PID 153452, cwd `backend/`, port 6060; `/readyz` HTTP 200. | PASS |
| Exporter | PID 153575, cwd `exporter/`, port 6061; `/readyz` HTTP 200. | PASS |
| PostgreSQL | Port 5433; read-only connections accept queries. | PASS |
| Valkey | Port 6380; `PING` returned `PONG`. | PASS |
| Renderer | Frontend and exporter WASM files both hash to `8adfa616bb82f9a7da0dc8d214f67af4ccbb603c65735a067f25b96cf714b629`; no rebuild. | PASS for matching existing files; build reproducibility NOT RUN |

Served `js/main.js` SHA-256 is
`431fa10eb90983b01f90d038504287bdd519cb74811f999d4049a4c4583aa95a`;
served `css/main.css` is
`094612b48b02ed0658e56d32b59fac9f508d132effa9b641afadebc6995b4d95`;
served `index.html` is
`2b5dc48f7933c614b3216eeddca0060b90cf187050be26d57ee17147a24ebd05`.
All three match the on-disk files and respond HTTP 200. Source provenance was
not independently rebuilt.

## Harness repairs applied in this iteration

These are test-harness changes only. No product source, translation or UI code
was changed.

| File | Change | Reason |
|---|---|---|
| `docs/reports/p0-007/text-persistence-smoke.mjs` | Exit text editing through `getByRole("toolbar", { name: "Drawing tools" }).getByRole("button", { name: "Move (V)", exact: true })` instead of the `name: /Move/` regex. | The uncommitted toolbar work added a drag handle whose accessible name also starts with `Move`; the regex matched two controls and raised a strict-mode violation. |
| `docs/reports/p0-007/text-persistence-smoke.mjs` | Hold the pending `update-file` wait so a browser close cannot replace the real interaction error, and print the sanitized error before exit. | The old flow reported `Target page, context or browser has been closed` instead of the true cause. |
| `docs/reports/p0-007/png-content.mjs` (new) | Dependency-free PNG decoder; `inspectPng` returns header size and distinct colour count. | Lets the smoke check PNG content, not only the 8-byte signature. |
| `docs/reports/p0-007/text-persistence-smoke.mjs` | Verify the exported PNG decodes, is at least 2x2, and holds more than one colour. | A blank or truncated export now fails the smoke. |
| `frontend/playwright/ui/specs/logos-native-acceptance.spec.js` | Wrap the smoke subprocess call in `try/catch` and surface the child `stderr` and `stdout`. | A subprocess exit no longer hides the child diagnostic. |
| `frontend/playwright/ui/specs/logos-native-project-cards-acceptance.spec.js` | Scroll the source file and the drop target into view before `dragTo`, aim inside the visible part of the grid, and re-resolve the destination by its heading after the drop. | Playwright scrolls the target into view after the mouse button goes down; that in-flight scroll aborted the HTML5 drag once the target fell below the fold. A successful move also reorders the recent list. Assertions are unchanged. |
| `frontend/playwright/ui/specs/logos-native-undo-redo-acceptance.spec.js` (new) | Undo/redo regression over a disposable project. | Adds the missing Undo/Redo coverage. |

## Repository acceptance suite, 2026-11-30

Command, from `frontend/`:
`PLAYWRIGHT_BROWSERS_PATH=<native browsers> ./node_modules/.bin/playwright test --config playwright/logos-native.config.js`

The previously failing spec was run alone first, then the full configured set.
The authenticated session came from the protected
`logos-auth-state.mjs` helper; no credential, cookie or state file is
reproduced here.

| # | Test | Result |
|---|---|---|
| 1 | `authenticated native Logos Dashboard and Workspace acceptance` | PASS, 18.8s (19.1s when run alone) |
| 2 | `authenticated Dashboard removes promotions and keeps product flows` | PASS, 4.6s |
| 3 | `authenticated Dashboard hierarchy stays clear across supported widths` | PASS, 4.5s |
| 4 | `authenticated Aurora file cards preserve document behavior` | PASS, 6.2s |
| 5 | `authenticated native Dashboard overlay appearance and behavior` | PASS, 4.1s |
| 6 | `authenticated Aurora project cards adapt to content width` | PASS, 25.6s |
| 7 | `authenticated native Workspace undo and redo of a disposable shape` | PASS, 9.0s |

Full suite: 7 passed in 1.2m. Solo re-run of the previously failing spec:
1 passed in 20.0s. Solo re-run of the project-cards spec after the harness fix:
1 passed in 24.3s. Solo re-run of the undo/redo spec after formatting:
1 passed in 8.9s.

### Coverage inside the core spec

| Area | Result |
|---|---|
| Dashboard boot and current served assets | PASS, JS, CSS and HTML hashes above, each HTTP 200 and not from a service worker |
| Project listing and breadcrumb | PASS |
| Click and keyboard navigation | PASS |
| Browser history back and forward | PASS |
| Rename and Drafts | PASS |
| Workspace open | PASS |
| Board, Rectangle and Text creation | PASS |
| Backend save | PASS, `update-file` HTTP 200, 7114ms, header `Saved` |
| Reload and content persistence | PASS, layer tree kept the token, `Rectangle` and `Board`; the canvas rendered the token text |
| PNG export | PASS, `Board.png`, 1043 bytes, 347x350, 2 distinct colours |
| Browser page and console errors | PASS, both empty |
| Save responses | PASS, two `update-file` calls, both HTTP 200 |
| Project and file IDs stable across reload | PASS |

### Undo/redo regression

The new spec creates a private disposable project and file, draws one
`Rectangle`, then drives the application shortcuts.
Result (`r3-undo-redo/undo-redo-result.json`): created 1, after undo 0, after redo
1, persisted after reload 1, redo save `update-file` HTTP 200. Page and console
errors: none. Undo used `Control+z`, redo used `Control+Shift+z`. No application
defect was observed.

## Data inventory

Before any disposable test in this iteration: 3 profiles, 4 teams, 132 projects,
183 files. After every run above: 3 profiles, 4 teams, 144 projects, 197 files.
Deletions in the window: 0 projects, 0 files.

Disposable additions, all created by the specs and left in place as instructed:

- `P0-008B-R2-*-long-project-name-layout-checks-card-actions-at-narrow-widths-live`
  from the core spec and the project-cards spec.
- `D1C-Drop-Target-*` from the project-cards spec.
- `R3-UNDO-REDO-*` from the undo/redo spec.

No existing user design file was opened for writing. One `move-files` call moved
a disposable `New File` between two disposable test projects during drag
diagnosis. Nothing was deleted.

## Gates

| Check | Status | Evidence |
|---|---|---|
| Repository acceptance suite | PASS | 7 of 7 tests passed |
| Previously failing Workspace smoke | PASS | Run alone and inside the suite |
| Undo/redo coverage | PASS | New spec, evidence JSON above |
| PNG content verification | PASS | Decoded 347x350, 2 colours |
| Browser page and console errors | PASS | Empty in both specs |
| Native service health | PASS | Nginx, backend, exporter, PostgreSQL, Valkey |
| Served asset identity | PASS | JS, CSS and HTML match on-disk hashes |
| Unauthorized-access negative test | NOT RUN | No live negative-authorization case was executed |
| Migration backup and restore drill | BLOCKED | No backup or restore drill exists yet |
| Migration ledger | PASS for presence only | 173 named migrations present; this is not restore readiness |
| Renderer rebuild reproducibility | NOT RUN | Existing binaries hashed only |

## Evidence artifacts

- Suite logs: `/tmp/r3fix-core-final.txt`, `/tmp/r3fix-full2.txt`,
  `/tmp/r3fix-pcards-2.txt`, `/tmp/r3fix-undoredo.txt`.
- Structured results: `latest-result.json`, `r3-undo-redo/undo-redo-result.json`
  and the per-spec directories under the native evidence directory.
- Screenshots: `r3-undo-redo/after-create.png`, `after-undo.png`,
  `after-redo.png`, `after-reload.png`, plus the project-cards and overlay shots.

## Decision

LOGOS P0-008C-R3 BASELINE VERIFIED. The repository acceptance suite passes, the
Workspace persistence and export behaviour is confirmed, and Undo/Redo is
covered. The unauthorized-access and migration backup/restore checks remain
unverified and are classified NOT RUN and BLOCKED above.
