#!/usr/bin/env python3
"""Run pinned Clojure oracle and compare every golden case with native Rust."""
import json
import math
import pathlib
import subprocess
import sys

root = pathlib.Path(__file__).resolve().parents[1]
fixtures_path = root / "docs/reports/MATRIX_GOLDEN_FIXTURES.json"
fresh_path = root / "results" / "MATRIX_GOLDEN_FIXTURES.fresh.json"
reference_root = pathlib.Path(__import__("os").environ.get(
    "LOGOS_PENPOT_REFERENCE", "/tmp/logos-penpot-reference-p0-r1/source"
))
common = reference_root / "common"
crate = root / "rust" / "logos-geometry"

subprocess.run(["clojure", "-M", str(root / "reference/generate_fixtures.clj"), str(fixtures_path), str(fresh_path)], cwd=common, check=True)
subprocess.run(["cargo", "build", "--release", "--bin", "matrix_runner"], cwd=crate, check=True)
fixtures = json.loads(fixtures_path.read_text())
fresh = json.loads(fresh_path.read_text())
expected_by_id = {case["id"]: case["reference"] for case in fresh["cases"]}
runner = crate / "target/release/matrix_runner"

def joined(seq):
    return ",".join(str(x) for x in seq) if seq is not None else "-"

def compare(actual, expected, tolerance):
    if isinstance(actual, list) and isinstance(expected, list):
        return len(actual) == len(expected) and all(compare(a, e, tolerance) for a, e in zip(actual, expected))
    if actual is None or expected is None:
        return actual is expected
    if isinstance(actual, (float, int)) and isinstance(expected, (float, int)):
        return actual == expected if tolerance == 0 else abs(actual - expected) <= tolerance
    return actual == expected

total = 0
failures = []
for case in fixtures["cases"]:
    args = [str(runner), case["operation"], case["id"], joined(case.get("matrix")), joined(case.get("rhs")), joined(case.get("point")), ";".join(joined(v) for v in case.get("values", [])) or "-", str(case.get("x", case.get("degrees", 0))), str(case.get("y", 0))]
    line = subprocess.run(args, check=True, text=True, capture_output=True).stdout.strip()
    identifier, result = line.split("\t", 1)
    actual = None if result == "null" else [float(v) for v in result.split(",")]
    if len(args) and case["operation"] == "determinant":
        actual = actual[0]
    oracle = expected_by_id[case["id"]]
    if not compare(oracle, case["reference"], float(case.get("tolerance", 0.0))):
        failures.append(f"{case['id']}: fixture changed from live oracle: stored={case['reference']} live={oracle}")
    if identifier != case["id"] or not compare(actual, oracle, float(case.get("tolerance", 0.0))):
        failures.append(f"{case['id']}: expected {oracle}, got {actual}")
    total += 1

print(f"differential cases={total} mismatches={len(failures)}")
for failure in failures:
    print(failure)
if failures:
    sys.exit(1)
