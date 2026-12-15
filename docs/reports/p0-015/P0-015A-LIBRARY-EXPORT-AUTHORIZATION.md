# P0-015A — Cross-Project Library Export Authorization

Status: FIXED, tested, ready for review.
Branch: `logos/p0-015a-library-export-authorization`
Baseline: `74f4e307977f132f3b06fa011bd5abe4c92281b9` (Phase 1 release candidate).

## 1. Finding

An `export-binfile` call with `:include-libraries` authorized only the root
file. The exporter then followed `file_library_rel` edges and serialized every
linked library in full. For Logos Organization Projects, where content read
needs an explicit project grant and has no Team fallback, a grant to the root
project disclosed a linked library that lives in a different, ungranted
project. This is the R-01 finding raised in the design-system CTO review.

The exposure was latent behind two default-off flags, `:logos-organizations`
and `:logos-organization-projects`. The same defect also affected the native
standalone path (a caller outside a library's Team received that library). So
the fix is not only about Organizations.

## 2. Authorization chain (source-verified at baseline)

- `backend/src/app/rpc/commands/binfile.clj`
  - `::export-binfile` (public RPC) ran `files/check-read-permissions!` on the
    **root file only**, then streamed `export-binfile`.
  - `export-binfile` (internal) built cfg with `::bfc/ids #{file-id}`,
    `::bfc/export-type`, and called `bf.v3/export-files!`.
- `backend/src/app/binfile/v3.clj`
  - `export-files` expanded `:include-libraries` with
    `(into ids (bfc/get-libraries cfg ids))`, then `(get-files-rels cfg ids)`.
  - `export-file` wrote each id with **no per-id auth**. Full content of every
    followed library went into the zip.
- `backend/src/app/rpc/permissions.clj`
  - `get-file-read-permissions` is the read predicate. For an Organization
    Project it uses `get-organization-project-permissions` (explicit
    `project_profile_rel` grant, both flags, active org, no Team fallback). For
    a standalone file it falls back to `bfc/get-file-permissions` (Team/share).
- `backend/src/app/binfile/v1.clj`
  - `:v1/metadata` had the same expansion. v1 `export-files!` is not called
    from any client path at baseline, but it was fixed for symmetry.

## 3. Classification

- Type: content disclosure (cross-project / cross-Team library read).
- Reachability: `export-binfile` RPC, `include-libraries` (and `embed-assets`
  to a lesser degree). Latent behind default-off Organization flags; native
  standalone cross-Team case reachable today.
- Severity: P0. A grant to one project yielded another project's file content.

## 4. Root cause

The serializer owned no authorization decision. The command authorized only
the root and the serializer followed links without a check. There was no
predicate threaded from the caller context into `export-files`.

## 5. Remediation decision

Thread a `::bfc/library-access-fn` predicate from the command into the
serializer. The command builds it from the same `get-file-read-permissions`
predicate used for the root. The serializer applies it to every linked
library it would otherwise add.

- `export-binfile` (command) attaches:
  `(fn [lib-file-id] (some? (perms/get-file-read-permissions cfg profile-id lib-file-id)))`.
- `v3/export-files` filters `(bfc/get-libraries cfg ids)` through the
  predicate before adding to `ids`, and filters `get-files-rels` so a relation
  never points at a dropped library.
- `v1/:v1/metadata` applies the same filter to its library set.
- Predicate absent (internal or trusted callers) keeps every library, so the
  change is inert outside the client export path.

The failure mode is fail-closed by exclusion: an unreadable library is dropped,
not raised as an error. Dropping avoids leaking existence, and keeps a
legitimate export succeeding when a stale link points at a library the caller
lost access to.

## 6. Pre-fix reproduction evidence

Test namespace:
`backend/test/backend_tests/rpc_binfile_library_export_authorization_test.clj`.

The tests call the internal export path with the exact cfg the command builds,
so they exercise the real serializer. With the fix stashed, the suite fails:

```
FAIL .../cross-team-standalone-library-dropped
  expected: (not (file-entry? paths (:file-id lib)))
  actual:   (not (not true))
FAIL .../include-libraries-does-not-disclose-ungranted-library
  expected: (not (file-entry? paths victim-file-id))
  actual:   (not (not true))
FAIL .../export-binfile-command-attaches-library-access-predicate
  expected: (fn? access-fn)
  actual:   (not (fn? nil))
FAIL .../relations-never-reference-a-dropped-library
  expected: (not (file-entry? paths (:file-id victim)))
  actual:   (not (not true))
8 tests, 37 assertions, 2 errors, 4 failures.
```

This proves the leak: without the predicate the zip contains the victim's
library entry, the raw serializer leaks across Teams, and the command attaches
no predicate.

## 7. Post-fix evidence

With the fix applied:

```
[(.....................................)]
8 tests, 37 assertions, 0 failures.
```

Covered cases:

- `include-libraries-does-not-disclose-ungranted-library` — Organization
  cross-project leak blocked; owner export of the victim file still works.
- `include-libraries-still-includes-authorized-library` — same-grant library
  kept.
- `export-binfile-command-attaches-library-access-predicate` — the command
  wires the predicate and it rejects the unreadable library, accepts the
  readable one.
- `root-only-export-unaffected-by-fix` — `:detach-libraries` and
  `:merge-libraries` never expand libraries.
- `standalone-team-sharing-still-includes-readable-library` — native Team
  sharing preserved.
- `cross-team-standalone-library-dropped` — cross-Team leak blocked.
- `relations-never-reference-a-dropped-library` — manifest relations stay
  consistent with the exported set.
- `include-libraries-with-flags-off-keeps-native-behavior` — flags-off behaves
  as before.

## 8. Regression results

- `binfile-test`, `rpc-binfile-test`, `binfile-svg-test`:
  94 tests, 495 assertions, 0 failures.
- `rpc-file-security-test`, `rpc-logos-organizations-test`:
  23 tests, 147 assertions, 0 failures.
- `rpc-organization-owner-permissions-test`: passes.
- `rpc-organization-project-permissions-test`: 6 failures that also fail on the
  clean baseline (proven by stashing the fix). Pre-existing, unrelated to this
  change. They pass `{}` as cfg and stub `db/get`; they do not exercise the
  export path.
- `rpc-organization-project-isolated-test` and
  `rpc-organization-project-http-test`: environment-gated (dedicated loopback
  database, port 34530–34539, running HTTP target). Not run here; not related
  to this change.

## 9. Remaining risks

- The predicate runs one permission query per linked library. A file with many
  libraries costs more queries. Acceptable for export; cache if it shows up.
- v1 export is fixed but unreachable from clients at baseline. Kept for parity.
- The standalone cross-Team leak was reachable today; the fix closes it. The
  Organization cross-project leak was latent behind default-off flags.

## 10. Phase 2 contract impact

The change adds an internal cfg key `::bfc/library-access-fn` and one predicate
evaluation per linked library at export. No RPC schema change, no wire change.
The Organization read predicate is unchanged; the fix only makes the exporter
honor it. Phase 2 can build on this: any future export surface that follows
links must pass a library access predicate, defaulting to the caller's read
predicate.

## 11. Files changed

- `backend/src/app/rpc/commands/binfile.clj` — build and attach predicate.
- `backend/src/app/binfile/v3.clj` — filter libraries and relations.
- `backend/src/app/binfile/v1.clj` — filter metadata libraries.
- `backend/test/backend_tests/rpc_binfile_library_export_authorization_test.clj`
  — reproduction and regression suite.
