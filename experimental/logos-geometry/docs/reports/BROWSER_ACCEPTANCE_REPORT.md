# Browser acceptance report

## Result

Native Playwright Chromium acceptance passed all 13 Logos workflow checks and
all four existing geometry-playground regressions. The application uses the
real IndexedDB repository and actual Rust/WASM module; the persistence suite
does not substitute a mock repository.

The checks cover the fresh Dashboard and empty states; project and file
creation; automatic Editor navigation; create, move, resize, and rotate;
save acknowledgment; refresh and reopen; a fresh Chromium process using the
same persistent profile; project/file rename and recent-file navigation;
file isolation; unknown-field retention; stale-writer conflicts; storage
failure and retry; invalid/deleted routes; blocked WASM; rendered pixels; and
explicit test-data cleanup.

The direct cold-start test opened `/files/:fileId`, initialized WASM, loaded
the stored document, hydrated its shapes, and verified rendered canvas pixels.
No console errors occurred. The four failed network requests in the evidence
are intentional WASM-blocking cases.

## Evidence files

- `p0-006a-evidence/e2e.log` — full output for both browser suites.
- `p0-006a-evidence/browser-acceptance-evidence.json` — sanitized checks,
  timings, saved logical document, and console/request records.
- `p0-006a-evidence/editor-saved-shapes.png` — saved scene screenshot.

The browser result is automated evidence. The user has not reported a manual
acceptance run.
