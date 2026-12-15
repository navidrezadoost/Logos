# Minimal document contract

## Scope

This is the local design-document shape for P0-006A. It supports one ordered
page, a root frame, and rectangle children. It is not a complete Penpot schema,
binfile, import, or export format.

## Local envelope

The top-level `logosSchemaVersion` (currently `1`) belongs to Logos. It is
separate from the nested Penpot-aligned `file.version` value. IndexedDB project
IDs, timestamps, and `storageRevision` live in the repository record, outside
the document. `storageRevision` is a monotonic local concurrency token. Local
saves leave Penpot `file.revn` and `file.vern` unchanged; Logos does not claim
to assign server revision or version semantics.

## Document fields

- `file`: `id`, `name`, `revn`, `vern`, `version`, and `features`. GF-001
  verifies the defaults `revn: 0`, `vern: 0`, `version: 67`, and an empty
  feature set at Penpot commit `aa12e5208136804cbf8f80870bd4f36c69bee438`.
- `data`: identity, default `components-v2` and `base-font-size` options,
  ordered `pages` IDs, and `pages-index` keyed by page ID.
- Page: stable ID/name and an `objects` map keyed by stable shape ID.
- Root frame: the all-zero UUID, root-frame geometry, and an ordered `shapes`
  vector. GF-001 verifies its default 0.01 by 0.01 bounds; GF-003 verifies
  parent/frame IDs, object-map entries, and ordered children for a rectangle.
- Rectangle: UUID, name/type, position/dimensions, rotation, parent/frame IDs,
  ordering through its parent's `shapes`, points, selection rectangle, transform
  and inverse, fills, strokes, and radius fields. Geometry fields are updated
  from the Rust/WASM client.

## Extensibility and lossless local edits

Document, data, page, shape, project, and file records accept unknown
properties. Document changes copy each edited level and spread existing fields
before changing supported attributes. Tests add unknown fields at the document
and rectangle levels, save, reopen, and verify the values remain. This proves
preservation through this local repository path only; it does not prove
Penpot codec compatibility.

The schema implementation is in `packages/document-contract/src/index.ts`.
Reference fixtures and the operation qualification matrix are retained in
`docs/reference/p0-002b/`.
