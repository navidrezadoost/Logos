# P0-015B — Binfile Export Security Contract & Integrity Verification

Status: COMPLETE, tested, ready for review.
Branch: `logos/p0-015b-export-security-hardening`
Baseline: `54fd206448` (P0-015A, itself based on `74f4e307977f`).

## 1. Why this ticket follows P0-015A

P0-015A authorized linked libraries on `export-binfile` by **dropping** any
library the caller cannot read, then shipping a reduced archive. It closed the
direct disclosure but left two questions: (a) is a reduced archive consistent
across an export/import round-trip, and (b) what happens to a user-reachable
export that supplies no read predicate at all (the fail-open case).

This ticket answers both. The integrity answer rules the design.

## 2. Export call graph (source-verified at `54fd206448`)

Two callers reach `app.binfile.v3/export-files!`, the only serializer for the
export RPC:

- `app.rpc.commands.binfile/export-binfile` — the user-facing RPC. It runs
  `files/check-read-permissions!` on the **root file**, then attaches
  `::bfc/library-access-fn` (a read predicate built from the caller's
  `profile-id`) and calls `bf.v3/export-files!`.
- `app.http.debug/export-handler` (`/dbg/file-export`) — admin/dev gated by the
  `/dbg` `with-authorization` middleware (email in `:admins`, or any logged-in
  user in `devenv`). It exports arbitrary `file-ids` and, historically, did not
  set `export-type`, so its include-libraries path was dead. It is a trusted
  internal tool.

`app.binfile.v1/export-files!` is not called from any client path at baseline.
Its `:v1/metadata` section had the same `include-libraries` expansion as v3, so
it receives the same gate as defense-in-depth.

Inside v3, files are serialized as **separate per-shape entries**
`files/<file-id>/pages/<page-id>/<shape-id>.json`, not inside the file
manifest. A shape that instances a component keeps `:component-file` (and
`:component-id`, `:shape-ref`, `:component-root`) pointing at the library file
id. Import reads the shape entries as-is and relinks through an index whose
`lookup-index` returns the **original id when the id is not in the index**,
i.e. it leaves a dangling reference to a file that is not in the zip.

## 3. Integrity evidence (the key finding)

The reduced archive is not consistent. The captured test
`dropped-library-leaves-dangling-component-ref` (kept as a reproduction in the
integrity suite history) showed that after P0-015A dropped an unreadable
library, the root file's per-shape entry still carried the victim library id.
On import, `lookup-index` keeps that id unchanged, so the imported file now
references a file that does not exist.

- If only the manifest file (`files/<fid>.json`) were scanned, the leak would
  look closed. Scanning **every** zip entry (manifest, pages, shapes, media,
  colors, components) shows the reference survives.
- Therefore the P0-015A "subset" behavior is unsafe as an integrity contract.

## 4. Selected contract — Contract A (atomic denial)

An `:include-libraries` export either exports **every** linked library the
caller may read, or refuses the whole export. It never writes a reduced
archive.

Rationale:

- Any reduction breaks the round-trip (section 3). Contract B (silent
  exclusion) would need `lookup-index` to strip dangling references, which is a
  broad change to import and is out of this ticket's scope.
- Atomic denial is a clean, small change at the one place the library set is
  known (`export-files` / `:v1/metadata`).
- Compatibility: a user exporting a file that links a library they cannot read
  now gets a clean denial instead of a broken, partially importable archive.
  A user who can read everything is unaffected. Trusted internal/admin callers
  are unaffected.

### Trusted-vs-user policy (fail closed)

`assert-library-access!` (v3 and v1) decides per export:

1. `::bfc/trusted-export? true` → allowed (explicit internal/admin marker). The
   `/dbg/file-export` handler sets it.
2. `::bfc/library-access-fn` present → every `(bfc/get-libraries cfg ids)` id
   must pass; any failure raises `:not-found :object-not-found`, the same
   error a native permission miss raises. The RPC command supplies it.
3. Neither → raise `:validation :unauthorized-export`. A missing predicate is
   **never** treated as trusted; previously absence meant "keep every
   library", which is the fail-open this ticket closes.

The denial error carries no library id (existence is not disclosed).

## 5. Concurrency window (documented residual)

The root read check runs in the RPC method before the SSE stream starts; the
per-library check runs inside `export-files` just before serialization.
Between them, and during the long serialization, a grant could be revoked. The
file reads use `lock-for-update?` per file, but there is no lock across the
whole library set or across the export duration. A revocation mid-export is
therefore a residual race, not a correctness bug in the gate: at the moment
the check runs, every included library is authorized. Closing the window fully
would need a set-wide lock and is out of scope.

## 6. Regression results (all commands redirected to files first)

Database: `penpot_p015b_tests` on `127.0.0.1:5544`. Redis: `6388/6`.
Java: `/usr/lib/jvm/java-27-openjdk`.

| Suite | Tests | Assertions | Failures |
|---|---|---|---|
| `rpc-binfile-export-integrity-test` (new) | 14 | 90 | 0 |
| `rpc-binfile-library-export-authorization-test` (P0-015A, reconciled) | 8 | 39 | 0 |
| `rpc-binfile-test` | 8 | 33 | 0 |
| `binfile-test` (added `trusted-export?` to include-libraries call sites) | 69 | 364 | 0 |
| `binfile-svg-test` + `rpc-file-security-test` | 25 | 152 | 0 |
| `rpc-organization-owner-permissions-test` + `rpc-logos-organizations-test` | 22 | 137 | 0 (2 env-gated no-ops) |
| `rpc-organization-project-permissions-test` | 4 | 24 | 6 (pre-existing) |

### Pre-existing failure classification

`rpc-organization-project-permissions-test` has 6 failures that reproduce
identically on the pristine baseline `74f4e307` (`4 tests, 24 assertions, 6
failures`). Cause: the test predates the org-owner permission layer;
`get-file-read-permissions` now also calls `branch-access-enabled?` and
`get-organization-owner-permissions`, which the test's `db/exec-one!` stubs do
not satisfy. The test file is byte-identical between baseline and this branch.
Outside the modified boundary → classified pre-existing, not a regression.

`rpc-organization-project-isolated-test` runs only when
`LOGOS_P0011B_ISOLATED_JDBC_URL` points at a separate live database. Without it
the tests are no-ops ("Test ran without assertions"), which is an environment
gate, not a regression.

## 7. Caller policy table

| Caller | Reaches | Sets predicate | Sets trust | Outcome for unreadable library |
|---|---|---|---|---|
| `export-binfile` RPC (user) | v3 | yes | no | atomic denial |
| `/dbg/file-export` (admin/dev) | v3 | no | yes | exported (trusted) |
| v1 `export-files!` (internal) | v1 | must | must | fail closed without one |
| existing test helpers | v3 | — | yes | unchanged |

## 8. Remaining risks

- Mid-export revocation race (section 5).
- The `:link-later` and `:merge-libraries` export types do not read whole
  linked libraries through `get-libraries` for inclusion; they keep native
  behavior and are covered by `native-export-type-unchanged`.
- `sql:get-libraries` does not filter tombstoned libraries; a tombstoned
  library linked into an export is still read with `include-deleted? true`.
  That is native behavior, orthogonal to authorization, and unchanged here.

## 9. Commit

Branch head commit on `logos/p0-015b-export-security-hardening`:
`:bug: Make binfile library export atomic and fail closed`.
A report cannot embed its own commit SHA reliably (amending the report
changes the SHA), so read it with `git rev-parse HEAD` on the branch.
