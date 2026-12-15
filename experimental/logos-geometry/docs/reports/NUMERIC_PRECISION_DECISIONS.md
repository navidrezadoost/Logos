# Numeric precision decisions

- Store all six coefficients and point coordinates as IEEE-754 `f64`, matching the JVM reference record. The existing Skia renderer uses `f32`, which is not an acceptable storage type for this core.
- Preserve reference operation ordering in each expression to avoid avoidable last-bit differences.
- Exact equality is used for algebraic fixture cases when the operation sequence is identical. A tolerance of `1e-14` is attached only to rotation/trigonometric and inverse-division fixtures, where JVM and Rust/libm results can differ by a few ulps.
- No global `0.001` tolerance is enabled. Penpot `close?` and Rust `approx_eq` are explicit caller-selected comparisons.
- The inverse cutoff remains strict `abs(det) < 1e-4`, not a new relative condition estimate.
- The seeded associativity check uses `1e-10` absolute coefficient tolerance. It is a test bound for bounded random inputs in `[-10,10]`, not an API equality threshold. Inverse reconstruction uses `1e-9` for matrices whose determinant magnitude exceeds `0.1`.
- The large-coordinate fixture uses coordinates of order `1e12`, within the source schema's safe range; tests do not claim precision beyond the schema range.
- NaN/infinity remain representable in the raw Rust type to match direct reference constructors. Validation belongs at the future input boundary. Infinities and NaNs are rejected by the Penpot matrix schema and are probed separately from JSON fixtures.
- No rounding, clamping, epsilon snapping, SIMD, or finite-value normalization is introduced.
