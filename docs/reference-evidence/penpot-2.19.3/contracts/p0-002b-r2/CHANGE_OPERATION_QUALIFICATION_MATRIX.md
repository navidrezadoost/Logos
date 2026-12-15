# Change operation qualification matrix

The full 41-operation JSON inventory is in `CHANGE_OPERATION_QUALIFICATION_MATRIX.json`. Status counts:

| Readiness | Count | Meaning |
|---|---:|---|
| QUALIFIED | 2 | Runtime-backed for the exact paths stated in the matrix |
| PARTIAL | 5 | Some source or runtime evidence, with contract gaps |
| SOURCE_TRACED | 34 | Source-indexed; no live operation contract qualification |
| UNRESOLVED | 0 | No operation omitted from the inventory |

`add-obj` and `mod-obj` were promoted based on live database persistence, fresh reload, and documented conflict/negative observations. This does not qualify every payload branch, error condition, or concurrent-writer case. No other operation is labeled QUALIFIED.
