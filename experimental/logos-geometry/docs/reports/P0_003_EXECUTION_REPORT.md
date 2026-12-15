# LOGOS-P0-003 execution report

## Status

**RUST MATRIX CORE QUALIFIED** for the supported subset declared in `MATRIX_REFERENCE_CONTRACT.md`. All gates below pass. This does not claim full Penpot matrix API parity or live Penpot integration.

## Final answers

1. **Native only:** Yes. The pinned Clojure oracle, Rust compilation/tests, Python differential runner, and benchmarks ran natively. No Docker command ran.
2. **Implemented:** Identity value, constructor, translation/scale/rotation factories, Penpot-order multiplication, determinant, thresholded inverse, point transform, and explicit absolute approximate comparison.
3. **Authentic fixtures:** 20 cases generated from the pinned Clojure matrix and point namespaces. They include identity and general products, translation/scale/rotation compositions, both noncommutative orderings, negative/zero scale, tiny coefficients, large coordinates, repeated products, singular and invertible inverse, inverse cutoff boundary, determinant, and point transform. Non-finite behavior is captured in the Clojure probe log because JSON has no NaN/Infinity number representation.
4. **Differential:** 20 cases, zero mismatches against both stored outputs and a fresh oracle run.
5. **Precision:** Exact numeric comparison by default; `1e-14` absolute tolerance only for trigonometric and inverse-division fixture cases. No global `0.001` tolerance.
6. **Edge cases:** Negative/zero scale, tiny values, large coordinates, singularity cutoff, IEEE non-finite propagation, and inputs remaining unchanged passed.
7. **Properties:** Executed 5,000 deterministic iterations with seed `0x003003A6FF1`; identity, associativity with `1e-10` absolute coefficient bound, inverse reconstruction, determinant formula, composition/point transform, finite results, and immutable input checks passed.
8. **Performance:** Native measurements are in `MATRIX_BENCHMARK_REPORT.md`. Rust release medians: multiply 9.59 ns, identity multiply 9.80 ns, 16-composition chain 33.39 ns, and point transform 6.60 ns. Separate Clojure/JVM values are reported with warm-up and runtime caveats. Peak process RSS was sampled; Clojure allocation counts were not instrumented. No cross-runtime speedup claim is made.
9. **Maintainability/WASM:** The small `f64`, value-based, safe Rust API is suitable for a future value-level WASM boundary. WASM and browser execution were not qualified.
10. **Existing Rust geometry:** The renderer aliases Skia `Matrix` backed by `f32`. Reuse is not suitable as the source of this `f64` affine contract; the integration proposal requires an ownership/conversion decision.
11. **Integration boundary:** No Penpot call site changed. See the focused adapter, precision, feature flag, fallback, and rollback proposal.
12. **Reference preserved:** Yes. Pinned source remains at the recorded commit and clean. Matrix and point source SHA-256 values appear in `SHA256SUMS`.
13. **Protected resources:** No database or Logos-owned resource was changed. R1/R2 runtime resources remain untouched; Docker was not used to inspect or stop them.
14. **Next slice:** No next migration slice was started. P0-003 evidence is ready for CTO review; the next slice still needs separate authorization.

## Acceptance gates

| Gate | Status | Evidence |
|---|---|---|
| M0 — Original reference remains clean | PASS | Pinned HEAD and clean status recorded in `NATIVE_ENVIRONMENT_REPORT.md`. |
| M1 — Native-only toolchain qualified | PASS | Native toolchain report; Cargo runs offline without dependencies. |
| M2 — Supported reference semantics documented | PASS | `MATRIX_REFERENCE_CONTRACT.md`; full namespace omissions are listed. |
| M3 — Authentic golden fixtures | PASS | 20 fixtures from the live pinned Clojure functions; source hashes recorded. |
| M4 — Rust compiles and tests pass | PASS | `cargo test --all-targets --offline`; successful output in `results/cargo-test.log`. |
| M5 — Differential tests pass | PASS | 20 cases, zero mismatches in `results/differential.log`. |
| M6 — Edge behavior matches | PASS | Edge tests and non-finite oracle probe log. |
| M7 — Seeded properties pass | PASS | 5,000 deterministic iterations, `matrix_properties.rs`. |
| M8 — Benchmarks executed with method | PASS | Both native runs, runtime settings and process RSS in `MATRIX_BENCHMARK_REPORT.md`. |
| M9 — Quality review completed | PASS | `MATRIX_IMPLEMENTATION_REVIEW.md`. |
| M10 — Integration and rollback proposal | PASS | `MATRIX_INTEGRATION_PROPOSAL.md`. |
| M11 — No Docker execution or new containers | PASS | No Docker command or container creation ran. |
| M12 — Protected source/state untouched | PASS | Reference clean; no database, app, or Logos resource was changed. |
| M13 — Portable evidence and checksums | PASS | `P0_003_REVIEW.zip` and `SHA256SUMS`. |

## Reproduction commands

```sh
cd /tmp/logos-native-migration/rust/logos-geometry
cargo fmt --check
cargo test --all-targets --offline
cargo bench --offline --bench matrix_bench
cd /tmp/logos-native-migration
python3 reference/differential.py
```

The differential runner invokes the reference script under the pinned checkout's `common/` directory. It does not edit that checkout.
