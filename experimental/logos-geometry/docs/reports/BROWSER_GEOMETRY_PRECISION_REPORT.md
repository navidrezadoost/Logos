# Browser geometry precision report

## Numeric boundary

Canonical Rect and Matrix values remain `f64` through Rust, wasm-bindgen, and
TypeScript `number`/`Float64Array`. The Canvas 2D context accepts JS numbers;
the canvas backing store is sized to CSS dimensions multiplied by
`devicePixelRatio`, while pointer events are converted from CSS client
coordinates to document coordinates by subtracting the canvas origin and
dividing by app zoom. No `f32` cast is introduced in the playground. The
separate Penpot Skia renderer inspected for future integration uses `f32`, so a
future adapter into that renderer will need its own explicit precision study.

## Browser checks

The Playwright Chromium context used DPR 2. It asserted that backing width is
within one pixel of CSS width times DPR. At app zoom 110%, a click 80 CSS pixels
from the canvas origin created a rectangle at document x/y 72.73, confirming
the app-zoom conversion. The test calls this “browser zoom” in its test title,
but it changes the playground's zoom control; browser chrome zoom was not
automated or qualified.

Numeric probes through the real WASM exports cover:

- Translation at nonzero origins and pointer conversion for rotated shapes.
- Negative scale (`x = 2`, scale `-2` yields `x = -6` for the tested point).
- 1,000 repeated matrix compositions with expected translation within
  `1e-10`.
- Rotation about the rectangle center, with center retained within `1e-12`.
- Source minimum width/height of 0.01.
- Coordinates around `1e12`, remaining finite and ordered.
- Exact edge containment and an outside point using the source geometry rules.
- Rejection of non-finite values and malformed matrix input in native adapter
  tests; the UI exposes any returned error.

There is no global epsilon. Checks use explicit tolerances only in the tests
that compare floating-point results. The browser test also asserts calculated
rotated AABB fields and the corresponding corner list length.

## Bounds of the evidence

This qualifies the app zoom, DPR 2, tested coordinate ranges, and the pinned
Chromium headless build. It does not qualify arbitrary browser zoom, all device
pixel ratios, mobile input, or conversion to Penpot's Skia `f32` renderer.
