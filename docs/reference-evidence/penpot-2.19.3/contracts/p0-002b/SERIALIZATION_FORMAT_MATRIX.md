# Serialization format matrix

| Boundary | Format / implementation | Version and conversion | Scope/status |
|---|---|---|---|
| In-memory | CLJ/CLJS maps, records, UUIDs, path-data values, pointer maps | Common schema and migrations | Source verified; not a wire format |
| Transit | Cognitect Transit with Penpot handlers; `app.common.transit/encode`, `decode`, string APIs | Writer options and registered handlers matter | Source verified; exact file application uses vary |
| Fressian | `app.common.fressian` custom read/write handlers | Custom records including shape and path data | Used by JVM/v1 paths; bytes not fixture-compared |
| DB file data | Backend file storage helpers and pointer/fragment data; file metadata and history rows are separate | Current source has DB-backed/pointer implementations plus migration paths | No isolated DB round trip run |
| Binfile v1 | `app.binfile.v1`; magic/header marks, Zstandard stream, custom records | Reader/migration dispatch inside importer | Source identified; no archive fixture generated |
| Binfile v3 | `app.binfile.v3`; schema-transformed JSON entries in ZIP plus assets | manifest/schema and archive migration logic | Source identified; no archive fixture generated |
| Renderer input | Common page/shape structures passed to renderers | renderer-specific runtime and derived data | Not a file storage encoding; PNG is not native compatibility evidence |

Do not compare these byte streams as if they were interchangeable. See `FORMAT_VERSION_COMPATIBILITY.md` and `STORAGE_ROUNDTRIP_CONTRACT.md`.
