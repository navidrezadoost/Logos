# LOGOS R31 — Project Soft-Delete Read Contract Review

**Issue:** #150
**Branch:** `development`
**Review SHA:** `8dffc31cdbade0cf3a1b0b6513266495b0b37b40`
**Remote SHA observed:** `461899d2f9d04ce4746e306616fa7d59ae5f50f6`
**Status:** COMPLETE (read-only contract review)

## Scope and preflight

The canonical checkout is on `development` at the expected R30C commit. The
working tree was clean before this report. A fresh `git ls-remote` through the
approved local proxy returned remote `development` at
`461899d2f9d04ce4746e306616fa7d59ae5f50f6`. R25 through R30C remain ancestors
of the local HEAD. No source, test, workflow, database, or authorization file
was changed by this review.

## Current API behavior

`get-project-files` is an ordinary active-project read. The RPC first calls
`projects/check-read-permissions!` at
`backend/src/app/rpc/commands/files.clj:561-568`. The permission resolver calls
`db/get` at `backend/src/app/rpc/commands/projects.clj:78-85`.

`db/get` uses `get*`, whose default `::remove-deleted` behavior removes rows
with a non-nil `deleted_at` at `backend/src/app/db.clj:420-441`. Therefore a
soft-deleted Project is treated as absent before any permission row can grant
access. The ordinary file query itself excludes deleted files at
`backend/src/app/rpc/commands/files.clj:527-548`.

A hard-deleted Project is also absent and produces the same not-found response.
Unauthorized reads use the same not-found family under the repository
permission contract. This keeps object existence from being disclosed.

## Reproduction evidence

The focused run used disposable services only:

- PostgreSQL 17.12 (`r29-postgres`, database `penpot_ci_qa1`)
- Valkey 9 (`r29-valkey`, logical database 1)
- `PENPOT_FLAGS=enable-backend-asserts`
- `PENPOT_TEST_DATABASE_DISPOSABLE=true`
- `PENPOT_QA_ALLOW_DESTRUCTIVE_RESET=true`

Command:

```text
clojure -M:dev:test --focus :backend-tests.rpc-project-test/test-deletion \
  --no-randomize --reporter kaocha.report/documentation
```

Result: **1 test, 13 assertions, 1 failure, 0 errors, exit code 1**.

The failing assertion is at
`backend/test/backend_tests/rpc_project_test.clj:224`. The test expects
`get-project-files` to return an empty vector after soft deletion. The actual
error is:

```text
:type :not-found
:code :object-not-found
:table :project
```

The stack is `app.db/get` →
`app.rpc.commands.projects/get-read-permissions` →
`app.rpc.commands.files/get-project-files`. The later hard-delete assertion at
`backend/test/backend_tests/rpc_project_test.clj:233-242` already expects
not-found. The whole project namespace reproduced the same known mismatch:
**10 tests, 56 assertions, 1 failure**.

## Product and security evidence

The repository separates ordinary project/file reads from Trash operations:

- `get-projects` intentionally exposes recoverable project rows, documented at
  `backend/src/app/rpc/commands/projects.clj:179-192`.
- `get-team-deleted-files` is a separate command at
  `backend/src/app/rpc/commands/files.clj:1122-1169`. It derives discoverable
  project IDs with `include-deleted? true`, checks team read access, and
  returns deleted content for Trash/recovery UI.
- `restore-deleted-team-files` is a separate edit-authorized mutation at
  `backend/src/app/rpc/commands/files.clj:1754-1791`.
- The product audit describes the Deleted section as a permission-gated Trash
  area with restore and permanent-delete actions, not as ordinary project
  browsing (`docs/reports/p0-008/PROJECT_UX_AUDIT.md:55-67`).
- The Organization Project HTTP test proves that a soft-deleted Organization
  Project revokes both Project and File reads, even for a previously granted
  reader (`backend/test/backend_tests/rpc_organization_project_http_test.clj:464-483`).
- Organization permission tests state that a stale direct grant cannot
  authorize a soft-deleted Project (`backend/test/backend_tests/rpc_organization_project_permissions_test.clj:105-124`).
- The authorization memory requires failed permission checks to raise
  not-found/object-not-found to avoid leaking object existence.

These sources support a single rule: normal read APIs do not reopen a deleted
Project. Trash/recovery APIs may inspect recoverable rows only after their own
team/project authorization checks.

## Contract options

### Option A — Fail-closed not-found (recommended)

`get-project-files` returns not-found for a soft-deleted Project, a hard-deleted
Project, a nonexistent Project, and an unauthorized Project. Active authorized
Projects continue to return their live files. Recovery remains available only
through the explicit Trash commands.

Security properties:

- Keeps missing and unauthorized objects indistinguishable.
- Prevents stale direct grants, team membership, or Organization grants from
  reopening deleted content through a normal read route.
- Preserves the existing Organization Project and file permission behavior.
- Avoids making a deleted Project row a general-purpose authorization context.

Compatibility cost: the historical `test-deletion` assertion for an empty list
must be revised after CTO approval. That is a contract-test correction, not a
production permission change.

### Option B — Authorized empty listing

A soft-deleted Project could return `[]` after a separate authorization lookup
that deliberately reads the deleted row. This would need an explicit and
stable permission source, revocation semantics, and protection against
unauthorized enumeration. Hard-deleted and unauthorized Projects would still
need not-found.

This option adds a second read contract to the ordinary file-listing API,
requires deleted-row permission code, and conflicts with the current
Organization Project tests that revoke reads immediately on soft deletion. No
current source establishes a product requirement for it. The legacy assertion
alone is insufficient evidence to choose it.

## Recommended contract

Adopt **Option A** for `get-project-files` and other ordinary Project/File read
routes. Treat the current not-found behavior as the security baseline. Keep
soft-deleted rows visible only to explicitly authorized Trash/recovery commands.
Do not change permission predicates or enable Team-derived runtime access.

The minimal implementation scope after CTO approval is:

1. Keep `projects/get-read-permissions` fail-closed for deleted Projects.
2. Update `rpc_project_test/test-deletion` to assert not-found immediately
   after soft deletion and retain the existing hard-delete not-found check.
3. Add focused negative coverage for ordinary reads of deleted Projects.
4. Keep Trash listing and restore tests as the only positive deleted-content
   path, with their existing team edit/read checks.
5. Verify Organization Project direct grants, Team-only membership, and grant
   revocation remain denied after soft deletion.

No production code change is required to enforce Option A in the current
implementation unless a later audit finds another ordinary read route that
uses `::remove-deleted false`.

## Required regression matrix

| Caller and object state | Ordinary `get-project-files` | Trash/recovery path |
|---|---|---|
| Project owner, active | normal file list | not applicable |
| Project editor, active | normal file list | not applicable |
| Read-only grantee, active | normal file list | not applicable |
| Team-only member without Project grant | not-found where scoped grant is required | only if Trash command grants team access |
| Revoked direct Project grant | not-found | not-found unless a separate current team Trash permission applies |
| Unauthorized external profile | not-found | not-found |
| Disabled or archived Organization | not-found | not-found |
| Any caller, soft-deleted Project | not-found | only explicit authorized Trash/recovery result |
| Any caller, hard-deleted Project | not-found | not-found |
| Random/nonexistent Project ID | not-found | not-found |

The exact Team-only and Organization rows must follow the existing native versus
Organization permission model. The key invariant is that ordinary reads never
return an empty list as an existence signal for a deleted object.

## Compatibility, risks, and CTO decisions

- **Compatibility:** one historical test expects `[]`; current hosted and local
  behavior already returns not-found. Product/UI Trash flows use separate RPCs.
- **Security risk:** choosing Option B would require new deleted-row permission
  logic and could reintroduce stale-grant or enumeration bugs.
- **Data lifecycle:** soft deletion remains recoverable until the configured
  retention period; hard deletion removes the row and must stay not-found.
- **Open decision:** CTO must approve whether to codify Option A by changing the
  historical assertion and adding the negative matrix. No evidence currently
  justifies Option B.
- **Hosted follow-up:** after contract approval, rerun the focused project suite
  and the Organization Project permission/HTTP suites; do not claim Issue #150
  complete from this isolated review.

R15 Main Merge authorization, R16 isolation guards, and the R24/R30 CI topology
remain unchanged. Team-derived runtime remains disabled. Nitrate licensing is
still unresolved. Issue #150 remains **PARTIAL / NO-GO**. Issue #151 was not
started.
