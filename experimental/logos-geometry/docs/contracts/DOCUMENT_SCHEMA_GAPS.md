# Document schema gaps

The current contract handles local project/file metadata, one ordered page,
the zero-UUID root frame, and rectangle children. These areas remain outside
the qualified subset:

- Multiple pages and page insertion/reorder/delete operations.
- Full Penpot file/page/shape validation and versioned migrations.
- Exact shape schemas beyond the GF-001/GF-003 fields used here.
- Nonzero rotation serialization compatibility with Penpot's full shape
  setup and file codecs.
- Frames as editable user content, nested hierarchy editing, groups, paths,
  text, components, variants, tokens, media, plugins, comments, and prototypes.
- Penpot `:mod-obj` change payload generation, inverse records, undo/redo, and
  authoritative server revision semantics.
- Fressian/Transit/custom binfile/`.penpot` archive encodings.
- Compatibility rules for unknown attributes at each concrete Penpot schema
  branch.

Until these gaps are covered by source-backed fixtures and target validation,
the local JSON document must not be described as a Penpot file.
