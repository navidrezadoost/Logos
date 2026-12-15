# P0-013C — Protected Main & Approved Merge Execution

**State: P0-013C COMPLETE — PROTECTED MAIN & APPROVED MERGE E2E VERIFIED.**

A File that belongs to a governed Logos Branch lineage is now a protected
Main: ordinary user RPCs cannot write it, restore over it, delete it or replace
it, and Project Owner/Admin privileges do not bypass the guard. The only
authorized write is `merge-approved-logos-branch-review`, which consumes an
effective Review approval and applies the server-recomputed supported merge
through the native File engine. All work is isolated: no live migration,
deployment, activation or push. Live PostgreSQL `5433` was not listening and
was not touched. Live feature flags stay OFF.

## Runtime evidence

| Fact | Value |
|---|---|
| Base revision | `ef3de70b07` |
| PostgreSQL | 18.6 on `127.0.0.1:5544` |
| Protection/merge test DB | `penpot_p012a_test`, ledger **180** |
| HTTP acceptance DB | `penpot_p013c_http`, ledger **180** |
| Browser DB | `penpot_p013c_e2e`, ledger **180** |
| New migration | `0165-add-logos-branch-review-merge` (additive, isolated only) |
| Backend runtime | isolated `127.0.0.1:6073`, Branch + Review + Organization flags on, worker off |
| Frontend runtime | isolated static+API proxy `127.0.0.1:4479` |
| Live runtime | `5433` not listening; no live write, migration or restart |
| Frontend compile | `shadow-cljs compile main` — 1202 files, 7 compiled, 0 warnings |
| Translations | `compileTranslations` regenerated `translation.en.js` with the new keys |
| Formatting | `cljfmt 0.13.0 check` — all changed Clojure/CLJS files formatted correctly |
| Lint | `clj-kondo` is not installed in this environment (unverified) |

### Test totals

| Suite | Result |
|---|---|
| `rpc-logos-main-protection-test` | 11 tests, 32 assertions, 0 failures |
| `rpc-logos-main-merge-test` | 15 tests, 107 assertions, 0 failures |
| `rpc-logos-main-merge-http-test` | 3 tests, 34 assertions, 0 failures |
| Branch + Review regression | 74 tests, 502 assertions, 0 failures |
| Combined protection/merge/branch/review | 100 tests, 641 assertions, 0 failures |
| Native file/team/project/snapshot/repair/binfile | 145 tests, 1093 assertions, 1 pre-existing failure |
| Browser `logos-branch-workspace*.spec.js` | 18 tests: 16 passed, 2 skipped (off-origin flag tests) |

The one native failure is `backend-tests.rpc-project-test/test-deletion`. It
fails identically at base commit `ef3de70b07`, so it is a pre-existing
unrelated baseline failure, not a regression from this slice.

## 1. Protection invariant

`app.features.logos-main-protection` derives protected status from durable
server state only:

```
SELECT b.id FROM logos_branch AS b
 WHERE b.branch_file_id = ? AND b.is_main
```

A File becomes protected the moment its first `logos_branch` row is written
with `is_main = true` and `branch_file_id = file.id`. That row is the single
source of truth. The guard never reads a feature flag, so disabling
`:logos-branches` cannot remove protection from an already-protected Main.
Files without a lineage keep native behavior.

The transition is atomic with respect to native writes: `create-logos-branch`
inserts the Main row and then takes the same advisory lock on the source File
that `update-file` takes. `update-file` runs `assert-writable!` after it holds
that lock, so a writer that blocks behind branch creation re-checks after the
row is committed and is denied, while a writer that wins the lock first is
forked from its committed result.

| Situation | Result |
|---|---|
| Legacy standalone File (no lineage) | native behavior, unchanged |
| Protected Main, ordinary `update-file` | denied `main-protected` |
| Protected Main, Project Owner/Admin | denied `main-protected` |
| Protected Main, version restore | denied `main-protected` |
| Protected Main, delete / permanent delete | denied `main-protected` |
| Protected Main, organization inactive / grant revoked | denied (edit check runs first) |
| Non-Main Branch working file | editable, unchanged |
| Approved Main merge execution | allowed under server-owned capability |

## 2. Mutation boundaries

The authoritative guard sits at the lowest shared persistence boundary,
`app.binfile.common/update-file!`, so every content writer passes through it.
Smaller additional checks give clean client errors and cover destructive paths.

| Operation | Enforcement point |
|---|---|
| `update-file` RPC | early `assert-writable!` in `files_update.clj` + boundary guard |
| Snapshot restore / version restore | shared `bfc/update-file!` guard |
| File data migration / repair | shared `bfc/update-file!` guard |
| Import / clone / replacement overwrite | shared `bfc/update-file!` guard |
| Library synchronization / file-data change | shared `bfc/update-file!` guard |
| Branch merge (non-Main) | shared `bfc/update-file!` guard (target is non-Main) |
| Delete file (`mark-file-deleted`) | `assert-not-destroyed!` |
| Permanently delete team files | `assert-not-destroyed!` per File |
| Media trim in `file_gc` | narrow `with-capability {:purpose :media-gc}` |

`insert-file!` is not guarded: it only creates new Files and cannot mutate an
existing protected Main.

### Trusted internal exception

`app.tasks.file_gc` media trimming is the one internal maintenance write that
must touch a protected Main. It only drops references to media that is no
longer used and never changes design content. It runs under
`with-capability {:file-id id :purpose :media-gc}`, which is bound per File for
that single call and dies with the dynamic extent. It is not reachable through
any client parameter.

## 3. Capability contract

`app.features.logos-main-protection/*capability*` is a dynamic var bound only
by server code:

- the approved Main merge, `{:file-id target :review-id rid :purpose :review-merge}`;
- the media GC trim, `{:file-id id :purpose :media-gc}`.

`covered?` matches the exact File id. The capability is never derived from
request data, never persisted, and cannot outlive the transaction that bound
it. A matching capability is the only way `assert-writable!` /
`assert-not-destroyed!` allow a protected Main write.

## 4. Approved Main merge command

`merge-approved-logos-branch-review` accepts only `review-id` and
`generation`; it never accepts File changes. Inside one transaction it:

1. Locks the Review row, then both working Files sorted by id (same order as
   approve, so the two cannot deadlock).
2. Rejects a stale `generation`.
3. Requires the caller to have current edit authority on the protected Main
   (explicit Project grant for an Organization Project).
4. Requires an assigned, eligible reviewer who is not the requester.
5. Recomputes `review-blockers` against live branch state.
6. Reloads the authoritative preview and verifies the pinned context and
   digest match exactly.
7. Applies only the server-recomputed supported operations through
   `logos/execute-merge!` (the same engine used by non-Main merges), under the
   Main write capability.
8. Writes the durable merge ledger, native `file_change`, retained snapshots
   and the `merged` Review outcome atomically.

`merge-logos-branch` is unchanged and still rejects a Main target.

### Approval consumption contract

| Property | Behavior |
|---|---|
| Approval is not a token | execution revalidates status, generation, blockers, digest and permissions |
| Durable outcome | Review becomes `merged` with `merged_at`, `merged_by`, `merged_revn`, `merged_merge_id` |
| Duplicate execution | returns `already-merged` from the recorded outcome, writes nothing |
| Same submission twice | impossible: `merged` is terminal and generation is pinned |
| Stale approval | rejected with `review-stale` before any write |
| Cancelled / changes-requested | cannot execute |
| No-content integration | no fake Main revision; a `no-op` ledger row records the integration cursor |
| Rollback | ledger, revision, snapshots and Review status share one transaction |

Migration `0165` adds the nullable execution columns, the `merged` status and
event type, and a provenance check that requires `merged_at` + `merged_revn`
for a merged Review. `merged_merge_id` is nullable so a true no-change
execution can record success without inventing a ledger row.

## 5. Bypass coverage

| Attempt | Result |
|---|---|
| Direct `update-file` on protected Main | 400 `main-protected` (HTTP and backend tests) |
| Project Owner direct update | denied |
| Project Admin direct update | denied |
| Version restore | denied at `bfc/update-file!` |
| Alternative native content write | denied at `bfc/update-file!` |
| Delete / permanent delete | denied `main-protected` |
| Feature flag toggled off after protection | still denied (guard ignores flags) |
| Unauthorized direct working-File API access | denied by native permission checks |
| Legitimate read / thumbnail / subscription | preserved |

## 6. Workspace integration

The Review panel shows **Merge to Main** only when the server reports
`:can-execute?` (effective approval plus the caller's current edit authority).
The panel shows the execution outcome separately from the approval:
`Merged to Main` with the new Main revision, `No content change`, or
`Already merged`. A stale or revoked approval reloads the panel and shows the
current blockers. Merge success is never inferred from an approval response.

## 7. Focused acceptance

| # | Check | Evidence |
|---|---|---|
| 1 | Direct update to protected Main denied | `direct-update-to-protected-main-is-denied`, HTTP `protected-main-denies-direct-write-over-http` |
| 2 | Direct update by Project Owner denied | `project-owner-and-admin-cannot-bypass` |
| 3 | Direct update by Project Admin denied | `project-owner-and-admin-cannot-bypass` |
| 4 | Version restore cannot bypass | `version-restore-cannot-bypass-protection` |
| 5 | Alternative native writes cannot bypass | `library-absorption-into-protected-main-is-denied`, `capability-is-scoped-to-one-file` |
| 6 | Non-Main editing functional | `non-main-branch-editing-remains-functional`, browser branch tests |
| 7 | Legacy standalone File unchanged | `standalone-file-without-lineage-remains-editable`, browser `standalone file keeps the branch bar` |
| 8 | Review create/approve do not mutate Main | `approval-does-not-touch-main`, browser approval test |
| 9 | Unapproved Review cannot merge | `unapproved-review-cannot-merge`, HTTP 400 |
| 10 | Self-approved / invalid Review cannot merge | `self-approved-review-cannot-merge`, `stale-generation-cannot-merge`, `cancelled-review-cannot-merge` |
| 11 | Approved current Review merges | `approved-review-merges-into-main`, HTTP `approved-merge-over-http`, browser merge |
| 12 | Target-only changes survive | `target-only-changes-survive-the-merge` |
| 13 | Main revision/history correct | `approved-review-merges-into-main` (`file_change` row), browser revision check |
| 14 | Execution durably recorded | `approved-review-merges-into-main` (ledger + `merged` row) |
| 15 | Duplicate execution idempotent | `duplicate-execution-is-idempotent`, HTTP `already-merged` |
| 16 | Concurrent executions serialize | `concurrent-executions-serialize` |
| 17 | Source advancement invalidates | `source-advancement-invalidates-the-approval` |
| 18 | Main advancement invalidates | `main-advancement-invalidates-the-approval` |
| 19 | Reviewer grant revocation invalidates | `reviewer-grant-revocation-invalidates-the-approval` |
| 20 | Executor grant revocation denies | `executor-grant-revocation-denies-execution` |
| 21 | Organization inactivity denies | `inactive-organization-denies-execution` |
| 22 | Unsafe/unsupported/truncated preview blocks | approval gate `conflict-blocks-approval` (P0-013B) + execution re-check `check-preview-approvable!`; post-approval drift is `review-stale` |
| 23 | Transaction failure leaves state consistent | single-transaction design; `concurrent-executions-serialize` shows no partial ledger row |
| 24 | No-op approved integration has no fake revision | `no-op-approval-does-not-create-a-fake-revision` |
| 25 | Flag change cannot bypass protection | `feature-flag-state-cannot-remove-protection` |
| 26 | Native collaboration consistent | shared `execute-merge!` publishes `:file-change` after persist; covered by non-Main merge browser tests |
| 27 | Non-Main merges backward compatible | branch suite `merge preview and successful non-Main merge` |

## 8. Browser evidence

`logos-branch-workspace*.spec.js` runs the real Undertow backend, the compiled
frontend and signed sessions for two users:

- `create review, assign reviewer and approve through the UI`;
- `direct Main write is denied over HTTP` — 400 `main-protected`, Main revision
  unchanged;
- `approve review and merge to Main through the UI` — approval leaves Main at
  revision 0, the requester executes, Main advances to revision 1 with the
  branch page name, and a further direct write is denied;
- `read-only grantee cannot create a review`;
- the existing Branch, merge-preview, merge-apply, conflict, stale, no-op,
  repeated-merge, reverse-merge, standalone and read-only scenarios.

The isolated browser database ended with 3 `merged` and 5 `approved` Reviews,
8 content and 2 no-op merge-ledger rows, and Main revisions advanced only by
the approved merge.

## 9. Remaining blockers

1. `clj-kondo` is unavailable, so static lint remains unverified.
2. Live activation of Organization Projects and Branch Reviews is still gated
   off; enabling it on the live runtime is a separate operator-approved step.
3. Merge into Main is limited to the proven supported subset; unsupported or
   conflicting changes block execution and require the Review/Merge phase
   work.

## 10. Next step

The approved Main merge is the only write path to a protected Main. The next
slice can build Review-driven Main integration on top of this contract without
weakening the guard.
