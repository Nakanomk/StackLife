#!/usr/bin/env python3
# SQL adapted from Perfetto v59.1, Copyright 2024 The Android Open Source Project.
# SPDX-License-Identifier: Apache-2.0
# https://github.com/google/perfetto/tree/1e9c61e9844affd7dccd3d42d9ea9f3a3d10cf6d
# src/trace_processor/perfetto_sql/stdlib/android/frames/timeline.sql (android_frames_layers):
# match expected/actual by process and frame ID. Use FrameTimeline's app token directly,
# as in docs/data-sources/frametimeline.md, without requiring HWUI or SF slices.
# src/trace_processor/importers/proto/frame_timeline_event_parser.cc: jank/present labels.
# src/trace_processor/shell/query_subcommand.cc: explicit CSV independent of terminal formatting.
# StackLife adds its bench window, five-run grouping, nearest rank and release thresholds.
"""Score five already-warmed traces of ONE scenario per material using local Perfetto v59.1.

For ordinary scenes provide exactly one activity layer per trace. For an assistant scene
add --assistant-scene NAME --layer-evidence RUNNER.txt; pass each material's five traces
in iteration order. RUNNER.txt is raw `am instrument -w -r` output from that scene.
Its setup receipts identify the idle main surface(s) *before* the modal is shown.
Require exactly one matching main and one distinct modal; never infer roles from token
order, frame count, or the layer's numerical ID. Each layer must independently pass.
Collect ONE scene per invocation on an authorized, idle device with both benchmark APKs installed:
  runner=io.github.nakanomk.stacklife.macrobenchmark
  scene=assistantPanelOpen   # or assistantPanelClose, assistantPlanBrowse
  test="$runner.AppearanceBenchmark#$scene"
  timeout 300s adb -s "$SERIAL" shell am instrument -w -r -e class "$test[glass=false],$test[glass=true]" \\
    "$runner/androidx.test.runner.AndroidJUnitRunner" > "$dir/$scene.runner"
On timeout force-stop only the runner and .bench and discard the capture. Require OK (2 tests).
Pull the ten trace files named by that output from its benchmark.outputDirPath, without renaming.
  python3 macrobenchmark/frame_gate.py --trace-processor "$TP" --assistant-scene "$scene" \\
    --layer-evidence "$dir/$scene.runner" --glass "$dir"/*_"$scene"_glass_true__iter*.perfetto-trace \\
    --solid "$dir"/*_"$scene"_glass_false__iter*.perfetto-trace
Use a fresh directory per scene; no dryRunMode or iterations override. Record 120 Hz, 1x font/
animation, thermal state, material and fixture alongside the run; take recordings separately.
Qualify the material, warm-up, quiet device and trace boundaries at collection time.
Exit 0: passed; 1: budget failed; 2: invalid input, evidence or processor error.
"""

import argparse
import csv
import hashlib
import io
import json
from pathlib import Path
import re
import subprocess


PACKAGE = "io.github.nakanomk.stacklife.bench"
COMPONENT = PACKAGE + "/io.github.nakanomk.stacklife.MainActivity"
QUERY = f"""
WITH target AS (SELECT upid FROM process WHERE name = '{PACKAGE}'),
frames AS (
  SELECT a.upid, a.layer_name, a.surface_frame_token, a.dur, a.ts + a.dur AS actual_end,
         NULL AS expected_end, (a.jank_type GLOB '*App Deadline Missed*'
          OR a.jank_type GLOB '*Dropped Frame*' OR a.present_type = 'Dropped Frame') AS missed
  FROM actual_frame_timeline_slice a JOIN target USING (upid)
  UNION ALL
  SELECT e.upid, e.layer_name, e.surface_frame_token, e.dur, NULL, e.ts + e.dur, 0
  FROM expected_frame_timeline_slice e JOIN target USING (upid)
)
SELECT upid, layer_name, surface_frame_token, count(actual_end) AS actuals,
       count(expected_end) AS expecteds, min(dur) AS min_dur,
       max(actual_end) - max(expected_end) AS overrun_ns, max(missed) AS missed
FROM frames
WHERE layer_name GLOB 'TX - {COMPONENT}#*' OR layer_name GLOB '{COMPONENT}#*'
   OR (coalesce(layer_name, '') = '' AND surface_frame_token > 0)
GROUP BY upid, layer_name, surface_frame_token
"""
SCENES = ("assistantPanelOpen", "assistantPanelClose", "assistantPlanBrowse")
LAYER = re.compile(rf"(?:TX - )?{re.escape(COMPONENT)}#([0-9]+)")
RECEIPT = re.compile(r"^INSTRUMENTATION_STATUS: stacklife_layers=(\w+):(glass|solid):([0-4]):(\d+(?:,\d+)*)$")
TRACE_LINK = re.compile(r"file://(AppearanceBenchmark_(\w+)_glass_(true|false)__iter00([0-4])_[\d-]+\.perfetto-trace)")


def evidence(path, scene):
    roots = {}
    files = {}
    succeeded = False
    with path.open(encoding="utf-8") as stream:
        for line in stream:
            succeeded |= line.strip() == "OK (2 tests)"
            for match in TRACE_LINK.finditer(line):
                if match[2] != scene:
                    raise ValueError(f"{path}: other benchmark scene in output: {match[2]}")
                key = ("glass" if match[3] == "true" else "solid", int(match[4]))
                if files.setdefault(key, match[1]) != match[1]:
                    raise ValueError(f"{path}: conflicting trace names for {key}")
            if not line.startswith("INSTRUMENTATION_STATUS: stacklife_layers="):
                continue
            match = RECEIPT.fullmatch(line.rstrip())
            if not match or match[1] != scene:
                raise ValueError(f"{path}: malformed or wrong-scene layer receipt")
            key = match[2], int(match[3])
            if key in roots:
                raise ValueError(f"{path}: duplicate layer receipt for {key}")
            roots[key] = set(match[4].split(","))
    if not succeeded or len(roots) != 10 or files.keys() != roots.keys():
        raise ValueError(f"{path}: need a successful two-material run with ten trace links and idle-main receipts")
    return {key: (ids, files[key]) for key, ids in roots.items()}


def trace_digest(path):
    if not path.is_file():
        raise ValueError(f"not a trace file: {path}")
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.digest()


def read_frames(processor, path, root_ids=None):
    result = subprocess.run(
        [processor, "query", "--quiet", "--format", "csv", str(path.absolute()), QUERY],
        capture_output=True, text=True, timeout=30,
    )
    if result.returncode:
        raise ValueError(f"{path}: processor exited {result.returncode}: {result.stderr.strip()}")
    return parse_frames(path, csv.reader(io.StringIO(result.stdout), strict=True), root_ids)


def parse_frames(path, rows, root_ids):
    if next(rows, None) != ["upid", "layer_name", "surface_frame_token", "actuals", "expecteds", "min_dur", "overrun_ns", "missed"]:
        raise ValueError(f"{path}: unexpected processor CSV columns")
    layers = {}
    processes = set()
    for row in rows:
        if len(row) != 8 or not (name := LAYER.fullmatch(row[1])):
            raise ValueError(f"{path}: invalid frame row {row}")
        if row[3:5] != ["1", "1"] or int(row[2]) <= 0 or int(row[5]) <= 0 or row[7] not in ("0", "1"):
            raise ValueError(f"{path}: incomplete/ambiguous frame in {row[1]} token {row[2]} (actual={row[3]}, expected={row[4]})")
        processes.add(row[0])
        role = "main" if root_ids is None or name[1] in root_ids else "modal"
        if role not in layers:
            layers[role] = (row[1], [], 0)
        layer, ns, missed = layers[role]
        if layer != row[1]:
            raise ValueError(f"{path}: ambiguous {role} layers: {layer}, {row[1]}")
        ns.append(int(row[6]))
        layers[role] = layer, ns, missed + int(row[7])
    wanted = {"main"} if root_ids is None else {"main", "modal"}
    if len(processes) != 1 or layers.keys() != wanted:
        raise ValueError(f"{path}: need one target process and layers {sorted(wanted)}; found {sorted(layers)}")
    return layers


def score(samples, material):
    overruns = []
    misses = 0
    iterations = []
    for path, (layer, ns, missed) in samples:
        iterations.append(dict(trace=str(path), layer=layer, windowFrames=len(ns), misses=missed))
        overruns.extend(ns)
        misses += missed
    overruns.sort()
    count = len(overruns)
    p95_ns = overruns[(95 * count - 1) // 100]  # ceil(0.95 * count) - 1
    p99_ns = overruns[(99 * count - 1) // 100]
    if material == "glass":
        # Fixed 120 Hz device: allow occasional one-interval slips, not a long tail.
        passed = p95_ns <= 8_333_333 and p99_ns <= 16_666_667 and 100 * misses < 5 * count
    else:
        passed = p95_ns <= 0 and 100 * misses < count
    return dict(iterations=iterations, windowFrames=count, p95Ms=p95_ns / 1_000_000,
                appMissedOrDropped=misses, appMissedOrDroppedPct=100 * misses / count,
                p99Ms=p99_ns / 1_000_000, passed=passed)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--trace-processor", default="trace_processor_shell", help="installed offline shell binary")
    parser.add_argument("--assistant-scene", choices=SCENES)
    parser.add_argument("--layer-evidence", type=Path, help="raw AndroidJUnitRunner status output for this assistant scene")
    for mode in ("glass", "solid"):
        parser.add_argument(f"--{mode}", type=Path, nargs=5, action="extend", metavar="TRACE", required=True)
    args = parser.parse_args()
    modes = {"glass": args.glass, "solid": args.solid}
    if bool(args.assistant_scene) != bool(args.layer_evidence):
        parser.error("--assistant-scene and --layer-evidence must be used together")
    try:
        roots = evidence(args.layer_evidence, args.assistant_scene) if args.layer_evidence else None
        report = {}
        seen = {}
        for mode, paths in modes.items():
            if len(paths) != 5:
                raise ValueError(f"--{mode} requires exactly five traces")
            for path in paths:
                digest = trace_digest(path)
                if digest in seen:
                    raise ValueError(f"duplicate trace input: {path} has identical contents to {seen[digest]}")
                seen[digest] = path
            per_layer = {}
            for i, path in enumerate(paths):
                ids = None
                if roots:
                    ids, filename = roots[(mode, i)]
                    if path.name != filename:
                        raise ValueError(f"{path}: expected {mode} iteration {i} trace {filename} from the runner")
                for role, frames in read_frames(args.trace_processor, path, ids).items():
                    per_layer.setdefault(role, []).append((path, frames))
            scores = {role: score(samples, mode) for role, samples in per_layer.items()}
            report[mode] = (dict(scene=args.assistant_scene, layers=scores, passed=all(s["passed"] for s in scores.values()))
                            if roots else scores["main"])
    except (OSError, ValueError, csv.Error, subprocess.TimeoutExpired) as error:
        parser.exit(2, f"{parser.prog}: {error}\n")
    print(json.dumps(report, indent=2))
    return 0 if all(group["passed"] for group in report.values()) else 1


if __name__ == "__main__":
    raise SystemExit(main())
