# Geometry reference contract

Reference: Penpot 2.19.3, commit `aa12e5208136804cbf8f80870bd4f36c69bee438`.
Primary sources: `common/src/app/common/geom/point.cljc`, `rect.cljc`, `matrix.cljc`, `common/src/app/common/geom/shapes/common.cljc`, and `shapes.cljc`.

## Point

`Point` stores `x` and `y` as doubles. `point` with no args is `(0,0)`; two args are stored as provided. `add`, `subtract`, and `multiply` are component-wise. `distance` uses `mth/hypot(dx,dy)`. `close?` compares each coordinate using `mth/close?`, whose default tolerance is `0.001` inclusive. Point transforms use the P0-003 matrix formula: `(x*a + y*c + e, x*b + y*d + f)`. Constructors themselves do not reject NaN or infinity; schema validation has separate safe-number limits.

## Rect

The reference `Rect` record stores eight values: `x,y,width,height,x1,y1,x2,y2`. `make-rect(x,y,w,h)` accepts finite numeric arguments, clamps each dimension with `max(value,0.01)`, and sets near edges from `x,y` and far edges from `x+w,y+h`. If any constructor input is non-finite or non-numeric, it returns the default `(0,0,0.01,0.01)` rect. The zero-arity default and `empty-rect` are that same minimum-size rect. Negative dimensions do not shift the origin; they clamp to `0.01`.

`corners->rect` normalizes both axes with min/absolute difference, then applies the same `0.01` minimum. `rect->points` returns `[top-left, top-right, bottom-right, bottom-left]`. `points->rect` returns nil for no points or non-finite extrema; otherwise it takes coordinate extrema and calls `make-rect`. `bounds->rect` does the same over exactly four corner points. `join-rects` returns nil for an empty input, otherwise covers the minimum near and maximum far edges.

Point containment uses a half-open interval expression with `s=` at each boundary; `s=(a,b)` is strict `abs(a-b) < 1e-4`, so boundaries and values within that distance count as contained. Rectangle overlap includes touching edges and uses the same strict `1e-4` check. Rectangle containment uses exact comparisons on cached corners, with edges included and no epsilon.

`clip-rect` computes max near corners and min far corners, then calls `corners->rect`. It does not return an empty marker for disjoint inputs: reversed clipped corners are normalized and form a positive rect spanning the gap. Touching dimensions clamp to `0.01`. The Rust API calls this source operation `clip`, not a conventional set intersection, and preserves these results.

## Bounds and transforms

Penpot shape geometry has both an axis-aligned `Rect` and a list of four transformed shape points. `shapes.common/transform-points` maps all supplied points; `shapes/bounding-box` and `shapes.common/shapes->rect` compute axis-aligned enclosures from shape points. Rotation therefore keeps an oriented four-corner result distinct from its AABB. The Rust `Bounds` stores those four ordered points. `Bounds::to_rect` computes their axis-aligned enclosure. Bounds union in this slice composes the source operations `bounds->rect`, `join-rects`, then `rect->points`.

Affine composition remains exactly the P0-003 API: `lhs.multiply(rhs)` applies `rhs` first and `lhs` second. No center/pivot is implied by transforming a rectangle's corners.

## Numeric edges and errors

The source schema caps safe numbers at JavaScript's safe integer range. The low-level Point constructor still accepts non-finite `f64` values. Rect construction falls back to the default for non-finite constructor inputs; `points->rect` returns nil for non-finite extrema. Arithmetic may overflow derived far edges even when constructor inputs are finite; the source does not clamp those results. Comparison tolerances are per operation and are not a shared geometry epsilon.

Invalid Point argument types and Rect assertion failures are Clojure boundary errors; the native strongly typed API cannot express those malformed calls. Empty point/rect collections map to `Option::None` where the reference returns nil. No upstream production source is modified.
