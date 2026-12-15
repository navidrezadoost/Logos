# Matrix reference contract

Reference: Penpot 2.19.3 at commit `aa12e5208136804cbf8f80870bd4f36c69bee438`.
Sources: `common/src/app/common/geom/matrix.cljc`, `point.cljc`, and `math.cljc`.

## Representation and coordinates

The record holds six double precision fields in `(a,b,c,d,e,f)` order. For a point `(x,y)`, Penpot computes `(x*a + y*c + e, x*b + y*d + f)`. This matches the common Canvas/SVG six-value layout. Positive rotation uses `(cos θ, sin θ, -sin θ, cos θ)` with angles in degrees.

## Product and composition order

For `multiply(m1,m2)`, Penpot computes:

```text
(a1*a2+c1*b2, b1*a2+d1*b2,
 a1*c2+c1*d2, b1*c2+d1*d2,
 a1*e2+c1*f2+e1, b1*e2+d1*f2+f1)
```

Under the point transform above, the product applies `m2` first, then `m1`. The order is observable: translation multiplied by scale leaves translation unscaled; scale multiplied by translation scales the translation. The two-argument product returns a new matrix on the JVM. In ClojureScript the separate `multiply!` mutates its first matrix. The migration exposes an immutable by-value product.

## Operations implemented in this slice

- Identity is `(1,0,0,1,0,0)`; omitted matrix constructor args are not part of the Rust API.
- Translation factory: `(1,0,0,1,x,y)`.
- Origin scale factory: `(sx,0,0,sy,0,0)`; negative and zero scales are preserved.
- Rotation factory accepts degrees. The pivot overload is not implemented.
- Determinant is `a*d - c*b`.
- Inverse returns a matrix iff `abs(det) >= 1e-4`; otherwise it returns no value. The reference does not throw for singular input.
- Point transform follows the formula above.
- Approximate equality is explicit and component-wise absolute error. Penpot's general `close?` default is `0.001`; `m-equal` accepts a caller-supplied threshold. Rust does not silently apply either threshold.
- Nil matrices have a special identity role in Clojure's `multiply`; Rust does not encode optional/nil matrices. Callers must supply `Matrix::IDENTITY`.

## Numeric and invalid inputs

The record fields are JVM/JS doubles. Arithmetic follows platform IEEE-754 behavior. Construction does not normalize NaN or infinity. Penpot's registered safe-double matrix schema bounds values to JavaScript's safe integer range (±9,007,199,254,740,991), so non-finite and out-of-range values fail schema validation while direct constructors can still hold them. The Rust value type likewise permits all `f64` values and propagates IEEE results. No automatic rounding occurs in arithmetic; formatting uses six decimal places and is outside this core API.

`inverse` uses a strict `< 1e-4` singular check. For NaN determinants the condition is false and arithmetic yields NaN coefficients; the Rust method preserves that behavior. Overflow is not checked or saturated. The Rust API uses `Option<Matrix>` for the reference's nil result on near-singular matrices and does not add panics or error strings for numeric inputs.

## Source caveats and scope

The Clojure namespace also provides pivot transforms, skew, in-place operations, format/decode, rounding, and nil-aware helpers. They are not claimed as migrated. Full source review and call-site categories are in `MATRIX_CALL_SITE_MAP.md`.
