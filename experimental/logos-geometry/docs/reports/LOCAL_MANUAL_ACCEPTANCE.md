# Local manual acceptance

## Requirements

- Linux desktop with Node.js 26.10.0 and npx/npm.
- Rust 1.93.0 with `wasm32-unknown-unknown` (the repository toolchain pin
  installs the exact version on first use).
- wasm-bindgen CLI 0.2.126.
- Browser with IndexedDB and WebAssembly.
- Network access during the first pnpm package install if the exact packages
  are not already cached.

The app runs natively and needs no Docker, database, backend, or login.

## Install and start

From the permanent checkout:

```sh
cd "$HOME/Documents/Github/Logos-Native"
npx --yes pnpm@10.28.2 install --frozen-lockfile
npx --yes pnpm@10.28.2 wasm:build
npx --yes pnpm@10.28.2 dev
```

The `dev` command rebuilds release WebAssembly and starts the Dashboard at
<http://127.0.0.1:4174>. The dark banner states that this is a local
development workspace and that data stays in the browser. Press Ctrl+C in the
terminal to stop the native Vite server.

To run the geometry regression playground, use a second terminal:

```sh
cd "$HOME/Documents/Github/Logos-Native"
npx --yes pnpm@10.28.2 dev:playground
```

It opens at <http://127.0.0.1:4173>.

## Manual journey

1. On Dashboard, enter a project name and choose **Create project**.
2. On the project page, enter a design file name and choose **Create file**.
   The browser opens the file editor route.
3. Choose the **＋** rectangle tool button to add rectangles. Select and drag a
   shape to move it. Drag its round corner handle to resize it. Use the
   Rotation slider and numeric inspector fields to edit its geometry.
4. Wait for the header to show **Saved locally**. This status follows the
   IndexedDB transaction commit. **Save now** requests an immediate commit.
5. Refresh the file URL. The app initializes WASM, loads the saved document
   from IndexedDB, and redraws the saved shapes. Use **Back to project** to
   return to the project, or open the file from Dashboard's Recent files.
6. Open another file to confirm its scene remains independent.

This browser origin's IndexedDB is local storage. There is no export/backup
feature yet. For disposable data only, choose **Remove all local test data**
on Dashboard and confirm. This clears Logos projects and files for
`127.0.0.1:4174`; it does not clear another origin or personal browser data.

## Known limits

Only one page and rectangle shapes are editable. Rotated selection uses the
axis-aligned bounds. A stale tab shows a conflict and must reload the newer
file. No automatic merge, undo/redo, cloud save, auth, archive import/export,
or Penpot file compatibility is claimed. The E2E suite creates an isolated
temporary Chromium profile; its cleanup uses the app action and then removes
only that temporary profile directory.
