# ADR-04: Durable Project Activity and Design Object Attribution

**Status:** Proposed technical decision for Issue #149
**Baseline:** `6d056c97e3c39a9e4f9f1baa6f38f8781b642c8b`

## Context

Penpot has a general `audit_log` pipeline. Backend RPCs can emit trusted audit
events and the frontend can submit best-effort telemetry. The table is an
archive buffer: rows are marked archived after delivery to the configured
archive service and are later garbage-collected. It is not a durable user
history store and frontend events are not proof that an action occurred.

Logos Branch, merge, Review, and Handoff tables retain domain-specific events
and merge provenance. They do not provide one Project Activity Board spanning
Main and all Branches, nor stable per-shape/component actor history. Existing
Penpot change records include actors/revisions for native editing, but no
Logos object-provenance projection or unified ACL-filtered query/UI was found.

## Decision

Add a separate durable, append-only Logos activity domain. Backend-verified
events are the authoritative source. Each event should contain:

- event ID, Project/file root, target Main or Branch ID, native file ID and
  revision;
- actor profile ID (nullable only for retained identity after account purge),
  action type, server timestamp, request/correlation ID;
- affected page/object/component identity when the native change identifies
  it; otherwise the narrowest valid file/page scope;
- related snapshot, Review, Handoff, policy exception, merge, and source
  operation IDs where applicable;
- schema/event version and redacted metadata only.

Persist activity in the same transaction as the protected domain mutation
where feasible. A transactional outbox or durable change-log consumer is a
proposed option for asynchronous native editor events; the source audit has not
proven that either mechanism exists or that it can preserve actor and object
attribution. Any chosen design needs idempotent event IDs and explicit
lag/repair monitoring. Do not depend on browser telemetry or the general audit
archive buffer for product history.

The Project Activity Board query must use the same effective authorization
resolver as content reads. It must combine Main and Branch events, preserve
history after Branch merge/archive, distinguish actor from owner/assignee, and
filter current access. Shape-level history should link to the same event IDs
and not maintain a conflicting second source of truth.

## Alternatives

| Alternative | Reason not selected |
|---|---|
| Reuse `audit_log` as the board store | Rows may be archived and deleted; frontend events are best-effort and cannot prove edits. |
| Reconstruct all history from current document state | Current state cannot reliably recover deleted/renamed objects or actor attribution. |
| Store one “last editor” on each shape | Loses multi-actor history and does not represent moves, deletes, merges, or review context. |
| Keep separate unrelated Review/Merge/Handoff histories only | No unified Project timeline and no direct Main edit activity. |

## Trade-offs and compatibility

- Durable activity increases database and index growth; define retention and
  export policy without violating the approved archive-history promise.
- Per-object indexing requires stable native object identity across Branch
  copies and Merge. Where IDs are remapped, keep a durable identity mapping.
- Event insertion in the same transaction gives strong consistency but may
  add write cost. An outbox improves decoupling but requires idempotent
  consumers and lag handling.
- Existing audit events can remain for compliance/analytics and external
  archive consumers; they are not migrated as if they were complete Logos
  product history.

## Migration and rollout

1. Inventory native file change payloads and actor attribution for create,
   update, delete, move, merge, import, undo/redo, and component/library edits.
2. Define stable object identity and Branch-copy/Merge mapping.
3. Add durable event schema, transactional write/outbox, and idempotency keys.
4. Emit domain lifecycle events from Organization, Project, Branch, Review,
   Handoff, Merge, direct Main editing, delegation, and exception commands.
5. Build permission-filtered Project Activity Board and object history UI.
6. Validate retention, archive, account purge, revoke, pagination, and query
   performance before enablement.

## Risks and required proof

- False or missing actor attribution in async editor/save pipelines.
- Event loss or duplication across transaction/outbox retry boundaries.
- Unauthorized history disclosure after membership revocation.
- Object ID remapping and deleted-object history consistency.
- Storage growth and query performance across large Projects.
- Privacy constraints for archived actor identities and event payloads.

## Proposed validation

Mutation-to-event completeness matrix; transaction rollback and retry tests;
idempotency and ordering checks; revoke-vs-history-read tests; Branch/Merge
object identity fixtures; archive/retention proof; and browser acceptance for
Project and object history. Not run in this discovery task.
