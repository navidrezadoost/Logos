# P0-008B — Project breadcrumb implementation

**Status:** Fully verified in authenticated native Chromium acceptance.

## Change

- Project file listings render `Projects / {project name}`. The `Projects`
  anchor and its click event use the same rendered team ID. Regular clicks,
  the semantic link destination, browser history, and new tabs therefore
  share one team-scoped route.
- Drafts keeps its protected title without a Projects link. Rename still trims
  names, rejects empty names, and leaves edit mode.
- Component and event tests cover the breadcrumb markup, team-scoped `href`,
  current project name, Drafts, native anchor keyboard semantics, long names,
  team changes, and activation when the global team differs from the rendered
  team.
- R2 adds a native-only Playwright auth-state helper and a real-app acceptance
  spec. The helper uses the normal login form, prompts without echoing the
  password, and stores only Playwright `storageState` outside Git with owner-
  only permissions. The spec compares Chromium's app asset bytes with the
  native Nginx files, exercises project navigation and Drafts, then calls the
  existing Workspace smoke for Frame, Rectangle, Text, save/reload, and PNG
  export.

## Verification

- Starting source commit: `714cd1198568b66a8970a5c6dbc09e873111e386`.
- R1 focused component tests: **PASS**, 6 tests and 15 assertions.
- R1 Dashboard navigation tests: **PASS**, 9 tests and 13 assertions.
- R1 `cljfmt`: **PASS**.
- R1 main and worker frontend release: **PASS**, zero warnings. Stylesheet
  compilation: **PASS**.
- R1 verified Nginx-served hashes match the rebuilt files:
  - `main.js`: `e380a47e861406315519ae8610e1495a4bc119833c2b56ddc97587f607ef651d`
  - `main-dashboard.js`: `f6799f99eccf2b82c7e2606d7cf77f9a6f2906543418cd9cc1316948e32c496a`
  - `main.css`: `84e37b796a7cabccd9e016f5ead5495b8f7b17370d811b2de7503e9ea42160ea`
- R1 runtime probes: Nginx `/` HTTP 200; backend `:6060/readyz` HTTP 200;
  exporter `:6061/readyz` HTTP 200; PostgreSQL `:5433` accepting connections;
  Valkey `:6380` returned `PONG`.
- The existing native Workspace smoke now accepts a private Playwright state
  file as an alternative to password environment variables. It creates Frame,
  Rectangle, and Text in a disposable Workspace, waits for the save signal,
  reloads and verifies layers/rendering, then checks a PNG download.
- R2 Node 24 syntax checks: **PASS**. Prettier checks for the native auth
  helper, Playwright config/spec, shared path helper, and extended Workspace
  smoke: **PASS**.
- R2 runtime recheck: Nginx `/`, backend `:6060/readyz`, and exporter
  `:6061/readyz` returned HTTP 200; PostgreSQL `:5433` accepted connections;
  Valkey `:6380` returned `PONG`. The Nginx config points at this repository's
  `frontend/resources/public`.
  Live Nginx responses for `main.js`, `main-dashboard.js`, and `main.css`
  match the local build byte for byte and the hashes above.
- R2 authenticated browser workflow: **NOT RUN**. All
  `LOGOS_TEST_EMAIL`, `LOGOS_TEST_PASSWORD`, and `LOGOS_TEST_WORKSPACE_URL`
  variables remain unset, and no private storage state exists. No project or
  file was created. No browser profile, password manager, cookie store, or
  unrelated private file was inspected.
- At R2, the auth helper's `status` command confirmed that the state file was
  missing.
  No authenticated screenshot, browser console record, navigation run,
  save/reload result, or export result is claimed.
- At the start of R3, a read-only check found no test profile. SMTP host and
  port were unset while email verification was enabled, so a newly registered
  profile could not receive its verification email. This records the initial
  diagnosis; the account was registered and activated later in R3.
- R3 adds a `register` command to the local Playwright helper for one-time
  account setup through Penpot's normal registration page. It reads the
  password with terminal echo disabled and does not save the password or
  session. Registration and development activation are not part of subsequent
  login or test runs.
- R3 account repair: the authorized profile was absent before normal
  registration, then appeared inactive, unblocked, and not deleted. With SMTP
  unavailable, the existing development SREPL helper
  `app.srepl.main/mark-profile-as-active!` returned `:activated` for that
  email only. A second read-only query confirmed it active. No password,
  authentication code, or unrelated profile changed.
- R3's first browser attempt used `/?screen=dashboard-recent` without a Team
  ID. That route rendered a 404 even though the private state file contained a
  valid session. The helper and acceptance spec now start at `/`, where Penpot
  routes the active profile to its Dashboard. `status` now confirms the saved
  session is valid.
- The native acceptance config initially discovered zero tests because
  `testDir` pointed to a nested path relative to the config file. R3 corrected
  it to `./ui/specs`; Playwright now discovers the acceptance test.
- R3 authenticated Chromium acceptance: **PASS** against
  `http://127.0.0.1:3449/`. It verified the Dashboard and Team, the Projects
  breadcrumb destination, click and keyboard activation, browser back/forward,
  project rename from the Dashboard and breadcrumb, and protected Drafts
  behavior. It opened the genuine Workspace and drew the Frame (shown as
  “Board” in this Penpot version), Rectangle, and Text. The save request
  returned HTTP 200; reload retained all three shapes and text; authenticated
  PNG export produced `Board.png` (1,043 bytes). Page and console error arrays
  were empty.
- The acceptance run confirmed Nginx-served `main.js`,
  `main-dashboard.js`, and `main.css` matched the current local build hashes
  byte for byte. All returned HTTP 200 and did not come from a service worker.
- Browser evidence is outside Git with owner-only permissions. The breadcrumb
  screenshot is
  `$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence/authenticated-project-listing-1795266551733.png`.
  The sanitized result is `latest-result.json`; the Workspace URL and reopened
  Workspace screenshots are recorded in `latest-run.json` and the evidence
  directory.

## One-time test-account setup

Registration and development activation are one-time setup. The authorized
test profile already exists and is active. Do not register or activate it
again. For a new disposable profile only, use Penpot's normal registration
form through the helper. If verification is pending because SMTP is absent,
first confirm the exact profile state and then use the existing development
SREPL activation helper. Do not alter passwords, auth settings, or other
profiles.

## Subsequent login and acceptance

For each browser session, run login from the Logos frontend directory. The
password is entered only at the no-echo prompt and is not saved.

```sh
source "$HOME/.nvm/nvm.sh"
nvm use 24.22.3
cd "$HOME/Documents/Github/Logos/frontend"
node playwright/scripts/logos-auth-state.mjs login
node playwright/scripts/logos-auth-state.mjs status
./node_modules/.bin/playwright test --config playwright/logos-native.config.js
```

The state file is
`$HOME/.local/state/logos-penpot-native/p0-008b-browser/storage-state.json`
with mode `0600` in an owner-only directory. Use the helper's `logout` command
to invalidate the server session through the app and delete the local state.
Use `clear` to delete only the local state file. If the session expires, run
`login` again. The test saves screenshots and sanitized results outside the
repository under `$HOME/.local/state/logos-penpot-native/p0-008b-browser/evidence`.

Each authenticated run creates a uniquely named `P0-008B-R2-*` project and a
Design File. Failed and successful attempts leave these resources in the
disposable account for review. Remove them through the Dashboard when it is
safe to do so.

## Acceptance result

**LOGOS P0-008B FULLY VERIFIED** — R1 source behavior and focused tests passed.
R3 verified the registered and activated disposable account, valid protected
session, current deployed assets, authenticated Dashboard and breadcrumb
navigation, rename and Drafts behavior, genuine Workspace editing, save/reload,
and PNG export in Chromium. The latest run had no page or console errors.
