# P0-012E — Branch Workspace UI & Merge Workflow

**State: P0-012E COMPLETE — BRANCH WORKSPACE E2E VERIFIED.**
The native Branch lifecycle, read-only three-way preview and safe non-Main
merge now have a Workspace surface: a Branch selector, a Create Branch
dialog, a Compare & Merge dialog and a safe Merge action. All of it is gated
by `:logos-branches` and calls only the existing Branch RPCs. No live
migration, deployment, feature activation or push was done. Live PostgreSQL
`5433` and the live frontend were not started or touched. Live feature flags
stay OFF.

## Runtime evidence

| Fact | Value |
|---|---|
| Base revision | `3355d76e4f` |
| PostgreSQL | 18.6 on `127.0.0.1:5544`, database `penpot_p012e_browser` |
| Migration ledger | 176; latest `0161-add-logos-branch-tables` (isolated database only) |
| New migration | none — the UI reuses the existing Branch schema and RPCs |
| Backend runtime | isolated `127.0.0.1:6073`, `:logos-branches` + Organization flags on, workers/SMTP/webhooks/REPLs off |
| Frontend runtime | isolated proxy `127.0.0.1:4479` (flag on) and `127.0.0.1:4480` (branch flag off) |
| Live runtime | `5433` not listening; no live write, migration or restart |
| Formatting | `cljfmt 0.13.0 check` — all changed Clojure files formatted correctly |
| SCSS lint | `stylelint 17` — `branches.scss` clean |
| Lint | `clj-kondo` is not installed in this environment; `pnpm run lint:clj` cannot run (unverified) |
| Backend suite | `backend-tests.rpc-logos-branches-test` — 46 tests, 283 assertions, 0 failures |
| Browser suite | `logos-branch-workspace.spec.js` — 10 tests, 10 passed |
| Frontend compile | `shadow-cljs compile main` — 0 warnings |

The `cljfmt` binary is missing, so formatting was verified by running the
cached `dev.weavejester/cljfmt 0.13.0` jar through the Clojure toolchain
against the repository `.cljfmt.edn`.

## What changed

- **`frontend/src/app/main/ui/workspace/branches.cljs`** (new) — the Branch
  bar, Create Branch dialog and Compare & Merge dialog. The bar lists the
  branches of the lineage root, shows the current branch, and switches by a
  normal Workspace navigation keyed on the branch working file id. The merge
  dialog submits only the preview context and digest the server returned.
- **`frontend/src/app/main/ui/workspace/branches.scss`** (new) — styles for
  the bar and dialogs.
- **`frontend/src/app/main/ui/workspace.cljs`** — renders `branch-bar*` when
  the file is loaded and `:logos-branches` is on, and threads `source-file-id`
  through `workspace*`/`workspace-page*`.
- **`frontend/src/app/main/ui.cljs`** — parses `source-file-id` from the
  query and passes it to `workspace-page*`.
- **`frontend/translations/en.po`** — 47 `logos.branches.*` keys.
- **`backend/src/app/rpc/commands/logos_branches.clj`** — adds a read-only
  `prior-merge?` check, exposes `:prior-merge?` in the preview result and
  digest, and rejects a repeated automatic merge with `:merge-prior-merge`.
- **`backend/test/backend_tests/rpc_logos_branches_test.clj`** — adds
  `merge-repeat-after-merge-is-blocked`.
- **`frontend/playwright/logos-branches.config.js`** and
  **`frontend/playwright/ui/specs/logos-branch-workspace.spec.js`** (new) —
  the isolated browser suite.

## 1. Branch navigation

The selector lists every accessible branch of the lineage root. The current
branch is read from the URL `file-id`; the lineage root is `source-file-id`.
A normal File open has no `source-file-id`, so the File itself is the root
(Main). Switching branch is `rt/nav :workspace` with the branch working file
id, so the native File load, persistence and websocket lifecycle run
unchanged. Branch identity survives reload and direct links because it lives
in the URL. A branch working file never appears in `get-project-files`; that
query already excludes `logos_branch.branch_file_id` rows where `is_main` is
false.

## 2. Branch creation

Create Branch calls `create-logos-branch` with the lineage root and, when the
current branch is not Main, the current branch id as `source-branch-id`.
Server-side validation is unchanged. The dialog maps the server error codes
to messages: duplicate name, archived parent, invalid ancestry, feature
disabled and authorization failure. On success it navigates to the new
branch workspace.

## 3. Merge preview UI

Compare & Merge calls `get-logos-branch-merge-preview` and shows the source,
target and base revisions, the change counts by category, up to 25 change
rows with page/object context, and a blocker list. Blockers cover a non-`ok`
status, truncation, a prior merge, conflicts and unsupported changes. The
preview is the only source of truth; the UI never builds a plan.

## 4. Safe merge UI

Merge calls `merge-logos-branch` with the preview's branch ids, revisions and
digest. Main is never a candidate target: the target list excludes `is-main`
branches and the dialog states that merging into Main is not supported. Merge
is disabled for conflicts, unsupported changes, truncation, a prior merge, a
read-only user, or an in-flight request. A stale-preview rejection shows the
stale notice and reloads a fresh preview. A no-op result shows "Nothing to
merge". A successful merge reloads the target workspace when the target is
the open file.

## 5. Lifecycle and native collaboration

Because switching is a normal Workspace navigation keyed on the branch
working file id, native File subscriptions, thumbnails, history and editor
state transition the same way they do for any File. The browser suite covers
Main → Branch → Main, reload, and a direct link to the branch URL. Editing a
branch does not change Main (verified directly against `get-file`).

## 6. Repeated merge and snapshot retention

**Repeated merge.** The fork base is fixed at branch creation. After a merge
of a pair, that base no longer matches the target, so the next preview can
misclassify already-merged changes. The `merge-repeat-after-merge-is-blocked`
test shows the exact scenario:

1. Branch A and B from Main.
2. A sets `x=2`; the first merge applies it to B.
3. Re-preview the same pair with no further change: status `ok`,
   `prior-merge?` true, no conflict.
4. Advance A to `x=3`. The fixed base still holds `x=1`, so the already
   merged `x=2` on B looks independent and `x=3` conflicts.

To keep automatic merge safe, `prior-merge?` is true when either working file
already holds a system merge snapshot naming one of the two branches, and
`merge-logos-branch` refuses with `:merge-prior-merge`, writing nothing. The
UI shows this as a blocker. The merge-history correction belongs to the
Review/Merge phase; this slice only blocks the unsafe case.

**System merge snapshot retention.** `fsnap/create!` with
`created-by "system"` sets `deleted-at = now + deletion-delay`. The default
`deletion-delay` is 7 days (`cf/get-deletion-delay`). Merge snapshots are
created with `created-by "system"`, so they are soft-deleted after that
window. Fork snapshots are created with `created-by "branch"`, which sets no
`deleted-at`, so they are retained. The `prior-merge?` check reads the
`file_change` merge label, which is independent of the snapshot's
`deleted-at`.

## 7. Acceptance

Browser suite (isolated runtime, real signed sessions):

| Check | Result |
|---|---|
| Create a Branch through the UI | pass |
| Switch Main → Branch → Main | pass |
| Create a Branch from another Branch | pass |
| Workspace editing independence (branch edit leaves Main) | pass |
| Browser reload and direct-link navigation | pass |
| Read-only grantee sees the bar without create/merge | pass |
| Organization Project grant and revocation (viewer) | pass |
| Merge Preview display | pass |
| Successful non-Main Merge | pass |
| Conflict and unsupported Merge blocking | pass |
| Stale Preview rejection | pass |
| No-op Merge | pass |
| Standalone Project compatibility | pass |
| Feature flag OFF hides the bar | pass |

Backend: `backend-tests.rpc-logos-branches-test` — 46 tests, 283 assertions,
0 failures. Only this directly affected suite was run, per the constraints.

## 8. Remaining activation blockers

- Live activation still depends on the P0-010B3 credential and browser
  findings; this slice did not touch Live.
- Repeated automatic merge of an already-merged pair is intentionally
  blocked until merge history is corrected in the Review/Merge phase.
- `clj-kondo` is not installed, so static Clojure lint is unverified here.
- Pre-existing unrelated baseline failures (project deletion, clone-template,
  the hardcoded-ledger organization HTTP test) are unchanged and were not
  re-run.

## Next development target

Review and Merge history: replace the fixed fork base with a durable merge
base so a pair can be merged repeatedly, then add Review and Approval on top
of the preview contract. Not implemented in this slice.
