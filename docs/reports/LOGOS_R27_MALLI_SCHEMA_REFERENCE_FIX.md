# LOGOS R27 — Malli Schema Reference Fix

**Issue:** #150
**Branch:** `development`
**Starting local SHA:** `5a5557804d5adeac88050eed9e44546796a5fec3`
**Fresh remote development SHA:** `461899d2f9d04ce4746e306616fa7d59ae5f50f6`
**Status:** COMPLETE

## Root cause

`backend/src/app/rpc/commands/logos_branches.clj` used
`::perms/schema:permissions` in the `LogosBranchContext` schema. That form
asks Malli to resolve a namespaced registry keyword. No such keyword is
registered in the effective registry.

`backend/src/app/rpc/permissions.clj` defines `schema:permissions` as a
schema value. The established repository form in
`backend/src/app/rpc/commands/files.clj` passes that value directly.
The documentation handler resolves the branch metadata through Malli, so
the keyword form caused `:malli.core/invalid-schema` before this fix.

## Correction

Changed one schema reference:

```clojure
;; before
[:permissions ::perms/schema:permissions]

;; after
[:permissions perms/schema:permissions]
```

The permissions schema value, fields, roles, predicates, and all RPC
authorization behavior remain unchanged. No registry, feature flag,
workflow, migration, or Main Merge rule changed.

## Validation

All focused runs used disposable PostgreSQL 17 and isolated Valkey 9
services with explicit disposable-test authorization.

- `backend-tests.rpc-doc-test`: **2 tests, 20 assertions, 0 failures,
  0 errors; exit 0**.
- `backend-tests.rpc-logos-branches-test`: **55 tests, 360 assertions,
  0 failures; exit 0**.
- `backend-tests.rpc-logos-branch-reviews-test`: **43 tests, 302
  assertions, 0 failures; exit 0**.
- `backend-tests.rpc-logos-qa1-regression-test`: **12 tests, 83
  assertions, 0 failures; exit 0**.
- `backend-tests.rpc-logos-qa3-adversarial-test`: **11 tests, 64
  assertions, 0 failures; exit 0**.
- `backend-tests.rpc-organization-owner-permissions-test`: **5 tests,
  42 assertions, 0 failures; exit 0**.

Quality checks:

- `cljfmt check --parallel=true src/ test/`: exit 0.
- `clj-kondo --parallel --lint ../common/src/ src/`: exit 0, zero
  warnings and zero errors.
- `git diff --check`: exit 0.

## Remaining R25 work

R26 corrected the Team `PgArray` decoding failure in the RPC Management
clone-template path. R27 corrected the RPC Documentation schema error.
The remaining R25 failure groups still need separate evidence and scope:

1. RPC Project deletion reports a missing database object.
2. CF6 deadlock probe reports timing or lock-order behavior that is not
   yet classified.
3. Legacy Organization Project isolated tests have conditional coverage
   that still needs a clear execution result.

A hosted Backend rerun is required to verify the correction in the real
CI topology. No hosted CI result is claimed by this report.

## Security and delivery boundaries

R15 Main Merge authorization, R16 isolation guards, and the R24 dual-job
CI topology remain unchanged. Team-derived runtime remains disabled.
The Nitrate licensing blocker remains unresolved. Issue #150 remains
**PARTIAL / NO-GO** and Issue #151 was not started.
