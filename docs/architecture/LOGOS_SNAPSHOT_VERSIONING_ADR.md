# ADR-03: Native Snapshot Identity and SemVer

**Status:** Proposed technical decision for Issue #149
**Baseline:** `6d056c97e3c39a9e4f9f1baa6f38f8781b642c8b`

## Context

Penpot stores working revisions through native File revision and change
records. Logos Branches isolate work in separate native file rows. Branch
metadata records its source revision and may store a `source_snapshot_id`, but
that value has no durable FK. The merge ledger keeps a durable native change
checkpoint for lineage. No Logos SemVer registry, immutable product snapshot
record, tag namespace constraint, or version-tag RPC was found.

Native revision numbers, retained merge checkpoints, and product SemVer labels
serve different purposes. Treating any one as the other would create false
claims of immutability or permanent availability.

## Proposed decision and implementation gate

An additive Logos snapshot registry over native Penpot file state is a proposal,
not an implementation-ready decision. First prove that native content and
linked media can be recovered with stable identity after normal garbage
collection and migrations. A database snapshot row or digest alone does not
guarantee retained or reconstructable historical content. Do not implement the
registry or claim immutable snapshots until that proof passes. If approved after
that gate, the proposed registry would meet these requirements: A
snapshot identity must include:

- stable snapshot UUID and owning file root;
- source Branch or Main identity;
- native file ID and revision;
- content digest computed from the canonical persisted document representation;
- immutable lineage/base identity;
- creator, server timestamp, and optional note;
- optional manually assigned SemVer label and namespace.

Snapshot rows are immutable after creation. SemVer labels are assigned
manually by an authorized actor and are unique within `(file_root, branch
namespace, label)`. A label cannot be retargeted to a new digest. Ordinary
saves only advance the native working revision and do not create SemVer labels.
Main and Branch labels may have separate namespaces, but every label resolves
to exactly one snapshot.

Branch creation from history must resolve a durable accessible snapshot, even
when its source Branch is archived. It must not depend on `file_change` rows
remaining forever. A Branch stores both source snapshot identity and native
revision for diagnostics; neither is inferred from a mutable Branch head.

Digest inputs and canonicalization must be versioned. If the document format
or digest algorithm changes, retain the algorithm version and support
verification of older snapshot records.

## Alternatives

| Alternative | Reason not selected |
|---|---|
| Use `file.revn` as SemVer | Revision is an internal sequential working counter, not a user-tagged immutable release. |
| Use current `file_change` row ID as permanent snapshot | Retention/GC can remove ordinary changes; not all rows are immutable product snapshots. |
| Copy every save into a new full file | High storage and media duplication cost; duplicates Penpot persistence semantics. |
| Store only a content hash | Cannot reconstruct historical content or prove lineage without a durable native state reference. |

## Trade-offs and compatibility

- Snapshot registry adds durable metadata and may pin native file state/media.
- Full immutable payload copies are simple to reason about but costly. Native
  checkpoints plus retention references are efficient but must be proven
  recoverable across ordinary GC and storage migration.
- Digesting canonical serialized content must account for stable ordering,
  references, media, components, tokens, and schema migrations.
- Existing Branch `source_revn`, merge checkpoints, and Review `preview_digest`
  remain useful compatibility fields but do not become SemVer snapshots.

## Migration and rollout

1. Define canonical content serialization and digest version, with golden
   fixtures across supported document features.
2. Prove a retained native snapshot can be reconstructed after normal change
   retention, file copy, media lifecycle, and schema migration.
3. Add snapshot registry and uniqueness constraints without backfilling false
   immutable claims. Existing Branches can receive a baseline snapshot only
   after their content is re-read and hashed.
4. Add snapshot create/list/tag RPCs and authorization.
5. Bind Review/Handoff/Merge records to snapshot IDs while retaining revision
   and digest checks during migration.
6. Enable historical Branch creation after recovery/GC tests pass.

Rollback disables new snapshot creation but preserves rows and referenced
content. No destructive snapshot cleanup is part of the first release.

## Risks and required proof

- Hash stability across serialization order and format upgrades.
- Snapshot content and linked media retention under GC and deletion.
- Correct identity mapping for imported/copied files and library references.
- Access revocation on historical snapshot reads.
- Storage growth and deduplication behavior.

## Proposed validation

Golden digest fixtures; round-trip reconstruction; GC/retention and restore
drills; duplicate-label and concurrent-tag negative tests; cross-branch
lineage tests; media/library integrity checks; and access revocation tests.
Not run in this discovery task.
