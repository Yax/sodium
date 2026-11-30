#!/usr/bin/env python3
"""Judge one results directory written by testenv/run-tests.sh.

Usage: testenv/report.py <results-dir> [--update-references] [--references DIR]

Compares screenshots with testenv/references/, benchmark numbers with the baseline runs (if any), checks logs and
endurance heap growth, and writes summary.md and summary.json into the results directory. Never runs the game.
Rules: testenv/DESIGN.md, section "Report".

Exit code: 0 everything passed, 1 a regression or failure, 2 the harness itself failed (missing files, bad arguments).
"""

import argparse
import datetime
import json
import re
import shutil
import statistics
import sys
from pathlib import Path

try:
    from PIL import Image, ImageChops
except ImportError:  # pragma: no cover
    print("Error: Pillow is missing (sudo apt install python3-pil).", file=sys.stderr)
    sys.exit(2)

SCRIPT_DIR = Path(__file__).resolve().parent

PIXEL_THRESHOLD = 16          # a pixel differs if its largest channel difference is above this (of 255)
MAX_DIFFERING_FRACTION = 0.005  # a scene fails if more than 0.5% of its pixels differ
# Scenes that need their own limit. Empty since the tests run on the fixed world (DESIGN.md, "Fixed test world").
SCENE_MAX_DIFFERING_FRACTION = {}
MEDIAN_MIN_CHANGE = 3.0       # percent; regression/improvement threshold for the median frame time (at least)
P99_MIN_CHANGE = 5.0          # percent; same for p99
# Per-frame breakdown fields of benchmark.json (median per run), reported but never judged; absent in old results.
BREAKDOWN = ("acquireMs", "submitMs", "presentMs", "tickSyncMs", "cpuMs", "gpuMs")
MIN_RUNS = 3                  # fewer benchmark runs per side: report numbers, never fail
MAX_HEAP_GROWTH = 25.0        # percent; endurance heap at the end vs. after the first minute

LOG_PATTERNS = [
    ("Game crashed", re.compile(r"Game crashed")),
    ("Exception in thread", re.compile(r"Exception in thread")),
    ("[Render thread/ERROR]", re.compile(r"\[Render thread/ERROR\]")),
    ("Vulkan validation error", re.compile(r"validation error", re.IGNORECASE)),
]
MAX_LOG_MATCHES = 5
# Lines that match LOG_PATTERNS but are known to be harmless (see DESIGN.md, "Known log noise").
IGNORED_LOG_LINES = [
    re.compile(r"Illegal option value 0 for Anisotropic Filtering"),  # caused by the gametest framework's defaults
]


class HarnessError(Exception):
    """The results directory is not usable: exit code 2."""


def load_json(path, required_by_harness=False):
    """Return (data, problem). A harness file that is missing or broken raises HarnessError."""
    try:
        with open(path, encoding="utf-8") as f:
            return json.load(f), None
    except FileNotFoundError:
        if required_by_harness:
            raise HarnessError(f"missing {path}")
        return None, f"missing {path.name}"
    except (OSError, ValueError) as e:
        if required_by_harness:
            raise HarnessError(f"cannot read {path}: {e}")
        return None, f"cannot read {path.name}: {e}"


def run_number(path):
    m = re.fullmatch(r"run-(\d+)", path.name)
    return int(m.group(1)) if m else None


def fmt(value, digits=2):
    return "–" if value is None else f"{value:.{digits}f}"


def fmt_pct(value):
    return "–" if value is None else f"{value:+.1f}%"


class Report:
    def __init__(self, results_dir, references_dir, update_references):
        self.dir = results_dir
        self.refs = references_dir
        self.update_references = update_references
        self.failures = []   # {"category", "message"}
        self.warnings = []
        self.launches = []
        self.screenshots = []
        self.performance = []
        self.endurance = []
        self.environment = {}
        self.references_updated = []
        self.run = None

    # -- helpers ------------------------------------------------------------------------------------------------------

    def fail(self, category, message):
        self.failures.append({"category": category, "message": message})

    def warn(self, message):
        self.warnings.append(message)

    def rel(self, path):
        try:
            return str(Path(path).relative_to(self.dir))
        except ValueError:
            return str(path)

    # -- discovery ----------------------------------------------------------------------------------------------------

    def collect(self):
        if not self.dir.is_dir():
            raise HarnessError(f"results directory {self.dir} does not exist")
        self.run, _ = load_json(self.dir / "run.json", required_by_harness=True)
        if not isinstance(self.run, dict):
            raise HarnessError("run.json is not an object")

        sides = ["current"]
        if self.run.get("baseline"):
            sides.append("baseline")
        elif (self.dir / "baseline").is_dir():
            sides.append("baseline")
            self.warn("baseline/ exists but run.json names no baseline")

        runs = []
        for side in sides:
            side_dir = self.dir / side
            variants = sorted(p for p in side_dir.iterdir() if p.is_dir()) if side_dir.is_dir() else []
            if not variants:
                raise HarnessError(f"no {side} runs in {self.dir}")
            for variant_dir in variants:
                run_dirs = sorted((p for p in variant_dir.iterdir() if p.is_dir() and run_number(p)),
                                  key=run_number)
                if not run_dirs:
                    raise HarnessError(f"no run-N directories in {self.rel(variant_dir)}")
                for run_dir in run_dirs:
                    launch, _ = load_json(run_dir / "launch.json", required_by_harness=True)
                    runs.append((side, variant_dir.name, run_number(run_dir), run_dir, launch))

        expected = set(self.run.get("variants") or [])
        for side in sides:
            found = {v for s, v, *_ in runs if s == side}
            for missing in sorted(expected - found):
                raise HarnessError(f"run.json lists variant {missing}, but {side}/{missing}/ is missing")
        return runs

    # -- stability ----------------------------------------------------------------------------------------------------

    def check_launch(self, side, variant, n, run_dir, launch):
        suites = launch.get("suites") or []
        entry = {"side": side, "variant": variant, "run": n, "path": self.rel(run_dir), "suites": suites,
                 "exitCode": launch.get("exitCode"), "timedOut": bool(launch.get("timedOut")),
                 "durationSeconds": launch.get("durationSeconds"), "worldCopySeconds": launch.get("worldCopySeconds"),
                 "problems": [], "crashReports": [],
                 "logMatches": [], "outputs": {}}
        problems = entry["problems"]

        if entry["timedOut"]:
            problems.append(f"timed out after {launch.get('timeoutSeconds')} s")
        elif entry["exitCode"] != 0:
            problems.append(f"exited with code {entry['exitCode']}")

        crash_dir = run_dir / "crash-reports"
        if crash_dir.is_dir():
            entry["crashReports"] = sorted(self.rel(p) for p in crash_dir.rglob("*") if p.is_file())
            if entry["crashReports"]:
                problems.append(f"{len(entry['crashReports'])} crash report(s)")

        log = run_dir / "latest.log"
        if not log.is_file():
            problems.append("no latest.log (the game did not start?)")
        for log_file in (log, run_dir / "gradle.log"):
            if not log_file.is_file():
                continue
            counts = {}
            with open(log_file, encoding="utf-8", errors="replace") as f:
                for lineno, line in enumerate(f, 1):
                    if any(ignored.search(line) for ignored in IGNORED_LOG_LINES):
                        continue
                    for label, pattern in LOG_PATTERNS:
                        if pattern.search(line):
                            counts[label] = counts.get(label, 0) + 1
                            if counts[label] <= MAX_LOG_MATCHES:
                                entry["logMatches"].append({"file": log_file.name, "line": lineno, "pattern": label,
                                                            "text": line.rstrip()[:300]})
            for label, count in counts.items():
                problems.append(f"{log_file.name}: {count} line(s) with '{label}'")

        wanted = ["environment", "worldgen"] + [s for s in ("regression", "benchmark", "endurance") if s in suites]
        for name in wanted:
            data, problem = load_json(run_dir / f"{name}.json")
            entry["outputs"][name] = data
            if problem:
                problems.append(problem)

        # Tests run on the pre-generated world only: any generated chunk fails the launch (DESIGN.md, "Fixed test
        # world"). A missing worldgen.json is already a problem above.
        worldgen = entry["outputs"].get("worldgen")
        entry["worldgenChunks"] = None
        if isinstance(worldgen, dict):
            chunks = worldgen.get("worldgenChunks")
            if not isinstance(chunks, int) or isinstance(chunks, bool):
                problems.append("worldgen.json has no worldgenChunks")
                self.fail("worldgen", f"{side} {variant} run-{n}: worldgen.json has no worldgenChunks, so it is "
                                      "unknown whether terrain was generated")
            else:
                entry["worldgenChunks"] = chunks
                if chunks > 0:
                    problems.append(f"{chunks} chunk(s) generated")
                    self.fail("worldgen", f"{side} {variant} run-{n}: {chunks} chunk(s) were generated during the "
                                          "launch; tests must only use the pre-generated world (steps: "
                                          f"{worldgen.get('steps')})")

        entry["verdict"] = "fail" if problems else "ok"
        stability = [p for p in problems if "chunk(s) generated" not in p and "worldgenChunks" not in p]
        if stability:
            self.fail("stability", f"{side} {variant} run-{n}: " + "; ".join(stability))
        self.launches.append(entry)
        return entry

    # -- screenshots --------------------------------------------------------------------------------------------------

    def check_screenshots(self, entry, run_dir):
        regression = entry["outputs"].get("regression")
        if not isinstance(regression, dict):
            return
        variant, n = entry["variant"], entry["run"]
        for scene in regression.get("scenes") or []:
            name = scene.get("name", "?")
            shot = run_dir / scene.get("screenshot", f"screenshots/{name}.png")
            ref = self.refs / variant / f"{name}.png"
            res = {"variant": variant, "run": n, "scene": name, "status": scene.get("status"),
                   "screenshot": self.rel(shot), "reference": str(ref), "diff": None,
                   "differingPixels": None, "differingPercent": None, "maxDifference": None}
            self.screenshots.append(res)

            if not shot.is_file():
                res["verdict"] = "missing"
                self.fail("screenshot", f"{variant} {name}: screenshot {self.rel(shot)} is missing")
                continue
            failed_status = scene.get("status") != "ok"

            if not ref.is_file():
                res["verdict"] = "new"
            else:
                self.compare(res, shot, ref, n)

            if failed_status:
                res["verdict"] = "timeout" if scene.get("status") == "timeout" else "bad-status"
                self.fail("screenshot", f"{variant} {name}: scene status '{scene.get('status')}' "
                                        "(terrain not ready)")
            elif res["verdict"] in ("fail", "size-mismatch"):
                self.fail("screenshot", f"{variant} {name}: {self.describe_diff(res)}")

            if self.update_references:
                self.update_reference(res, shot, ref, entry, failed_status)

    @staticmethod
    def describe_diff(res):
        if res["verdict"] == "size-mismatch":
            return f"size differs from the reference ({res['sizeDetail']})"
        limit = SCENE_MAX_DIFFERING_FRACTION.get(res["scene"], MAX_DIFFERING_FRACTION)
        return (f"{res['differingPercent']:.2f}% of pixels differ (limit {limit * 100:.1f}%), "
                f"max channel difference {res['maxDifference']}")

    def compare(self, res, shot, ref, n):
        with Image.open(shot) as a_img, Image.open(ref) as b_img:
            a = a_img.convert("RGB")
            b = b_img.convert("RGB")
        if a.size != b.size:
            res["verdict"] = "size-mismatch"
            res["sizeDetail"] = f"{a.size[0]}x{a.size[1]} vs reference {b.size[0]}x{b.size[1]}"
            return
        diff = ImageChops.difference(a, b)
        r, g, bl = diff.split()
        maxdiff = ImageChops.lighter(ImageChops.lighter(r, g), bl)
        mask = maxdiff.point(lambda v: 255 if v > PIXEL_THRESHOLD else 0)
        differing = mask.histogram()[255]
        total = a.size[0] * a.size[1]
        res["differingPixels"] = differing
        res["differingPercent"] = 100.0 * differing / total
        res["maxDifference"] = maxdiff.getextrema()[1]
        limit = SCENE_MAX_DIFFERING_FRACTION.get(res["scene"], MAX_DIFFERING_FRACTION)
        res["verdict"] = "fail" if differing > limit * total else "pass"
        if differing:
            out = self.dir / "diffs" / res["variant"] / (res["scene"] + ("" if n == 1 else f"-run-{n}") + ".png")
            out.parent.mkdir(parents=True, exist_ok=True)
            dimmed = a.point(lambda v: v // 3)
            dimmed.paste((255, 0, 0), mask=mask)
            dimmed.save(out)
            res["diff"] = self.rel(out)

    def update_reference(self, res, shot, ref, entry, failed_status):
        if entry["verdict"] != "ok" or failed_status:
            self.warn(f"{res['variant']} {res['scene']}: reference not updated (the launch or scene failed)")
            return
        if res["verdict"] == "pass" and res["differingPixels"] == 0:
            return  # identical, nothing to do
        ref.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(shot, ref)
        self.references_updated.append(str(ref))
        if res["verdict"] in ("fail", "size-mismatch"):
            # The user accepted the new image: drop the failure recorded for it.
            prefix = f"{res['variant']} {res['scene']}: "
            self.failures = [f for f in self.failures
                             if not (f["category"] == "screenshot" and f["message"].startswith(prefix))]
        res["verdict"] = "updated"

    # -- performance --------------------------------------------------------------------------------------------------

    def check_performance(self, has_baseline):
        values = {}  # (variant, scenario) -> side -> metric -> [values]
        breakdown = {}  # (variant, scenario) -> side -> field -> [per-run medians]
        setup = {}   # (variant, scenario) -> "WxH, rd N" of the current side (or the baseline's if missing)
        for entry in self.launches:
            bench = entry["outputs"].get("benchmark")
            if not isinstance(bench, dict):
                continue
            for sc in bench.get("scenarios") or []:
                ft = sc.get("frameTimeMs") or {}
                if sc.get("windowWidth") and (entry["side"] == "current" or
                                              (entry["variant"], sc.get("name", "?")) not in setup):
                    setup[(entry["variant"], sc.get("name", "?"))] = (
                        f"{sc.get('windowWidth')}x{sc.get('windowHeight')}, rd {sc.get('renderDistance')}")
                slot = values.setdefault((entry["variant"], sc.get("name", "?")), {}).setdefault(
                    entry["side"], {"median": [], "p99": [], "fps": []})
                if isinstance(ft.get("median"), (int, float)):
                    slot["median"].append(float(ft["median"]))
                if isinstance(ft.get("p99"), (int, float)):
                    slot["p99"].append(float(ft["p99"]))
                fps = (sc.get("fps") or {}).get("mean")
                if isinstance(fps, (int, float)):
                    slot["fps"].append(float(fps))
                parts = breakdown.setdefault((entry["variant"], sc.get("name", "?")), {}).setdefault(
                    entry["side"], {f: [] for f in BREAKDOWN})
                for f in BREAKDOWN:
                    med = (sc.get(f) or {}).get("median")
                    if isinstance(med, (int, float)) and (f != "gpuMs" or sc[f].get("samples")):
                        parts[f].append(float(med))

        for (variant, scenario), sides in sorted(values.items()):
            cur = sides.get("current", {"median": [], "p99": [], "fps": []})
            base = sides.get("baseline") if has_baseline else None
            row = {"variant": variant, "scenario": scenario, "setup": setup.get((variant, scenario)),
                   "currentRuns": len(cur["median"]), "baselineRuns": len(base["median"]) if base else 0,
                   "fps": {"current": statistics.median(cur["fps"]) if cur["fps"] else None,
                           "baseline": statistics.median(base["fps"]) if base and base["fps"] else None}}
            for metric, minimum in (("median", MEDIAN_MIN_CHANGE), ("p99", P99_MIN_CHANGE)):
                row[metric] = self.compare_metric(cur[metric], base[metric] if base else [], minimum)
            # Median over runs of each run's median, per side (None where old results lack the field).
            row["breakdown"] = {
                side: {f: statistics.median(v) if v else None for f, v in parts.items()}
                for side, parts in breakdown.get((variant, scenario), {}).items()
                if side == "current" or has_baseline}

            if not has_baseline:
                row["verdict"] = "no-baseline"
            elif not cur["median"] or not base or not base["median"]:
                row["verdict"] = "missing-data"
                self.warn(f"{variant} {scenario}: benchmark numbers missing on one side, not compared")
            elif min(row["currentRuns"], row["baselineRuns"]) < MIN_RUNS:
                row["verdict"] = "too-few-runs"
            else:
                verdicts = [row["median"]["verdict"], row["p99"]["verdict"]]
                if "regression" in verdicts:
                    row["verdict"] = "regression"
                    worse = [m for m in ("median", "p99") if row[m]["verdict"] == "regression"]
                    self.fail("performance", f"{variant} {scenario}: " + ", ".join(
                        f"{m} frame time {fmt_pct(row[m]['changePercent'])} (threshold "
                        f"{row[m]['thresholdPercent']:.1f}%)" for m in worse))
                elif "improvement" in verdicts:
                    row["verdict"] = "improvement"
                else:
                    row["verdict"] = "within-noise"
            self.performance.append(row)

        if has_baseline and self.performance and any(r["verdict"] == "too-few-runs" for r in self.performance):
            self.warn(f"fewer than {MIN_RUNS} benchmark runs per side: performance is reported but never fails")

    @staticmethod
    def compare_metric(cur_vals, base_vals, minimum):
        """Median of the run values per side; noise = spread (max - min) of the baseline's runs."""
        m = {"current": statistics.median(cur_vals) if cur_vals else None,
             "baseline": statistics.median(base_vals) if base_vals else None,
             "currentRuns": cur_vals, "baselineRuns": base_vals,
             "currentSpreadPercent": None, "changePercent": None, "noisePercent": None,
             "thresholdPercent": None, "verdict": None}
        if m["current"]:
            m["currentSpreadPercent"] = 100.0 * (max(cur_vals) - min(cur_vals)) / m["current"]
        if m["current"] is not None and m["baseline"]:
            m["changePercent"] = 100.0 * (m["current"] - m["baseline"]) / m["baseline"]
            m["noisePercent"] = 100.0 * (max(base_vals) - min(base_vals)) / m["baseline"]
            m["thresholdPercent"] = max(m["noisePercent"], minimum)
            if m["changePercent"] > m["thresholdPercent"]:
                m["verdict"] = "regression"      # frame time went up
            elif m["changePercent"] < -m["thresholdPercent"]:
                m["verdict"] = "improvement"
            else:
                m["verdict"] = "within-noise"
        return m

    # -- endurance ----------------------------------------------------------------------------------------------------

    def check_endurance(self, entry):
        data = entry["outputs"].get("endurance")
        if not isinstance(data, dict):
            return
        samples = [s for s in ((data.get("heapUsedMb") or {}).get("samples") or [])
                   if isinstance(s, (list, tuple)) and len(s) == 2]
        ft = data.get("frameTimeMs") or {}
        res = {"side": entry["side"], "variant": entry["variant"], "run": entry["run"],
               "completed": bool(data.get("completed")), "minutes": data.get("minutes"), "loops": data.get("loops"),
               "frames": data.get("frames"), "frameTimeMedianMs": ft.get("median"), "frameTimeP99Ms": ft.get("p99"),
               "heapAfterFirstMinuteMb": None, "heapEndMb": None, "heapGrowthPercent": None, "problems": []}
        if not res["completed"]:
            res["problems"].append("did not complete")
        if len(samples) < 2:
            res["problems"].append(f"only {len(samples)} heap sample(s)")
        else:
            # samples[0] is taken at the start, samples[1] after the first minute.
            first, end = float(samples[1][1]), float(samples[-1][1])
            res["heapAfterFirstMinuteMb"], res["heapEndMb"] = first, end
            res["heapGrowthPercent"] = 100.0 * (end - first) / first if first else None
            if res["heapGrowthPercent"] is not None and res["heapGrowthPercent"] > MAX_HEAP_GROWTH:
                res["problems"].append(f"heap grew {res['heapGrowthPercent']:.1f}% (limit {MAX_HEAP_GROWTH:.0f}%)")
        res["verdict"] = "fail" if res["problems"] else "ok"
        if res["problems"]:
            if entry["side"] == "current":
                self.fail("endurance", f"{entry['variant']}: " + "; ".join(res["problems"]))
            else:
                res["verdict"] = "fail (baseline, informational)"
                self.warn(f"baseline endurance {entry['variant']}: " + "; ".join(res["problems"]))
        self.endurance.append(res)

    # -- environment --------------------------------------------------------------------------------------------------

    def check_environment(self):
        for entry in self.launches:
            env = entry["outputs"].get("environment")
            if not isinstance(env, dict):
                continue
            side_envs = self.environment.setdefault(entry["side"], {})
            side_envs.setdefault(entry["variant"], env)
            requested = entry["variant"].split("-", 1)[1]
            actual = str(env.get("drawBackend", "")).lower()
            if requested != "auto" and actual != requested:
                self.fail("environment", f"{entry['side']} {entry['variant']} run-{entry['run']}: draw backend is "
                                         f"'{env.get('drawBackend')}', not the requested '{requested}'")
        cur, base = self.environment.get("current", {}), self.environment.get("baseline", {})
        for variant in sorted(set(cur) & set(base)):
            for key in ("drawBackend", "driver", "device"):
                if cur[variant].get(key) != base[variant].get(key):
                    self.warn(f"{variant}: {key} differs between current ({cur[variant].get(key)}) and baseline "
                              f"({base[variant].get(key)})")

    # -- main ---------------------------------------------------------------------------------------------------------

    def analyse(self):
        runs = self.collect()
        has_baseline = any(side == "baseline" for side, *_ in runs)
        for side, variant, n, run_dir, launch in runs:
            entry = self.check_launch(side, variant, n, run_dir, launch)
            if side == "current":
                self.check_screenshots(entry, run_dir)
            self.check_endurance(entry)
        self.check_performance(has_baseline)
        self.check_environment()
        if not any(r["verdict"] != "new" for r in self.screenshots) and self.screenshots:
            self.warn("no references exist for any scene; run with --update-references to accept these screenshots")

    def summary(self, error=None):
        verdict = "error" if error else ("fail" if self.failures else "pass")
        launches = [{k: v for k, v in e.items() if k != "outputs"} for e in self.launches]
        run = self.run if isinstance(self.run, dict) else {}
        return {
            "verdict": verdict,
            "exitCode": {"pass": 0, "fail": 1, "error": 2}[verdict],
            "error": error,
            "generated": datetime.datetime.now().astimezone().isoformat(timespec="seconds"),
            "resultsDir": str(self.dir),
            "run": {k: run.get(k) for k in ("mode", "suites", "only", "window", "present", "repeats", "variants", "current",
                                             "baseline", "world", "startTime", "endTime", "status", "fake")},
            "thresholds": {"pixelThreshold": PIXEL_THRESHOLD, "maxDifferingPercent": MAX_DIFFERING_FRACTION * 100,
                           "medianMinChangePercent": MEDIAN_MIN_CHANGE, "p99MinChangePercent": P99_MIN_CHANGE,
                           "minRuns": MIN_RUNS, "maxHeapGrowthPercent": MAX_HEAP_GROWTH},
            "failures": self.failures,
            "warnings": self.warnings,
            "launches": launches,
            "screenshots": self.screenshots,
            "referencesUpdated": self.references_updated,
            "performance": self.performance,
            "endurance": self.endurance,
            "environment": self.environment,
        }

    def markdown(self, s):
        out = []
        title = {"pass": "PASS", "fail": "FAIL", "error": "HARNESS ERROR"}[s["verdict"]]
        out.append(f"# Sodium test results: {title}\n")
        run = s["run"]
        cur = run.get("current") or {}
        lines = [f"Results: `{self.dir.name}`"]
        if cur:
            lines.append(f"Current: `{(cur.get('sha') or '')[:10]}` on {cur.get('branch')}"
                         + (" (uncommitted changes)" if cur.get("dirty") else ""))
        if run.get("baseline"):
            b = run["baseline"]
            patched = b.get("patchedFromCurrent") or []
            lines.append(f"Baseline: `{b.get('ref')}` = `{(b.get('sha') or '')[:10]}`"
                         + (f" (copied from current: {', '.join(patched)})" if patched else ""))
        if run.get("mode"):
            lines.append(f"Mode: {run.get('mode')}, suites {', '.join(run.get('suites') or [])}, "
                         f"{run.get('repeats')} repeats, variants {', '.join(run.get('variants') or [])}")
        if run.get("only"):
            lines.append(f"Only: {', '.join(run['only'])} (everything else was not run and is not judged)")
        if run.get("window"):
            lines.append(f"Benchmark window: {run['window']}")
        if run.get("present"):
            lines.append("Presentation: " + ("frames are not shown (headless swapchain)" if run["present"] == "headless"
                                             else "frames are shown on the X screen"))
        if run.get("world"):
            w = run["world"]
            lines.append(f"World: `{w.get('name')}` (verified in {w.get('verifySeconds')} s)")
        elif run.get("fake"):
            lines.append("World: not checked (fake mode)")
        if run.get("startTime"):
            lines.append(f"Time: {run.get('startTime')} to {run.get('endTime') or '?'} ({run.get('status')})")
        if run.get("fake"):
            lines.append("**Fake mode: these numbers come from a stub, not the game.**")
        out.append("  \n".join(lines) + "\n")

        if s["error"]:
            out.append(f"**The harness failed:** {s['error']}\n")
        if s["failures"]:
            out.append("## Failures\n")
            out += [f"- **{f['category']}**: {f['message']}" for f in s["failures"]]
            out.append("")
        if s["warnings"]:
            out.append("## Warnings\n")
            out += [f"- {w}" for w in s["warnings"]]
            out.append("")

        if s["launches"]:
            out.append("## Launches\n")
            out.append("| Side | Variant | Run | Suites | Exit | Time | World copy | Generated chunks | Result |")
            out.append("|---|---|---|---|---|---|---|---|---|")
            for e in s["launches"]:
                result = "ok" if e["verdict"] == "ok" else "**" + "; ".join(e["problems"]) + "**"
                copy = "–" if e.get("worldCopySeconds") is None else f"{e['worldCopySeconds']:.1f} s"
                chunks = "–" if e.get("worldgenChunks") is None else e["worldgenChunks"]
                out.append(f"| {e['side']} | {e['variant']} | {e['run']} | {', '.join(e['suites'])} | "
                           f"{'timeout' if e['timedOut'] else e['exitCode']} | {e['durationSeconds']} s | {copy} | "
                           f"{chunks} | {result} |")
            matches = [(e, m) for e in s["launches"] for m in e["logMatches"]]
            if matches:
                out.append("\nLog lines:\n\n```")
                out += [f"{e['path']}/{m['file']}:{m['line']}: {m['text']}" for e, m in matches[:20]]
                out.append("```")
            out.append("")

        if s["screenshots"]:
            out.append("## Screenshots\n")
            out.append(f"A pixel differs if a channel is off by more than {PIXEL_THRESHOLD}; a scene fails above "
                       f"{MAX_DIFFERING_FRACTION * 100:.1f}% differing pixels.\n")
            out.append("| Variant | Scene | Verdict | Differing | Max diff | Diff image |")
            out.append("|---|---|---|---|---|---|")
            for r in s["screenshots"]:
                v = r["verdict"] if r["verdict"] in ("pass", "new", "updated") else f"**{r['verdict']}**"
                pct = "–" if r["differingPercent"] is None else f"{r['differingPercent']:.3f}%"
                diff = f"[{r['diff']}]({r['diff']})" if r["diff"] else ""
                out.append(f"| {r['variant']} | {r['scene']} | {v} | {pct} | {'–' if r['maxDifference'] is None else r['maxDifference']} | {diff} |")
            if s["referencesUpdated"]:
                out.append(f"\n{len(s['referencesUpdated'])} reference(s) updated.")
            out.append("")

        if s["performance"]:
            out.append("## Performance\n")
            has_base = any(r["verdict"] != "no-baseline" for r in s["performance"])
            if has_base:
                out.append("Frame times in ms: median over runs of each run's median / p99. Noise is the spread "
                           "(max − min) of the baseline's runs; the threshold is max(noise, "
                           f"{MEDIAN_MIN_CHANGE:.0f}%) for the median and max(noise, {P99_MIN_CHANGE:.0f}%) for "
                           "p99. Positive change = slower.\n")
                out.append("| Variant | Scenario | Setup | Runs (B/C) | Median B → C | Change | Noise | p99 B → C "
                           "| Change | Noise | Verdict |")
                out.append("|---|---|---|---|---|---|---|---|---|---|---|")
                for r in s["performance"]:
                    md, p = r["median"], r["p99"]
                    v = f"**{r['verdict']}**" if r["verdict"] == "regression" else r["verdict"]
                    out.append(f"| {r['variant']} | {r['scenario']} | {r.get('setup') or '–'} | "
                               f"{r['baselineRuns']}/{r['currentRuns']} | "
                               f"{fmt(md['baseline'])} → {fmt(md['current'])} | {fmt_pct(md['changePercent'])} | "
                               f"{fmt(md['noisePercent'], 1)}% | {fmt(p['baseline'])} → {fmt(p['current'])} | "
                               f"{fmt_pct(p['changePercent'])} | {fmt(p['noisePercent'], 1)}% | {v} |")
            else:
                out.append("No baseline: numbers only (median over runs). Use `--baseline <ref>` to compare.\n")
                out.append("| Variant | Scenario | Setup | Runs | Median ms | Spread | p99 ms | Spread | FPS |")
                out.append("|---|---|---|---|---|---|---|---|---|")
                for r in s["performance"]:
                    md, p = r["median"], r["p99"]
                    out.append(f"| {r['variant']} | {r['scenario']} | {r.get('setup') or '–'} | {r['currentRuns']} | "
                               f"{fmt(md['current'])} | "
                               f"{fmt(md['currentSpreadPercent'], 1)}% | {fmt(p['current'])} | "
                               f"{fmt(p['currentSpreadPercent'], 1)}% | {fmt(r['fps']['current'], 1)} |")
            rows = [r for r in s["performance"]
                    if any(v is not None for v in (r.get("breakdown", {}).get("current") or {}).values())]
            if rows:
                out.append("\nWhere the frame time goes (current side, ms, median over runs of each run's median): "
                           "time blocked in swapchain acquire, submit (waits for the GPU to finish the previous frame), "
                           "present and the gametest tick sync; CPU = frame time minus those; "
                           "GPU from timestamp queries (– where unavailable).\n")
                out.append("| Variant | Scenario | Setup | Frame | Acquire | Submit | Present | Tick sync | CPU | GPU |")
                out.append("|---|---|---|---|---|---|---|---|---|---|")
                for r in rows:
                    b = r["breakdown"]["current"]
                    out.append(f"| {r['variant']} | {r['scenario']} | {r.get('setup') or '–'} | "
                               f"{fmt(r['median']['current'])} | " +
                               " | ".join(fmt(b.get(f)) for f in BREAKDOWN) + " |")
            out.append("")

        if s["endurance"]:
            out.append("## Endurance\n")
            out.append("| Side | Variant | Completed | Minutes | Loops | Median / p99 ms | Heap 1st min → end | "
                       "Growth | Verdict |")
            out.append("|---|---|---|---|---|---|---|---|---|")
            for r in s["endurance"]:
                v = r["verdict"] if r["verdict"] == "ok" else "**" + "; ".join(r["problems"]) + "**"
                out.append(f"| {r['side']} | {r['variant']} | {'yes' if r['completed'] else 'no'} | {r['minutes']} | "
                           f"{r['loops']} | {r['frameTimeMedianMs']} / {r['frameTimeP99Ms']} | "
                           f"{fmt(r['heapAfterFirstMinuteMb'], 0)} → {fmt(r['heapEndMb'], 0)} MB | "
                           f"{fmt_pct(r['heapGrowthPercent'])} | {v} |")
            out.append("")

        if s["environment"]:
            out.append("## Environment\n")
            out.append("| Side | Variant | Draw backend | Device | Driver | Window | Minecraft | Java |")
            out.append("|---|---|---|---|---|---|---|---|")
            for side, variants in s["environment"].items():
                for variant, env in variants.items():
                    out.append(f"| {side} | {variant} | {env.get('drawBackend')} | {env.get('device')} | "
                               f"{env.get('driver')} | {env.get('windowWidth')}×{env.get('windowHeight')} | "
                               f"{env.get('minecraftVersion')} | {env.get('javaVersion')} |")
            out.append("")
        return "\n".join(out)

    def write(self, s):
        for name, text in (("summary.json", json.dumps(s, indent=2)), ("summary.md", self.markdown(s))):
            tmp = self.dir / (name + ".tmp")
            tmp.write_text(text + "\n", encoding="utf-8")
            tmp.replace(self.dir / name)


def main():
    parser = argparse.ArgumentParser(description="Judge a testenv results directory (see testenv/DESIGN.md).")
    parser.add_argument("results_dir", type=Path)
    parser.add_argument("--update-references", action="store_true",
                        help="copy the current screenshots over the references (accepts them)")
    parser.add_argument("--references", type=Path, default=SCRIPT_DIR / "references",
                        help="reference screenshot directory (default: testenv/references)")
    args = parser.parse_args()

    report = Report(args.results_dir.resolve(), args.references.resolve(), args.update_references)
    try:
        report.analyse()
        summary = report.summary()
    except HarnessError as e:
        print(f"Error: {e}", file=sys.stderr)
        summary = report.summary(error=str(e))
        if not report.dir.is_dir():
            return 2
    report.write(summary)

    print(f"{summary['verdict'].upper()}: {len(summary['failures'])} failure(s), {len(summary['warnings'])} "
          f"warning(s). {report.dir / 'summary.md'}")
    for f in summary["failures"]:
        print(f"  {f['category']}: {f['message']}")
    return summary["exitCode"]


if __name__ == "__main__":
    sys.exit(main())
