# Compatibility regression results

| Check | Result |
|---|---|
| GF-001 | PASS |
| GF-002 | PASS |
| GF-003 | PASS |
| GF-004 | PASS |
| GF-005 | PASS |
| GF-006 | PASS: live persistence assertions in the dedicated backend; see its execution report |
| Comparator unit tests | 11 passed |
| Comparator self-test | 10 of 10 passed |

The comparator keeps exact numeric comparisons by default. The regression detects missing and unexpected fields, preserves array order, distinguishes reference and candidate failures, and reports numeric mismatches rather than normalizing them. GF-001–005 output is `evidence/GF001-005-regression.json`; unit and self-test outputs are in the same evidence directory. GF-006 uses the observed backend result and explicit assertions; it was not passed through the old pure transformation adapter because that adapter has no persistence fixture case.
