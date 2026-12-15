# Comparator precision tests

Executed `python3 -m unittest -v test_compat.py`: 11/11 passed. Executed `python3 compat.py self-test`: 10/10 passed. Covered exact values, explicit category tolerance override, distinct coordinate/affine categories, identity/revision exact classification, positive/negative zero, tiny values, large coordinates, non-finite values, bool-vs-int, structural mismatches, deterministic paths, and ordered arrays.

The tests validate comparator behavior, not Penpot's numerical serialization tolerance. Repeated matrix composition and reference-derived float drift remain not qualified.
