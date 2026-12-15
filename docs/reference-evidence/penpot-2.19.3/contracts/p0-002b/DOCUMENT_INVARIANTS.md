# Document invariants

| Area | Verified source rule | Confidence / gap |
|---|---|---|
| File initialization | `make-file` calls file schema check; default data creates one page; options default to `components-v2=true` and `base-font-size="16px"` | Verified by GF-001 against pinned Common runtime |
| Page root | Root object is frame at `uuid/zero`; normal empty shape setup gives 0.01 by 0.01 bounds | Verified by GF-001 |
| IDs | File/page/shape identities are UUID typed; fixture IDs fixed for repeatability | Schema and fixture run; generation policy beyond explicit IDs not fully characterized |
| Hierarchy | Ordered child UUIDs in parent `:shapes`; child records have `parent-id`, `frame-id`; shape object map holds nodes | Verified by GF-003; referential validation varies by feature/version |
| Delete | shape-tree deletion removes selected node and descendants from map and parent vector | Source-only in this run |
| Reorder | child order matters and is preserved; `:reorder-children` uses IDs to order existing child sequence | Verified by GF-004 |
| Geometry | geometry helpers keep x/y, selrect, points and transform in step; direct assoc can break them | Source contract; path fixture covers basic derived bounds only |
| Numeric values | CLJC uses numeric values; math close helpers use 0.001 default for geometry-like comparisons | Comparator tested at +/- values; negative dimensions and non-finite acceptance remain unqualified |
| Change validity | schema validation before processing by default; backend also checks affected file/schema; repair may emit changes | Source-only; negative behavior matrix not exercised |
| Revision | `revn` is backend persistence/history sequence; `vern` tracks file version generation; format `version` is separate | Source definitions and frontend persistence path; no isolated backend save fixture |
| Undo | change entries carry forward/inverse vectors; stack cursor supports undo/redo and truncates redo tail on append | Common stack + frontend source; fixture verifies cursor transition only |
| Text | modern `position-data` is derived layout state; legacy DraftJS path remains for compatibility | Source/memory; no rich text fixture |
| Unknown attrs | closed schemas can reject undeclared attrs; exact retention depends on schema/codec | Not fully tested; harness detects dropped/extra JSON keys |
