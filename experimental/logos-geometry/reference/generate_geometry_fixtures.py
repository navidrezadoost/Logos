#!/usr/bin/env python3
"""Generate a fresh, source-backed geometry fixture candidate (never promote it)."""
import hashlib
import json
import pathlib
import subprocess
import sys

root = pathlib.Path(__file__).resolve().parents[1]
inputs_path = root / "reference/geometry_fixture_inputs.json"
oracle_path = root / "results/geometry_oracle.generated.json"
candidate_path = root / "results/GEOMETRY_GOLDEN_FIXTURES.generated.json"
reference_root = pathlib.Path(__import__("os").environ.get(
    "LOGOS_PENPOT_REFERENCE", "/tmp/logos-penpot-reference-p0-r1/source"
))
common = reference_root / "common"
inputs = json.loads(inputs_path.read_text())
subprocess.run(["clojure", "-M", str(root / "reference/generate_geometry_oracle.clj"), str(inputs_path), str(oracle_path)], cwd=common, check=True)
oracle = json.loads(oracle_path.read_text())
expected = {case["id"]: case["expected"] for case in oracle["cases"]}
def source_path(operation):
    if operation in {"point", "point_add", "point_subtract", "point_multiply", "point_distance", "point_close"}:
        return "common/src/app/common/geom/point.cljc"
    if operation in {"bounds_transform", "bounds_transform_chain", "rect_transform", "rect_transform_rotation"}:
        return ["common/src/app/common/geom/matrix.cljc", "common/src/app/common/geom/point.cljc", "common/src/app/common/geom/rect.cljc"]
    if operation == "bounds_union":
        return "common/src/app/common/geom/rect.cljc"
    if operation == "points_rect":
        return "common/src/app/common/geom/rect.cljc"
    if operation in {"bounds_rect", "bounds_from_rect"}:
        return ["common/src/app/common/geom/rect.cljc", "common/src/app/common/geom/point.cljc"]
    return "common/src/app/common/geom/rect.cljc"

cases = []
for fixture in inputs["cases"]:
    case = dict(fixture)
    case["expected"] = expected[case["id"]]
    case["source_path"] = source_path(case["operation"])
    case["reference_commit"] = inputs["reference_commit"]
    case["comparison_policy"] = case.get("comparison_policy", "exact")
    encoded = json.dumps(case, sort_keys=True, separators=(",", ":"), ensure_ascii=False, allow_nan=False).encode()
    case["sha256"] = hashlib.sha256(encoded).hexdigest()
    cases.append(case)

candidate = {
    "reference_commit": inputs["reference_commit"],
    "normalization": "Point objects use {x,y}; Rect objects use all eight source fields; Bounds use ordered four-point arrays NW, NE, SE, SW. Nil results are JSON null.",
    "comparison_policy": "Exact per case unless a case declares a narrow absolute tolerance.",
    "cases": cases,
}
candidate_path.write_text(json.dumps(candidate, sort_keys=True, separators=(",", ":"), allow_nan=False) + "\n")
print(f"fixture_candidate={candidate_path} cases={len(cases)} expected_from_live_clojure={len(expected)}")
