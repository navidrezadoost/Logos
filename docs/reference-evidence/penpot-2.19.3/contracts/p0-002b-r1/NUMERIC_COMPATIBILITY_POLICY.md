# Numeric compatibility policy

The comparator now uses exact numeric equality unless a caller supplies per-category tolerance. Categories are coordinates, dimensions, affine matrix coefficients, rotation, opacity, color channels, derived bounds, and serialized floats. Each starts at absolute=0 and relative=0; this is a conservative test policy, not a claim that Penpot always serializes bit-identically. IDs/references, enum/string values, booleans, operation type, structural presence, ordered collections, revisions/version numbers, counts, and indexes compare exactly.

Source evidence: `common/src/app/common/math.cljc` defines `float-equal-precision` as 0.001 and `close?` as absolute difference `<= precision`; `close-map?` applies that helper only to numeric values in maps passed to that function. Call sites include selected geometry and color logic. The helper does not establish a global persistence comparator rule.

Comparator edge policy: positive and negative zero differ; NaN/infinity mismatch and cannot be canonical JSON; no implicit rounding or normalization; all diffs use deterministic JSON paths. Relative/absolute thresholds may be introduced only with category-specific fixture evidence.
