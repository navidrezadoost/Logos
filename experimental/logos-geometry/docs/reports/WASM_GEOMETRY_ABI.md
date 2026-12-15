# WASM geometry ABI

## Adapter

The thin `logos-geometry-wasm` crate depends on `logos-geometry` by local path.
It does not change the native crate's dependencies or mathematical types. The
adapter uses `wasm-bindgen` 0.2.126, pinned to the installed CLI version, and
builds for `wasm32-unknown-unknown`. Its public functions accept and return
`f64` scalars, typed slices, booleans, or copied number arrays. No Rust struct
layout, raw pointer, retained JavaScript buffer, or unsafe code crosses the ABI.

## Exported operations

| Export | Input | Output / behavior |
|---|---|---|
| `adapter_version`, `adapter_build_hash` | none | Adapter and source/toolchain identity |
| `rect_make` | x, y, width, height | Source-compatible eight-field Rect; finite inputs required, dimensions floor at 0.01 |
| `matrix_compose` | two six-value matrices | Six-value composition; right operand applies first |
| `point_transform` | six-value matrix and x/y | Transformed point pair |
| `rect_translate` | Rect origin/size and dx/dy | Translated Rect fields |
| `rect_resize` | x, y, width, height | Rect fields with Penpot minimum-size rule |
| `rect_transformed_bounds` | x/y/size and degrees | 16 values: Rect AABB fields then four ordered corner pairs |
| `rect_pointer_to_local` | Rect, angle, pointer x/y | Inverse rotation about the rectangle center, returned in local coordinates |
| `rect_rotation_transform` | Rect and angle | Six center-pivot matrix coefficients followed by six inverse coefficients; used to persist transform state |
| `rect_contains_point` | Rect and point | Penpot point containment, including its source edge window |
| `rects_overlap` | two `[x,y,width,height]` arrays | Penpot overlap semantics, including touching-edge behavior |
| `batch_rect_bounds` | flat five-value records `[x,y,w,h,degrees]` | 16 values per shape: AABB fields then ordered corners; at most 100,000 shapes |
| `geometry_operation_count` | none | Diagnostic count of geometry exports executed in this WASM instance |

Rect fields are `[x,y,width,height,x1,y1,x2,y2]`. Bounds corners use the P0-004
order: top-left, top-right, bottom-right, bottom-left. Matrix coefficients use
`[a,b,c,d,e,f]` and map `(x,y)` to `(a*x+c*y+e,b*x+d*y+f)`.

## Ownership, errors, and memory

The client owns its `Float64Array`. `wasm-bindgen` marshals slice input into
linear memory for the call. Rust returns `Vec<f64>` values which the generated
glue copies to JavaScript-owned arrays and then frees in WASM. The adapter keeps
no borrowed buffer after return. This copy boundary is deliberate; batching
reduces per-shape bridge calls. No zero-copy claim is made.

Functions reject non-finite coordinates, derived edge/matrix overflow, invalid
matrix lengths, malformed rectangle arrays, malformed batch stride, and
oversized batches with a `JsValue` exception. wasm-bindgen propagates these as
JavaScript exceptions through the typed client; the app constrains normal UI
inputs and does not fall back to TypeScript geometry. Initialization errors
are shown in the app error state. Finite zero and negative dimensions follow
the P0-004 Rect constructor's minimum-size behavior.

WASM memory belongs to the initialized module and can grow. The app reports
`memory.buffer.byteLength` as reserved linear-memory capacity, not live heap
usage. The module does not retain references across calls, so memory growth
does not invalidate application-owned state. Initialization is idempotent at
the loader level: React owns one resolved client instance; a failed load shows
an error and exposes an explicit retry.

## Build identity and compatibility

`scripts/build-wasm.mjs` hashes the adapter/core Rust sources, Cargo manifests
and lockfiles, and rustc version. It passes that SHA-256 into the build and
writes a manifest with adapter version, source hash, compiler, bindgen version,
and generated WASM SHA-256. The browser checks the exported version and source
hash against the generated manifest before enabling geometry controls. Rebuild
when source inputs change. ABI changes require an adapter version bump and
regenerated bindings. The current ABI is a proof-of-concept, not yet a stable
cross-application promise.
