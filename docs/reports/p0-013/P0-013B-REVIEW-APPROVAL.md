# P0-013B — Branch Review & Approval Foundation

**State: P0-013B COMPLETE — REVIEW & APPROVAL E2E VERIFIED.**
A secure, auditable Review Request and Approval workflow now binds a
Branch → Main comparison to the exact preview context the server computed.
Approval records permission to merge that immutable context; it never mutates
Main and it does not enable a Main merge. All work is isolated: no live
migration, deployment, activation or push. Live PostgreSQL `5433` and the live
frontend were not touched. Live feature flags stay OFF.

## Runtime evidence

| Fact | Value |
|---|---|
| Base revision | `21f993aeb1` |
| PostgreSQL | 18.6 on `127.0.0.1:5544` |
| Test database | `penpot_p012a_test`, ledger **179** |
| Browser database | `penpot_p012e_browser`, ledger **179** (was 178) |
| HTTP acceptance database | `penpot_p013b_r2`, ledger **179** |
| New migration | `0164-add-logos-branch-review` (additive, isolated only) |
| New feature gate | `:logos-branch-reviews` (OFF by default) |
| Backend runtime | isolated `127.0.0.1:6073`, Branch + Review + Organization flags on, workers/SMTP/webhooks/REPLs off |
| Frontend runtime | isolated proxies `127.0.0.1:4479` (reviews on), `4482` (reviews off), `4480` (branches off) |
| Live runtime | `5433` not listening; no live write, migration or restart |
| Frontend compile | `shadow-cljs compile main` — 1202 files, 0 warnings |
| Formatting | `cljfmt 0.13.0 check` — all changed Clojure/CLJS files formatted correctly |
| Lint | `clj-kondo` is not installed in this environment (unverified) |
| Review suite | `backend-tests.rpc-logos-branch-reviews-test` — 19 tests, 143 assertions, 0 failures |
| HTTP acceptance | `backend-tests.rpc-logos-branch-reviews-http-test` — 3 tests, 34 assertions, 0 failures |
| Branch regression | `backend-tests.rpc-logos-branches-test` — 55 tests, 359 assertions, 0 failures |
| Browser suite | `logos-branch-workspace*.spec.js` — 17 tests, 17 passed (13 existing + 4 new) |

The isolated browser database ended with 8 `logos_branch_review` rows
(4 `approved`, 4 `open`), 8 `created` and 8 `reviewer-assigned` events, and 8
reviews with a reviewer. Main file revisions were unchanged by every review
command.

## 1. Architecture and authorization

Authorization reuses the native Project grant through
`app.rpc.permissions/get-file-content-permissions`:

- Organization Project → the explicit `project_profile_rel` grant, and only
  while the Organization is `active`.
- Standalone Project → the native File/Project/Team permission resolution,
  unchanged from today.

| Action | Required authority |
|---|---|
| Create Review Request | direct Project editor or higher, and edit on the source Branch working file |
| Assign / change reviewer | direct Project owner or admin |
| Reviewer eligibility | active profile, direct owner/admin grant, not the requester |
| Approve | the assigned reviewer, direct owner/admin, not the requester |
| Request changes | the assigned reviewer, direct owner/admin |
| Resubmit | editor or higher on the source working file |
| Cancel | the requester or a direct owner/admin |
| Read / list | read access to the lineage file |

Organization membership and Team membership alone never resolve an
Organization Project, so they never grant review authority. A revoked grant,
an inactive Organization or an archived Branch fails closed: the command
raises not-found or an explicit validation error and writes nothing.

## 2. Review domain and lifecycle

Additive migration `0164` adds two tables and no column to any existing table:

- `logos_branch_review` — durable identity, requester, nullable reviewer,
  status, submission generation, pinned preview context, decision actor and
  timestamps.
- `logos_branch_review_event` — one append-only row per lifecycle transition
  (`created`, `reviewer-assigned`, `reviewer-changed`, `changes-requested`,
  `resubmitted`, `approved`, `cancelled`) with the actor, generation, reason
  and pinned revisions.

States: `open`, `changes-requested`, `approved`, `cancelled`. A unique index
on `(source_branch_id, target_branch_id, generation)` prevents a duplicate
request for the same pair and generation. Generations are monotonic per pair,
so a cancelled review can be replaced by a new request while a duplicate
active request for the same generation cannot be created.

### Staleness invariant (derived, never persisted)

An approval is effective only while **all** of the following still hold:

1. the review status is `approved`;
2. the live source and target revisions equal the pinned revisions;
3. the resolved base revision, base kind, merge-history id and base snapshot
   id equal the pinned values;
4. both Branch rows are `active`;
5. the assigned reviewer still holds a direct owner/admin grant.

`get-logos-branch-reviews` and `get-logos-branch-review` report an
`effective-status` of `stale` with a `blockers` list when any condition
fails. Nothing rewrites the stored `approved` row, so history stays intact and
a revocation is authoritative on the next request. The check is cheap: it
reads branch rows and the merge ledger, not file content.

## 3. Immutable review context

Every submission recomputes the authoritative
`get-logos-branch-merge-preview` server-side and pins:

- review id, source and target branch ids, source and target working file ids,
  lineage root;
- exact source, target and base revisions;
- base kind (`fork` or `merge`), merge-history id and base snapshot id;
- preview digest;
- requester identity, submission generation and submission time.

A client-computed preview is never accepted. Approval recomputes the preview
under a transaction and a deterministic advisory lock on both working files,
then requires the recomputed context and digest to equal the pinned values.

## 4. Approval eligibility

Approval requires, transactionally:

1. a current, complete, server-recomputed preview with status `ok`;
2. no conflicts;
3. no unsupported or truncated changes;
4. a recoverable, provably correct merge base;
5. active Branches and active Organization;
6. current reviewer authorization;
7. an independent assigned reviewer (never the requester);
8. an unchanged submission generation.

Any change to source, target, merge history or generation invalidates the
approval. Changing the assigned reviewer resets an approved review to `open`.
A resubmission starts a new generation and clears the previous decision.
There is no self-approval exception.

## 5. Main write-path inventory (P0-013C input)

Every native route that can change the original Main File, with the
authorization it applies today:

| Route | Namespace | Effect on Main | Current authorization |
|---|---|---|---|
| `update-file` | `files_update.clj` | rewrites `file.data`, `revn`, `file_change` | `check-edition-permissions!` on the file |
| `restore-file-snapshot` | `files_snapshot.clj` | restores `file.data` from a snapshot | edition on the file |
| `create-file-snapshot`, `update-file-snapshot`, `delete-file-snapshot`, `lock-file-snapshot`, `unlock-file-snapshot` | `files_snapshot.clj` | snapshot rows only | edition on the file |
| `import-binfile` | `binfile.clj` | creates a new file; does not overwrite | Team/Project create permission |
| `rename-file` | `files.clj` | `file.name` | edition / admin |
| `delete-file`, `restore-deleted-team-files`, `permanently-delete-team-files` | `files.clj` | soft / hard delete | Team admin |
| `set-file-shared` | `files.clj` | `is-shared` flag | Team admin |
| `link-file-to-library`, `unlink-file-from-library`, `update-file-library-sync-status`, `ignore-file-library-sync-status` | `files.clj` | library relations | edition |
| `move-files`, `duplicate-file`, `duplicate-project`, `move-project`, `clone-template` | `management.clj` | placement and copies | Team admin |
| `upload-file-media-object`, `create-file-media-object-from-url`, `clone-file-media-object`, `assemble-file-media-object` | `media.clj` | `file_media_object` + storage | edition on the file |
| `create-share-link`, `delete-share-link` | `files_share.clj` | share link | admin |
| `objects_gc`, `delete_object` | `app.tasks` | deletes `file_change` / `file_data` | system worker |
| `app.features.fdata` migration | `app.features` | rewrites `file_data` | system / migration |

**Enforcement strategy for P0-013C.** Put one Protected Main guard at the
single content mutation boundary: the function that writes `file.data` and
increments `revn` (`persist-file!` / `update-file-data!`), plus the snapshot
restore path that reuses it. The guard resolves whether the target file is
the Main branch of a lineage that has any Branch rows, and requires an
approved review whose pinned source/target revisions and digest match the
mutation. Standalone files and feature-disabled behavior keep the current
path because the lineage check is empty.

**Bypass risks to close before claiming Main is protected:**

- `update-file` still grants native edit on the Main file through
  `file_profile_rel` and Team admin, independent of any review.
- `restore-file-snapshot` writes content without going through `update-file`.
- `import-binfile`, `duplicate-file` and `management` routes write files
  outside the content boundary.
- System tasks and the fdata migration write `file_data` directly.
- Share links and `link-preview` expose read paths that must stay consistent
  with the review model.
- Any new RPC that calls `persist-file!` must be added to the guard inventory.

None of these are changed in P0-013B. Main is **not** claimed protected, and
no Main merge is enabled.

## 6. Minimal Review UI

The Branch Workspace gains a **Review** button on non-Main branches when
`:logos-branch-reviews` is on. The review panel shows the effective status,
generation, pinned revisions, assigned reviewer, derived blockers, the
preview summary and the durable decision history. It offers create, assign,
approve, request changes, resubmit and cancel actions. Controls reflect the
server state and the caller's role; the server remains authoritative. There
is no executable Merge to Main button.

## 7. Merge-history safeguards

- `sql:latest-pair-merge` orders by `created_at DESC, id DESC`, so rapid
  consecutive merges with equal timestamps still resolve one deterministic
  latest row. Covered by `rapid-merge-history-ordering-is-deterministic`.
- Three related Branches where only one side integrated a third Branch keep
  the provable fork base. When both sides integrated different third
  Branches, the pair's shared base cannot be proven and the preview returns
  `unsafe-base`; a review over an unprovable base cannot be approved.
  Covered by `three-branch-history-blocks-unprovable-base`.
- A Main-target review whose recoverable base snapshot disappears is blocked
  from approval with `review-base-missing-history`.

## 8. Focused acceptance

| # | Check | Evidence |
|---|---|---|
| 1 | Authorized Review creation | `review-creation-pins-authoritative-context`, HTTP `review-approval-over-http` |
| 2 | Unauthorized request denial | `review-creation-denials`, HTTP `review-authorization-over-http` |
| 3 | Reviewer assignment and reassignment | `reviewer-assignment-rules` |
| 4 | Requester self-approval denial | `approval-authorization` (`review-self-approval`) |
| 5 | Editor cannot approve without reviewer authority | `approval-authorization` (`review-not-assigned-reviewer`) |
| 6 | Owner cannot approve their own request | `approval-authorization`, `reviewer-assignment-rules` |
| 7 | Independent authorized Reviewer can approve | `independent-reviewer-approval`, browser approval test |
| 8 | Conflicting or unsupported preview blocks approval | `conflict-blocks-approval`, browser conflict test |
| 9 | Stale Source or Target invalidates approval | `stale-source-and-target-invalidate-approval`, `concurrent-mutation-and-approval-fail-safely` |
| 10 | Merge-history change invalidates approval | `merge-history-change-invalidates-approval` |
| 11 | Request Changes and resubmission require fresh approval | `request-changes-and-resubmission` |
| 12 | Grant revocation invalidates reviewer eligibility | `grant-revocation-invalidates-reviewer` |
| 13 | Archived Branch or inactive Organization denies actions | `archived-branch-and-inactive-organization` |
| 14 | Concurrent approval and mutation fail safely | `concurrent-mutation-and-approval-fail-safely` |
| 15 | Transition failures roll back completely | `transition-failure-rolls-back` |
| 16 | Audit and decision history traceable | `audit-and-decision-history`, HTTP event assertions |
| 17 | Main content and revision unchanged | `main-content-unchanged`, browser revision check |
| 18 | Feature flag OFF preserves legacy behavior | `feature-flag-off`, browser reviews-off origin |

## 9. Remaining blockers before Main merge

1. Protected Main enforcement is not implemented (section 5).
2. No approved Merge execution path exists; `merge-logos-branch` still rejects
   a Main target with `merge-target-is-main`.
3. Review approval is not consumed by any merge command yet.
4. `clj-kondo` is unavailable, so static lint remains unverified.

## 10. Next step

P0-013C should implement the Protected Main guard at the content mutation
boundary, consume an effective approval (matching pinned revisions and
digest) for the Main merge, and keep the review history as the audit trail.
No unrelated Aurora changes are part of this slice.
