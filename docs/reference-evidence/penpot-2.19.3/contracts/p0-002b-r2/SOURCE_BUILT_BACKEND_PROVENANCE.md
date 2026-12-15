# Source-built backend provenance

- Source commit: `aa12e5208136804cbf8f80870bd4f36c69bee438`.
- Source path: `/tmp/logos-penpot-reference-p0-r1/source`, mounted read-only.
- Source status at finish: clean.
- Runtime image: local `penpotapp/devenv@sha256:47f60262ec3a3098347eddb7308cf17fe7b4ab53e85cb911693843881b7b3013`.
- Executable: `/opt/clojure/bin/clojure`.
- Startup command: `-A:dev -M -m app.main` from `backend/`.
- Runtime: Zulu OpenJDK 27.0.1.1; image-provenance record is in `evidence/dev-image-provenance.txt`.
- Dependency resolution: Clojure classpath completed offline after copying R1 Maven and Git caches into the R2-owned cache. No official backend image was pulled.
- Migration owner: the application startup path applied its normal source migrations. No database tables or seed records were invented by the harness.

This uses the pinned source directly. It is not a standalone backend JAR or independently reproducible release image. `evidence/source-commit-final.txt` and `evidence/source-git-status-final.txt` record final integrity.
