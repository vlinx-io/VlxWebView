#!/usr/bin/env python3
"""Quality-reader regressions using synthetic saved metadata; no product execution."""
import argparse
import importlib.util
import json
from pathlib import Path


def save(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, indent=2) + "\n", encoding="utf-8")


def fixture(root, reader, name):
    directory = root / name
    directory.mkdir()
    save(directory / "source-manifest.json", {"fixtureSource": "quality reader only"})
    save(directory / "host-manifest.json", {"fixtureHost": "no executable"})
    save(directory / "execution-config.json", {"warmupCycles": 1, "steadyCycles": 1, "instances": 2,
                                               "durationSeconds": 900})
    save(directory / "result.json", {
        "status": "SCENARIOS_PASS", "summary": {"status": "PASS", "cycles": 4, "elapsedSeconds": 900},
        "durationRequestedSeconds": 900,
        "javaIdentity": {"binarySha256": "0" * 64, "version": "fixture17"},
        "platform": "synthetic-reader-contract", "measurementTools": {"resources.py": reader.digest(reader.__file__)},
        "command": {"exitCode": 0, "actualExitCode": 0, "durationSeconds": 900, "ownedProcessCleanup": {
            "status": "OBSERVED_EXITED", "remainingObserved": [], "rootStillAlive": False,
            "error": None, "signalAttempts": [], "signalAttemptCounts": {"SIGTERM": 0, "SIGKILL": 0}}}})
    lines = [f"event=resource phase={phase} cycle={cycle} heapBytes=10 mappedBytes=10 fd=1 threads=1 "
             "liveOwnedProcesses=0 gcCollections=1 gcTimeMs=1" for cycle in range(4) for phase in reader.PHASES]
    (directory / "lifecycle.log").write_text(
        "event=start startedUtc=fixture durationSeconds=900\n" + "\n".join(lines)
        + "\nevent=summary status=PASS startedUtc=fixture elapsedSeconds=900 cycles=4 operations=4\n",
        encoding="utf-8")
    save(directory / "resources/000000.json", {"utc": "2026-10-10T00:00:00Z", "processTree": {
        "status": "OBSERVED", "totalRssKiB": 1, "processes": [{"pid": 777, "rssKiB": 1,
        "fdCount": 1, "threadCount": 1, "metricIdentity": {"status": "MATCHED"}}]}})
    return directory


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--reader", required=True)
    parser.add_argument("--output", required=True)
    args = parser.parse_args()
    root = Path(args.output).resolve()
    root.mkdir(parents=True, exist_ok=False)
    spec = importlib.util.spec_from_file_location("resource_reader_contract", args.reader)
    reader = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(reader)
    baseline_refs = []
    for name in ("baseline1", "baseline2"):
        directory = fixture(root, reader, name)
        analysis_path = root / (name + "-analysis.json")
        save(analysis_path, reader.analyze(directory))
        baseline_refs.append({"analysisPath": str(analysis_path), "sha256": reader.digest(analysis_path)})
    checks = []
    cases = [
        ("matching_complete_metadata", "PASS_BOUNDED_RESOURCES", None),
        ("missing_rss", "UNVERIFIED", "RSS"),
        ("unknown_cleanup_signals", "UNVERIFIED", "signal"),
        ("cleanup_error", "UNVERIFIED", "exited"),
        ("missing_baseline_file", "UNVERIFIED", "baseline"),
        ("one_baseline", "UNVERIFIED", "baseline"),
        ("duplicate_baseline", "UNVERIFIED", "baseline"),
        ("baseline_hash_mismatch", "UNVERIFIED", "baseline"),
        ("baseline_input_mismatch", "UNVERIFIED", "baseline"),
        ("short_diagnostic_not_baseline", "UNVERIFIED", "900 seconds"),
        ("baseline_elapsed_too_short", "UNVERIFIED", "900 seconds"),
        ("baseline_command_too_short", "UNVERIFIED", "900 seconds"),
        ("baseline_original_duration_mismatch", "UNVERIFIED", "terminal log"),
        ("rss_exceeds_fixed_bound", "FAIL", None),
        ("closed_owned_still_alive", "FAIL", None),
    ]
    for name, expected, reason in cases:
        directory = fixture(root, reader, name)
        policy = {"binding": reader.analyze(directory)["binding"], "baselineEvidence": baseline_refs,
                  "rationale": "Synthetic metadata for tool regression only; not a resource baseline.",
                  "closedAfterGcMaximum": {key: 100 for key in reader.METRICS}, "observedTreeRssMaximumBytes": 2048}
        if name == "missing_rss":
            snapshot = reader.load(directory / "resources/000000.json")
            snapshot["processTree"].pop("totalRssKiB")
            snapshot["processTree"]["processes"][0].pop("rssKiB")
            save(directory / "resources/000000.json", snapshot)
        elif name in ("unknown_cleanup_signals", "cleanup_error"):
            result = reader.load(directory / "result.json")
            cleanup = result["command"]["ownedProcessCleanup"]
            if name == "unknown_cleanup_signals":
                cleanup["signalAttempts"] = cleanup["signalAttemptCounts"] = None
            else:
                cleanup["error"] = "synthetic identity observation error"
            save(directory / "result.json", result)
        elif name == "missing_baseline_file":
            policy["baselineEvidence"] = [{"analysisPath": str(root / "absent.json"), "sha256": "0" * 64}, baseline_refs[1]]
        elif name == "one_baseline":
            policy["baselineEvidence"] = baseline_refs[:1]
        elif name == "duplicate_baseline":
            policy["baselineEvidence"] = [baseline_refs[0], baseline_refs[0]]
        elif name == "baseline_hash_mismatch":
            policy["baselineEvidence"] = [{**baseline_refs[0], "sha256": "0" * 64}, baseline_refs[1]]
        elif name == "baseline_input_mismatch":
            policy["binding"]["javaIdentity"] = {"version": "different-fixture", "binarySha256": "1" * 64}
            result = reader.load(directory / "result.json")
            result["javaIdentity"] = policy["binding"]["javaIdentity"]
            save(directory / "result.json", result)
        elif name in ("short_diagnostic_not_baseline", "baseline_elapsed_too_short",
                      "baseline_command_too_short", "baseline_original_duration_mismatch"):
            baseline = fixture(root, reader, name + "-baseline")
            result = reader.load(baseline / "result.json")
            if name == "short_diagnostic_not_baseline":
                config = reader.load(baseline / "execution-config.json")
                config["durationSeconds"] = result["durationRequestedSeconds"] = 120
                save(baseline / "execution-config.json", config)
                result["summary"]["elapsedSeconds"] = result["command"]["durationSeconds"] = 120
            elif name == "baseline_elapsed_too_short":
                result["summary"]["elapsedSeconds"] = 120
            elif name == "baseline_command_too_short":
                result["command"]["durationSeconds"] = 120
            else:
                log = baseline / "lifecycle.log"
                log.write_text(log.read_text().replace("elapsedSeconds=900", "elapsedSeconds=120"))
            save(baseline / "result.json", result)
            analysis_path = baseline / "saved-analysis.json"
            save(analysis_path, reader.analyze(baseline))
            policy["baselineEvidence"] = [{"analysisPath": str(analysis_path),
                                           "sha256": reader.digest(analysis_path)}, baseline_refs[1]]
        elif name == "rss_exceeds_fixed_bound":
            policy["observedTreeRssMaximumBytes"] = 1
        elif name == "closed_owned_still_alive":
            log = directory / "lifecycle.log"
            log.write_text(log.read_text().replace("liveOwnedProcesses=0", "liveOwnedProcesses=1"))
        policy_path = directory / "policy.json"
        save(policy_path, policy)
        config = reader.load(directory / "execution-config.json")
        config["resourcePolicySha256"] = reader.digest(policy_path)
        save(directory / "execution-config.json", config)
        analysis = reader.analyze(directory, policy_path)
        save(directory / "actual-analysis.json", analysis)
        passed = analysis["status"] == expected and (not reason or any(reason in item for item in analysis["unverifiedReasons"]))
        checks.append({"case": name, "expected": expected, "actual": analysis["status"], "passed": passed,
                       "failures": analysis["failures"], "unverifiedReasons": analysis["unverifiedReasons"]})
    result = {"scope": "Synthetic metadata reader regressions only; product/compiler/JVM/CEF/SSH executions=0",
              "readerPath": str(Path(args.reader).resolve()), "readerSha256": reader.digest(args.reader),
              "checks": checks, "failures": sum(not item["passed"] for item in checks)}
    save(root / "contract-result.json", result)
    print(json.dumps(result, ensure_ascii=False))
    return 1 if result["failures"] else 0


if __name__ == "__main__":
    raise SystemExit(main())
