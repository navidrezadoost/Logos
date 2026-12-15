# Canonical document contract (source-derived; provisional)

This describes the upstream 2.19.3 in-memory and validation contract. It is not a frozen target schema.

## File and page

`schema:file` requires UUID `id`, string `name`, integer `revn`, instants `created-at` and `modified-at`, integer format `version`, and feature set. `vern`, project/team IDs, sharing flags, deletion time, metadata, migrations and file data are optional. `make-file` initializes revision/version/features and, by default, one page. `schema:data` requires ordered `pages` UUID vector and `pages-index` map; library collections, plugin data, token library/status/source and options are optional. `make-file-data` sets components-v2 and base-font-size defaults. Page initialization creates `Page 1` and a root frame under `uuid/zero`.

## Shapes and hierarchy

A page stores `:objects` keyed by shape UUID. Shape records implement `IShape`; schema dispatches by `:type` and combines common identity/tree/geometry fields with type-specific attrs. Base required fields include id, name, type, selrect, four points, transform and inverse, parent-id and frame-id. Shapes can also carry x/y/width/height, style attrs, content, children, layout, plugin and reference metadata. The schema is not a closed universal shape map; unknown-field behavior depends on the concrete schema and decode path. Validate against the exact versioned type branch.

The root frame uses all-zero UUID. `parent-id` and `frame-id` have distinct roles. Parent child order is represented by a vector in `:shapes`; children are also entries in `:objects`. Shape-tree helpers reconcile both. Deletion removes descendants from the page object map. `:mov-objects` prevents cycles and disallowed component-copy edits; reordering is order-sensitive.

## Components, libraries, text, paths, layout, tokens and media

Components and shared assets live in file-level maps and have separate schemas. Component copies use component IDs, main-instance references, shape refs and touched override groups; a copy is not a detached duplicate. Text content has legacy DraftJS conversion support and modern structured content. `position-data` is derived layout output and can be regenerated. Path content is typed segment data (`move-to`, `line-to`, `curve-to`, `close-path`) with separate binary backing and geometry helpers. Layout attrs, token bindings and media refs have type-specific validation; media references are checked when shapes are added/changed and backend storage tracking manages blob references. This task did not prove every advanced branch by execution; see coverage gaps.

## Changes and versions

Change records are tagged maps with an operation schema and a page/component context. Common `:mod-obj` payloads carry operations such as `:set`, `:assign` and touched-state changes. A change vector is not equivalent to the resulting document. File format `version`, feature flags, ordered migrations and `vern` (frontend file version) are separate concerns. Revision `revn` is persisted history sequencing, not the file format version.

## Serialization and unknown attributes

The reference uses different mechanisms at different boundaries: Transit handlers for in-process/network-like data, Fressian handlers in JVM paths, schema transforms for `.penpot` v3 JSON entries, and the custom v1 binfile stream. Database-backed file data can be pointer/fragment based. None may be substituted for another without a round-trip fixture. Closed nested schemas reject unsupported keys; open maps and plugin payloads may preserve data differently. The compatibility harness compares all emitted fields and flags unexpected/missing fields; it does not strip unknown attrs.

## Numeric contract

Coordinates are doubles. Shape geometry is redundant across x/y/dimensions, `selrect`, four points, and transform matrices. Penpot's general geometry tolerance is 0.001; it is not a blanket license to change values or normalize arrays. Affine matrix convention is represented by fields `a,b,c,d,e,f`; multiplication and transform functions live in `common/src/app/common/geom/matrix.cljc`. Negative dimensions, NaN/Infinity, serialized coordinate clamping and all bounding-box edge cases are not yet qualified. Reject non-finite JSON numbers in harness input; do not infer target acceptance from this comparator.
