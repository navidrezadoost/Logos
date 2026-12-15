# Storage round-trip contract

A complete native storage round trip must compare logical document state after `create → persist → load → decode/migrate`, not just output image pixels. The backend storage path can keep page data in pointer/fragment rows while metadata and history reside in other DB rows. A `.penpot` export is an archive conversion, not a copy of DB representation.

Required future assertions: shape IDs and references survive; child ordering is stable; optional and plugin metadata are retained; migration IDs/features persist; media references remain valid; revisions do not move backward; decoded page geometry remains coherent; failures do not silently drop unrecognized content. Byte equality is required only for boundaries where the exact byte encoding is a stated contract.

This task did not mutate a DB or generate an archive. Storage save/reload, fragment collection, archive versions, concurrent writes and corrupt-input recovery are explicitly unverified. GF-006 is blocked pending a dedicated disposable backend/database.
