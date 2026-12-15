# P0-024 Active Unified Integration Rehearsal

Status: rehearsal complete on an isolated branch. `development` was not advanced,
nothing was pushed or deployed, no Docker or production database was touched, and
no protected checkout was modified. This report records what was integrated, what
was tested, what works, what is missing, and the merge plan.

## 1. Deliverable identity

- Rehearsal branch: `logos/p0-024-unified-rehearsal`
- Worktree: `/home/navidrezadoost/logos-wt/p0-024-rehearsal` (temporary, disposable)
- Base (frozen development SHA): `ff1dfedb1a22ba78a75b5b8b43103c2f721cf57c`
- Backend candidate: `7b5d98b97e2854862daa19759a6a8e0298e7540b` (CF7-F3, incl. its own R1/R2)
- HYG1 test-hygiene source: `072982f2537a50389bc2f200c011fd1973f06a93`
- Rehearsal head after integration and hygiene:
  `f599b01e997eee6d1f262353bb70079615cc65be`

### 1.1 Commit graph (merge-parent evidence)

```
66e013b48bc30801b307844834a71db3def0c2cb
  parents: ff1dfedb1a22ba78a75b5b8b43103c2f721cf57c  (frozen development)
           7b5d98b97e2854862daa19759a6a8e0298e7540b  (CF7-F3 backend candidate)
  subject: Merge CF7-F3 backend security candidate into frozen development

f599b01e997eee6d1f262353bb70079615cc65be
  parent : 66e013b48b
  subject: Apply HYG1 test-hygiene fixes for reproducible rehearsal
```

The merge preserves CF7-F3 ancestry: `7b5d98b97e` is a true merge parent, so the
CF7-F3 work is not squatting on the branch, it is genuinely ancestor-recorded.
The HYG1 changes are re-applied as a single edit commit, not by copying HYG1
history; the commit message records the provenance SHA.

## 2. What the frozen base already contains

Important correction relative to the earlier handover: the frozen development SHA
`ff1dfedb1a` is itself the merge of `b23823edd6` (the Slate-blue skin, polygon/star
geometry, and the toolbar rewrite). So the frontend skin is **already in the base**
and required no integration. The only frontend file that differs between the
frozen base and the rehearsal head is:

```
frontend/src/app/main/ui/workspace/branches.scss   (+3 / -3)
```

That is CF7-F3's branch-bar / merge-dialog styling, inherited through the merge.
No frontend conflict existed to resolve.

## 3. Change inventory (rehearsal head vs frozen base)

`git diff --name-only ff1dfedb1a..HEAD` = 81 files, +21618 / -162 lines.

| Area                    | Files |
|-------------------------|-------|
| Migrations (SQL)        |     2 |
| Backend `src` (non-sql) |    15 |
| Backend tests           |    31 |
| Frontend (`src`)        |     1 |
| Docs                    |    29 |
| scripts / render-wasm   |     3 |

### 3.1 Backend source touched

`binfile/v1.clj`, `binfile/v3.clj`, `http/debug.clj`, `migrations.clj`,
`migrations/sql/0166-…`, `migrations/sql/0167-…`,
`rpc/commands/{binfile,comments,files,files_create,files_update,management,
projects,teams}.clj`, and the review/branch command namespaces
`rpc/commands/logos_branch_reviews.clj` and `rpc/commands/logos_branches.clj`.

### 3.2 Flags (all present in `common/src/app/common/flags.cljc`)

`:logos-organizations`, `:logos-organization-projects`, `:logos-branches`,
`:logos-branch-reviews` — every one resolves after the merge; each Logos RPC fails
closed while its flag is off.

## 4. Migrations and rollback

Registered in `backend/src/app/migrations.clj` at steps 0166 and 0167.

### 0166-add-logos-branch-review-comments.sql
- Adds nullable `review_id uuid` and `review_generation integer` to
  `comment_thread`, plus a partial index where `review_id IS NOT NULL`.
- Additive only. No `NOT NULL`, no backfill, no default. Legacy comment queries
  keep their shape. Rollback = `DROP INDEX` + `DROP COLUMN` (safe; columns are
  nullable and unreferenced by legacy paths when the flag is off).

### 0167-add-logos-branch-handoff.sql
- Creates `logos_branch_handoff` with FKs to `logos_branch_review`, `file`,
  `logos_branch`, plus two indexes.
- Empty-table semantics: a database with no handoffs behaves exactly as before.
  Rollback = `DROP TABLE logos_branch_handoff` (empty in any non-handoff DB).

### Numbering collision — flag for release owner
0166/0167 are new in this lineage. If the on-hold Design System lineage also
lands at 0166/0167, the later-merged branch must renumber to 0168/0169. This is a
merge-order matter, not a rehearsal defect.

## 5. Test evidence (all run in the merged tree, isolated PG 18.7 + Valkey)

### 5.1 Frontend (full suite, no WASM binary present — expected)
- `shadow-cljs compile test` → tests ran to completion.
- **1488 tests, 6295 assertions, 0 failures, 0 errors.**
- Only warning: missing `./shared.js` (WASM artifact; emsdk absent in this
  environment). This is environmental, not an integration defect.
- Stylesheet: real `compileStyles()` produced `main.css` (2.36 MB) containing both
  Slate-blue rules and the CF7-F3 merge-dialog/branch-bar rules → stylesheet
  integration verified.

### 5.2 Backend unit / RPC suites (all pass)

| Suite | Tests / Assertions |
|-------|--------------------|
| rpc-logos-branch-reviews-test | 29 / 194 |
| rpc-logos-branches-test | 55 / 359 |
| rpc-logos-cf7f3-auth-test | 6 / 16 |
| rpc-logos-cf7f3-lock-order-test | 2 / 2 |
| rpc-logos-main-merge-test | 16 / 118 |
| rpc-logos-cf4-ir2-standalone-test | 17 / 120 |
| rpc-logos-cf4-team-revocation-test | 8 / 50 |
| rpc-logos-cf6-unified-authorization-test | 12 / 72 |
| rpc-logos-cf7-move-files-authorization-test | 6 / 26 |
| rpc-logos-cf7-team-writer-serialization-test | 11 / 76 |
| rpc-logos-cf7f2-content-authorization-test | 4 / 14 |
| rpc-logos-cf7f2-file-lifecycle-authorization-test | 9 / 27 |
| rpc-logos-cf7f2-lock-graph-test | 1 / 3 |
| rpc-logos-component-merge-test | 47 / 277 |

### 5.3 Backend real-HTTP acceptance (full Undertow + session/RPC/permission)

| Suite | Tests / Assertions | Notes |
|-------|--------------------|-------|
| rpc-logos-main-merge-http-test | 6 / 79 | real HTTP merge flow |
| rpc-logos-branch-reviews-http-test | 3 / 34 | validates the HYG1 migration-identity fix over HTTP |
| rpc-organization-project-http-test | 27 / 359 | full server boot; isolated DB `penpot_p014a_org_http` @5544, Valkey DB /15 @6388, port 34530 |
| rpc-binfile-export-http-test | 6 / 30 | isolated DB `penpot_p017a_http_export` @5544, Valkey DB /14 @6388, port 34541 |

The last two were environmental blockers in the prior session (missing DB role,
wrong port, non-designated database name). With the designated loopback targets
created — DB names, ports 34530/34541, and a dedicated Valkey on 6388 — both pass.
This confirms the full HTTP stack (login → session → RPC → permission middleware)
works against the merged tree.

## 6. Functional flows exercised

| Flow | Status | Where proven |
|------|--------|--------------|
| Login / session / password flow over HTTP | PASS | org-project + binfile HTTP suites |
| Dashboard / organization listing | PASS | rpc-organization-project-http-test |
| Organization + organization-scoped project | PASS | rpc-organization-project-http-test |
| Standalone + org project file lifecycle | PASS | rpc-logos-cf4-ir2-standalone, files lifecycle suites |
| Branch create / edit | PASS | rpc-logos-branches-test (55 tests) |
| Branch review create / approve / request-changes / cancel | PASS | rpc-logos-branch-reviews-test (29) + http (3) |
| Review rejection of stale revision | PASS | rpc-logos-branch-reviews-test |
| Main merge (conflict gates + revn) | PASS | rpc-logos-main-merge-test + main-merge-http-test |
| Component merge | PASS | rpc-logos-component-merge-test (47) |
| Permissions / authorization matrix | PASS | cf6-unified-authorization, cf7-auth, cf4-team-revocation |
| Library export + debug export boundary | PASS | rpc-binfile-export-http-test |
| Frontend logic / UI / plugins | PASS | 1488-test frontend suite |

Browser-driven E2E (Playwright) was not run: it needs a compiled WASM binary
(`shared.js`), and the emsdk is absent in this environment. Recorded as a
constraint, not a failure.

## 7. Integration defects found and fixed

1. The two change sets (CF7-F3 backend; frontend skin/polygon/toolbar) touch
   **disjoint file sets**. The merge was clean at the three-way level with zero
   conflicting hunks. No hand resolution was required.
2. HYG1: two stale migration-identity assertions in
   `rpc_logos_branch_reviews_http_test.clj` and one missing bracket in
   `exporter/test/exporter_tests/runner.cljs`. Extracted via
   `git show 072982f253 -- <files> | git apply` and applied clean. Provenance
   recorded in the commit message.

No other integration defects surfaced: all 14 unit suites, 2 default HTTP suites,
and the shared HTTP stack compile and pass after the merge.

## 8. Missing RPC / UI wiring (reported, not fixed here)

Developer handoff (R2) is implemented in the backend but **has no frontend
caller**:

- Backend methods present in `rpc/commands/logos_branch_reviews.clj`:
  `create-logos-branch-handoff`, `assign-logos-branch-handoff-developer`,
  `acknowledge-logos-branch-handoff`, `get-logos-branch-handoff`,
  `get-logos-branch-handoffs`.
- Frontend: `grep -rn handoff frontend/src` returns only release-note prose. No
  RPC wiring, no UI surface. This is a missing-UI-wiring gap to be scheduled, not
  a rehearsal blocker.

Branch reviews themselves **are** wired in the frontend
(`frontend/src/app/main/ui/workspace/…/branches.cljs` calls create/approve/
assign/merge/request-changes/cancel, gated on `:logos-branch-reviews`).

## 9. Explicit dependencies on GapGPT security acceptance

This rehearsal integrates **one** security candidate (CF7-F3, `7b5d98b97e`) plus
its own R1/R2. It deliberately does **not** incorporate the competing SEC1
lineage (`2170b150e1ca…`, the separate R1/R2 branch merged into
`development-int`). The rehearsal therefore proves integration and function for
the CF7-F3 path only. Release readiness still depends on:

1. GapGPT accepting CF7-F3 as the basis, or selecting SEC1; only one of the two
   competing security implementations may land.
2. Confirming the R1/R2 semantics CF7-F3 carries (feedback binding, developer
   handoff) match the accepted security model.
3. Migration numbering resolution with the on-hold Design System lineage
   (0166/0167 collision → renumber to 0168/0169 if that lands first).

Do not treat this report as a declaration that the product is secure or
release-ready. It is integration readiness for one candidate.

## 10. Final merge plan (after GapGPT sign-off — NOT executed)

1. If GapGPT accepts CF7-F3: fast-forward/merge `logos/p0-024-unified-rehearsal`
   into `development`. The branch already carries the correct merge parent
   `7b5d98b97e`, so `development` gains the CF7-F3 ancestry and the base's
   frontend work with no squashing.
2. Reconcile migration numbers with any other lineage that reaches 0166/0167.
3. Re-run the full suite on the actual integration target (backend unit + the four
   HTTP suites + frontend 1488) before tagging.
4. The user performs the push from their own shell. The agent does not push.

## 11. Environment notes (for reproduction)

- Backend: JDK 27 (`/usr/lib/jvm/java-27-openjdk`), Clojure via `-M:dev:test`.
- PostgreSQL 18.7 on 5544/5545/5555; Valkey 9.1.2 (6388 started for this run).
- Default backend test env:
  ```
  PENPOT_TEST_DATABASE_URI="postgresql://127.0.0.1:5555/penpot_rehearsalqa1"
  PENPOT_TEST_DATABASE_USERNAME="$USER" PENPOT_TEST_DATABASE_PASSWORD=""
  PENPOT_TEST_REDIS_URI="redis://127.0.0.1:6385/2"
  PENPOT_QA_ALLOW_DESTRUCTIVE_RESET=true
  ```
- Org-project HTTP: `PENPOT_P014A_HTTP_ENABLE=1`, DB
  `postgresql://127.0.0.1:5544/penpot_p014a_org_http`,
  `PENPOT_P014A_HTTP_REDIS_URI=redis://127.0.0.1:6388/15`,
  `PENPOT_P014A_HTTP_PORT=34530`.
- Binfile-export HTTP: DB `penpot_p017a_http_export` @5544,
  `PENPOT_P017A_HTTP_REDIS_URI=redis://127.0.0.1:6388/14`,
  `PENPOT_P017A_HTTP_PORT=34541`.
