# Geometry fixture provenance

`GEOMETRY_GOLDEN_FIXTURES.json` contains 52 cases. Expected values are generated
by `reference/generate_geometry_oracle.clj`, which loads the pinned Penpot Common
implementation with the native Clojure CLI. `reference/generate_geometry_fixtures.py`
adds source metadata and a SHA-256 for each normalized case. It writes a candidate
under `results/`; promotion to the canonical fixture file is a separate copy.

Every case records an ID, operation, input, oracle result, source path, pinned
commit, comparison policy, invariant, and digest. Bounds use ordered four-point
arrays. Rect values retain all eight source fields. Null represents Clojure nil.
The default comparison is exact, including sign of zero. Only distance and
rotation cases declare a narrow absolute tolerance where Clojure/JVM and Rust
floating-point evaluation may differ in the final bit.

The differential script regenerates a fresh candidate on each run, validates
the canonical per-case digests and metadata, runs the optimized Rust runner, and
compares structure and numeric values. It never writes the canonical fixture.
Current evidence: 52 cases, 0 mismatches; see `results/geometry-differential.log`.

Cases for NaN and infinity cannot be represented in standards-compliant JSON.
Those paths use a live Clojure probe (`results/geometry-nonfinite-oracle.log`)
and Rust unit tests instead of fabricated JSON fixture values.
