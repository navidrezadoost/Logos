#!/usr/bin/env python3
"""Run every geometry fixture against a fresh Clojure oracle and Rust runner."""
import hashlib
import json
import pathlib
import subprocess
import sys

root = pathlib.Path(__file__).resolve().parents[1]
reference_root = pathlib.Path(__import__("os").environ.get(
    "LOGOS_PENPOT_REFERENCE", "/tmp/logos-penpot-reference-p0-r1/source"
))
common = reference_root / "common"
crate = root / "rust/logos-geometry"
candidate_path = root / "results/GEOMETRY_GOLDEN_FIXTURES.generated.json"
fixture_path = root / "docs/reports/GEOMETRY_GOLDEN_FIXTURES.json"
subprocess.run(["python3", str(root / "reference/generate_geometry_fixtures.py")], cwd=root, check=True)
subprocess.run(["cargo", "build", "--offline", "--release", "--bin", "geometry_runner"], cwd=crate, check=True)
candidate = json.loads(candidate_path.read_text())
fixtures = json.loads(fixture_path.read_text())
expected_by_id = {case["id"]: case for case in fixtures["cases"]}
runner = crate / "target/release/geometry_runner"

def encode_value(key, value):
    if not isinstance(value, list):
        return str(value)
    if not value:
        return ""
    if key == "bounds":
        return "|".join("/".join(",".join(map(str, point)) for point in bound) for bound in value)
    if key in {"points", "matrices", "rects"}:
        return "/".join(",".join(map(str, item)) for item in value)
    return ",".join(map(str, value))

def decode_result(case, encoded):
    kind = case["result_type"]
    if encoded == "null":
        return None
    if kind == "bool":
        if encoded not in {"true", "false"}:
            raise ValueError(f"unexpected boolean token {encoded!r}")
        return encoded == "true"
    if kind == "number":
        return float(encoded)
    if kind in {"point", "rect", "points", "bounds", "optional_rect"}:
        values = [float(value) for value in encoded.split(",")] if "/" not in encoded else None
        if kind == "point":
            return dict(zip(("x", "y"), values))
        if kind in {"rect", "optional_rect"}:
            if len(values) != 8:
                raise ValueError(f"Rect runner returned {len(values)} fields")
            return dict(zip(("x", "y", "width", "height", "x1", "y1", "x2", "y2"), values))
        return [[float(value) for value in pair.split(",")] for pair in encoded.split("/")]
    raise ValueError(f"unsupported result type {kind!r}")

def mismatch(actual, expected, path, tolerance):
    if isinstance(actual, dict) and isinstance(expected, dict):
        errors = []
        for key in sorted(expected.keys() - actual.keys()):
            errors.append(f"{path}.{key}: missing field")
        for key in sorted(actual.keys() - expected.keys()):
            errors.append(f"{path}.{key}: unexpected field")
        for key in sorted(actual.keys() & expected.keys()):
            errors.extend(mismatch(actual[key], expected[key], f"{path}.{key}", tolerance))
        return errors
    if isinstance(actual, list) and isinstance(expected, list):
        if len(actual) != len(expected):
            return [f"{path}: array length expected {len(expected)}, got {len(actual)}"]
        return [error for index, (a, e) in enumerate(zip(actual, expected)) for error in mismatch(a, e, f"{path}[{index}]", tolerance)]
    if isinstance(actual, (int, float)) and not isinstance(actual, bool) and isinstance(expected, (int, float)) and not isinstance(expected, bool):
        equal = abs(actual - expected) <= tolerance if tolerance else actual == expected
        if equal and tolerance == 0 and actual == 0 and expected == 0:
            import math
            equal = math.copysign(1.0, actual) == math.copysign(1.0, expected)
        return [] if equal else [f"{path}: expected {expected!r}, got {actual!r}"]
    return [] if actual == expected else [f"{path}: expected {expected!r}, got {actual!r}"]

failures = []
count = 0
for fresh_case in candidate["cases"]:
    case = expected_by_id.get(fresh_case["id"])
    if case is None:
        failures.append(f"case {fresh_case['id']}: missing from checked fixture corpus")
        continue
    without_hash = {key: value for key, value in case.items() if key != "sha256"}
    digest = hashlib.sha256(json.dumps(without_hash, sort_keys=True, separators=(",", ":"), allow_nan=False).encode()).hexdigest()
    if digest != case["sha256"]:
        failures.append(f"case {case['id']} $.sha256: expected {case['sha256']}, recomputed {digest}")
    tol = float(case.get("tolerance", 0.0))
    failures.extend(f"case {case['id']} {path}" for path in mismatch(fresh_case["expected"], case["expected"], "$.expected", tol))
    payload = ";".join(f"{key}={encode_value(key, value)}" for key, value in sorted(case["input"].items()))
    command = [str(runner), case["operation"], case["id"], payload]
    try:
        process = subprocess.run(command, cwd=crate, text=True, capture_output=True)
    except OSError as error:
        failures.append(f"case {case['id']} $.runner: failed to start: {error}")
        continue
    count += 1
    if process.returncode:
        failures.append(f"case {case['id']} $.error: unexpected Rust error: {process.stderr.strip()}")
        continue
    try:
        returned_id, token = process.stdout.strip().split("\t", 1)
        actual = decode_result(case, token)
        if returned_id != case["id"]:
            failures.append(f"case {case['id']} $.id: expected {case['id']!r}, got {returned_id!r}")
        failures.extend(f"case {case['id']} {path}" for path in mismatch(actual, case["expected"], "$.expected", tol))
    except Exception as error:
        failures.append(f"case {case['id']} $.result: invalid output: {error}")

extra = set(expected_by_id) - {case["id"] for case in candidate["cases"]}
failures.extend(f"case {identifier}: not returned by fresh reference oracle" for identifier in sorted(extra))
print(f"geometry differential cases={count} mismatches={len(failures)}")
for failure in failures:
    print(failure)
if failures:
    sys.exit(1)
