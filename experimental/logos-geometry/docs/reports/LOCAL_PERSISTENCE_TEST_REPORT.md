# Local persistence test report

## Result

The native Chromium acceptance suite used a real IndexedDB repository and a
task-owned temporary persistent browser profile. All persistence checks
passed. The test closed and relaunched Chromium against the same profile and
opened the file URL directly. It verified WASM initialization, IndexedDB
hydration, nonempty canvas rendering, stable IDs, shape order, dimensions,
rotation, transformed points, and matrices.

## Covered behavior

- Create, list, rename, load, and reopen projects/files.
- Save only reports success after the IndexedDB transaction commits.
- Document, page, and shape extension fields survive save and reload.
- A second file starts with independent content.
- A stale second tab receives a revision conflict and cannot replace the
  newer committed document.
- An injected IndexedDB write failure remains visible; explicit retry saves
  the dirty document.
- Unknown and deleted file IDs display an error state.
- The explicit Dashboard cleanup action removes test records before the
  temporary profile is removed.

The test does not clear the developer's browser profile or site storage.
`storageRevision` is local metadata and remains separate from Penpot `revn`
and `vern`. The suite does not prove a Penpot archive round trip, remote
durability, or cross-device behavior.

## Evidence

See `p0-006a-evidence/e2e.log`,
`p0-006a-evidence/browser-acceptance-evidence.json`, and
`p0-006a-evidence/editor-saved-shapes.png`. The browser evidence records the
saved logical document, no unexpected console errors, and the intentional
blocked-WASM network failures used to verify the explicit error path.
