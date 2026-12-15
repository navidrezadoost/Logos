# Document compatibility boundary

## Verified against Penpot 2.19.3

The pinned reference and supplied P0-002B fixtures verify the empty-file
defaults, UUID-zero root frame, 0.01 root bounds, Page 1 identity, default file
version/revision fields, default file options, object map, and ordered parent
children. GF-003 verifies a basic rectangle inserted under a parent using the
`:add-obj` path. P0-003/004 geometry and P0-005 browser reports qualify the
selected rectangle geometry operations separately.

The fixture source commit is
`aa12e5208136804cbf8f80870bd4f36c69bee438`. See
`docs/reference/p0-002b/CANONICAL_DOCUMENT_CONTRACT.md`, invariants, fixtures,
and `CHANGE_OPERATION_QUALIFICATION_MATRIX.json` for source-backed detail.

## Logos-only metadata

`logosSchemaVersion`, project records, IndexedDB file records, timestamps,
`storageRevision`, recent-file data, save status, and browser-local data
ownership belong to Logos. They are not Penpot document fields. Local storage
revisions do not update or replace Penpot `revn` or `vern`.

## Provisional document behavior

`file.version: 67` and `vern: 0` are reference-derived defaults, not proof that
Logos can produce a valid Penpot file. Rectangle shape maps are a narrow
reference-aligned subset. Nonzero rotation/inverse matrices are produced by
the qualified Logos Rust geometry operations, but this exact serialized shape
path has not been run through Penpot's full file validation or codec. Unknown
attributes are kept by Logos' local structured-clone/update path; Penpot may
reject an unknown field under a closed shape schema.

P0-006A does not import or export `.penpot` archives, use Penpot's binary
format, execute the complete Penpot change pipeline, assign authoritative
revisions, or claim archive compatibility.
