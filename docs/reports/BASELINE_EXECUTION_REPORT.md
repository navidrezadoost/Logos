# Baseline execution report

Date: 2026-11-21. Product source:
`$HOME/Documents/Github/Logos-Penpot-Native`. Pinned commit:
`aa12e5208136804cbf8f80870bd4f36c69bee438`. Branch:
`recovery/full-penpot-logos-native`.

## Results

- The real Penpot app is live at `http://127.0.0.1:3449/`. Dashboard, team,
  project, file, full Workspace, frame, rectangle, save/reload, and PNG export
  were exercised in Chromium. Screenshots and export are under
  `baseline-001/evidence/`.
- Native service readiness passed: Nginx frontend, backend 6060, exporter 6061,
  PostgreSQL 5433, and Valkey 6380. The exporter currently binds wildcard
  `*:6061`; see the documented deviation.
- Available memory was 19 GiB; swap use was zero of 8.8 GiB; memory PSI
  averages were zero.
- PostgreSQL migration state was `main` step
  `0158-del-forbidden-file-library-rels`; two files were present in the
  acceptance database and the browser reload restored edits.
- Rust formatting checks passed for both qualified crates using
  `cargo +1.93.0 fmt ... -- --check`.
- The obsolete `Logos-Native` checkout was safely removed after verification;
  the Git bundle and all 70 migrated Rust hashes remain preserved.
- No Docker commands were used and no unrelated databases, volumes, images,
  containers, or networks were changed. Existing resources remain listed in
  `cleanup-001/` reports. Two pre-existing Valkey container processes still
  listen on port 6379; they are outside this task and were not changed.
- Root README and all requested source, architecture, developer, acceptance,
  cleanup and renderer-risk documents were updated or created.
- Sanitized startup log excerpts for PostgreSQL, Valkey and Nginx, the exact
  Nginx/Valkey configs, browser evidence, and checksums are saved in
  `baseline-001/evidence/`. Backend and exporter startup output was not
  persisted; live backend logs showed successful file updates. Valkey logged
  one rejected HTTP-looking loopback connection whose originating process was
  not identified. Current clients are Penpot's backend and exporter.

## Incomplete gates

- The renderer was reused, not independently rebuilt. EMSDK download had
  returned HTTP 403; exact renderer toolchain provenance is incomplete.
- SMTP is not configured. A local development activation helper was used on
  the new test profile before exercising the normal password login. Never
  publish that test credential.
- Exporter process listens on wildcard port 6061 despite loopback intent.
- The separately certified historical source path
  `/tmp/logos-penpot-reference-p0-r1/source` is missing. Current product source
  remains the exact pinned revision.
- Text object creation was not demonstrated. The safe stop commands are
  documented but were not run because this task leaves the accepted runtime
  available for inspection.
- This report was created after service startup; backend and exporter stdout
  were attached to their live terminals rather than persistent files. No raw
  credentials or browser profile are copied into the repository.

The product baseline is therefore **PARTIAL**. Do not proceed with a parallel
editor, broad cleanup, or replacement stack. Resolve the listed gaps against
the genuine Penpot application.
