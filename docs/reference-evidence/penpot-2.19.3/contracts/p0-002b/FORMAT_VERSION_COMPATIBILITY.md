# Format and version compatibility

Keep these dimensions separate:

- `file.version`: document schema/format version consumed by migration and binfile logic.
- `file.vern`: frontend optimistic file-version generation used to prevent old queued edits from replaying onto a replacement version.
- `file.revn`: persisted revision/history sequence used by update-file conflict handling.
- `file.features`: feature set that gates behavior and some validation paths.
- `file.migrations`: ordered set of migration IDs already applied.
- `.penpot` archive version: binfile v1/v3 reader/writer version and archive entry schemas.

`migrate-file` applies the difference between available and recorded migration IDs, synthesizes legacy IDs when migration metadata is absent, and preserves the ordered registry. Binfile v1 and v3 have separate decoding/import paths. The v3 schema encoders/decoders are explicit Malli transforms; v1 uses custom stream markers and Fressian-backed values. Source code must be consulted per version. No archive was generated in this task, so compatibility across old archive versions remains open.
