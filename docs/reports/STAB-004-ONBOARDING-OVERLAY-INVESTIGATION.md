# STAB-004 Onboarding Overlay Investigation — investigation record

Status: investigation complete; no product source change made; test-harness
correction included.
Base: `3d635b60de94883608efce2ffa25676794257d92` (tree `e5b8c672…`), branch
`deepseek_develop`.

## Scope

Reproduce the historical onboarding overlay issue reported in P0-044 (a
Dashboard blocked by the onboarding modal for a freshly created account),
decide whether it is a product defect, and validate first login, Dashboard,
project creation, file creation, editor entry, onboarding dismissal and
persistence for a fresh synthetic user on the native application. Change
product code only if a defect is demonstrated; do not turn onboarding off to
make browser tests pass; keep the Logos visual design and the Penpot editor.

## Result summary

- The historical blocker reproduces on an isolated native runtime for a fresh
  synthetic account: after first login the Dashboard renders behind the
  onboarding questions modal, and the `new-project-button` click times out
  because `<div class="main_ui_onboarding_questions__modal-overlay">` intercepts
  pointer events. This matches the P0-044 log line.
- The behaviour is the designed Penpot onboarding for accounts that have not
  answered the onboarding questions: the questions modal has no close control
  and no skip, the team choice modal has "Continue without team", and the
  release notes modal is gated on a version that is `"0.0"` in this tree.
- With a fresh account, the full native flow works: question steps advance,
  submit persists, the team choice modal skips, the overlay disappears, project
  creation, file creation, the editor and reloads all work, and the answer
  state persists across reloads. No product defect was demonstrated.
- The P0-044 failure was a harness assumption: the saved session belonged to an
  account that never finished onboarding, while the login helper and the native
  acceptance specs waited only for `dashboard-header`, which renders behind the
  modal. P0-044 itself wrote that Workspace failure was not claimed.
- Test-only correction: a Playwright helper (`native-onboarding.js`) completes
  the native onboarding steps as a real user when they are showing, and the
  seven native acceptance specs call it after their Dashboard wait. Onboarding
  is never disabled by a flag.

## Environment

| Component | Version |
| --- | --- |
| JDK | OpenJDK 27 (`/usr/lib/jvm/java-27-openjdk`) |
| Node.js | 24.13.1 |
| Clojure CLI | 1.12.6.1673 |
| PostgreSQL | 18.7 (own cluster, port 5654, socket `/tmp/stab004`) |
| Valkey | 9.1.2 (port 6504) |
| Playwright | workspace `frontend/node_modules` |
| Chromium | installed under `PLAYWRIGHT_BROWSERS_PATH` |

Runtime layout (isolated, reconstructed after a host reboot):

- backend on `127.0.0.1:3560` (native Clojure app, `PENPOT_FLAGS` with the
  integrations disabled as in STAB-003, plus `enable-registration` and
  `enable-email-verification`; onboarding left at its default, enabled);
- small local Node proxy on `127.0.0.1:3574` (same topology as STAB-003: `/api`,
  `/assets`, `/internal`, `/webhooks`, `/management`, `/dbg`, `/link-preview`,
  `/ws` to the backend, `/ws/notifications` WebSocket upgrade forwarded,
  `js/config.js` and `js/config-render.js` served with the run's
  `penpotFlags`, static assets from `frontend/resources/public` with SPA
  fallback);
- database `penpot_stab004`; nothing shared with other runtimes.

Because the `email-verification` flag is on by default, fresh profiles stay
inactive until activated; the run marked its synthetic profiles active in its
own database (the same approach as STAB-003).

## Reproduction of the historical blocker

Synthetic account 1 registered through the native registration screen
(`?screen=auth-register`), activated in the run database, then logged in through
the native login screen. After login:

- URL `?screen=dashboard-recent&team-id=…`; `dashboard-header` is present;
- the visible overlay is `main_ui_onboarding_questions__modal-overlay`
  ("1/3 | Help us get to know you …");
- clicking `new-project-button` times out after 8000 ms with
  `<div class="main_ui_onboarding_questions__modal-overlay">…</div> intercepts
  pointer events`.

The same result repeated on accounts 2, 3 and 4 when their saved session was
used before onboarding; the overlay is the same.

## Native onboarding flow validation (fresh account)

Run against the native UI of account 1, no flag change:

| Step | Observed |
| --- | --- |
| Questions modal | visible; step titles "Help us get to know you", "Which one of these tools do you use the most?", "Where would you like to get started?"; NEXT enabled after an answer; START enabled at step 3 |
| After submit | `main_ui_onboarding_team_choice__modal-overlay` ("Welcome to Penpot! | What's a team? …"); one skip control "Continue without team" |
| After skip | no overlays; `new-project-button` click OK |
| RPCs | all 200, including two `update-profile-props` and `create-project` |
| Persisted props | `onboarding-viewed true`, `onboarding-questions {role "ux", start-with "wireframing", expected-use "personal", experience-design-tool "invision"}`, `onboarding-questions-answered true`, `release-notes-viewed "0.0"` |
| After reload | no overlays; project rows include the new project; project headline visible |

Post-onboarding product checks on the same account:

- Dashboard listed `New Project 1` and `Drafts`; the new project row opens an
  inline title input (new rows have no `h2` while editing — expected); renaming
  to `STAB004 Project …` shows the heading.
- The project page shows the title, `+ NEW FILE` and the file row.
- `new-file` enters the workspace (`?screen=workspace&…&file-id=…&page-id=…`):
  drawing toolbar, layer tree and viewport controls present, document title
  `New File 1 - Penpot`.
- Reload in the editor keeps the toolbar and the title; reload on the Dashboard
  keeps the project row `STAB004 Project … | 1 file | New File 1`; the project
  page shows the file.
- 0 page errors, 0 failed RPCs, 0 console errors.

## Release-notes modal

`show-release-modal?` requires the flag, `:onboarding-viewed`,
`release-notes-viewed` different from the current `cf/version`, and
`cf/version` not `"0.0"`. This build reports `penpotVersion = "develop"`, and
the profile's `release-notes-viewed` was stored as `"0.0"`, so the modal never
appeared. No change made.

## What the historical failure was

The P0-044 evidence shows the click on `new-project-button` intercepted by
`main_ui_onboarding_questions__modal-overlay`; `frontend-config.js` in that run
carried `penpotFlags = "registration login-with-password logos-organizations
logos-organization-projects logos-branches logos-branch-reviews"` with no
`disable-onboarding`. `parse-flags` in `frontend/src/app/config.cljs` starts
from the defaults in `common/src/app/common/flags.cljc`, where onboarding is
enabled, unless `disable-onboarding` is present. The saved session came from
`frontend/playwright/scripts/logos-auth-state.mjs login`, which waits only for
`dashboard-header`; the overlay renders over it, so the session was saved
before onboarding.

## Harness correction (test only)

New file `frontend/playwright/helpers/native-onboarding.js` exports
`completeOnboardingIfPresent(page)`:

- if the questions overlay is visible, it answers the three steps with the
  native controls (personal use, role combobox "Product or UX design", first
  design tool, first starting point, NEXT/START) and waits for it to close;
- if the team choice overlay is visible, it clicks "Continue without team" and
  waits for it to close;
- returns `{ questions, teamChoice }`; on an account that already finished
  onboarding it does nothing.

The seven native acceptance specs call it after their
`dashboard-header` wait: `logos-native-acceptance.spec.js`,
`logos-native-dashboard-cleanup-acceptance.spec.js`,
`logos-native-dashboard-hierarchy-acceptance.spec.js`,
`logos-native-file-cards-acceptance.spec.js`,
`logos-native-overlay-acceptance.spec.js`,
`logos-native-project-cards-acceptance.spec.js`,
`logos-native-undo-redo-acceptance.spec.js`. The mock-based
`onboarding.spec.js` and `OnboardingPage.js` were not touched. Onboarding is
still on.

## Validation runs

Native spec run command (from `frontend/`, with the overridable variables from
`logos-native-test-paths.js` pointing at the isolated runtime):

```
PLAYWRIGHT_BROWSERS_PATH=… LOGOS_NATIVE_ORIGIN=http://127.0.0.1:3574 \
LOGOS_AUTH_STATE=<state> LOGOS_EVIDENCE_DIR=<evidence> \
npx playwright test --config playwright/logos-native.config.js \
  ui/specs/logos-native-undo-redo-acceptance.spec.js
```

| Run | Session | Result |
| --- | --- | --- |
| 1 | account 3, saved before onboarding | 9.7 s; the helper completed onboarding and the spec steps ran; exit 1 only from console errors caused by the proxy's WebSocket tunnel returning `ERR_INVALID_HTTP_RESPONSE` |
| 2 | account 3, after onboarding | 13.3 s; passed, exit 0 (after the proxy upgrade tunnel was fixed) |
| 3 | account 4, saved before onboarding (fresh) | 9.7 s; passed, exit 0; the helper completed onboarding and persisted it |
| 4 | account 4, after onboarding | 13.4 s; passed, exit 0; helper was a no-op |

Run 1 exposed a problem in the harness proxy, not in the product: the proxy's
`upgrade` handler echoed the client request instead of the backend response, so
the browser reported `ERR_INVALID_HTTP_RESPONSE` and the spec's
`consoleErrors` assertion failed. After the handler was rewritten, the
WebSocket upgrade forwards the backend response and the spec passes. The proxy
was the run's own file, not repository code.

The helper was also checked directly on account 2: on a session saved before
onboarding, `questions: true, teamChoice: true`, overlays gone,
`new-project-button` click OK, two `update-profile-props` 200; after a reload,
both `false`, no overlays.

Evidence retained under
`~/.local/state/dev-runtime/evidence/stab004-onboarding-overlay/` (private;
session state files were deleted after the runs, and the synthetic accounts
exist only in the run database).

## Disposition

No product defect was demonstrated. The historical P0-044 blocker was a
harness assumption about a saved session and a feature flag; the product
onboarding works as designed for a fresh user and the post-onboarding flows
persist. The repository change is test only: the helper and the seven spec call
sites. The native specs were validated on one spec
(`logos-native-undo-redo-acceptance.spec.js`) end to end on the isolated
runtime; the other six changed only by the added helper call and were not run
here.
