#!/usr/bin/env python3
"""Interpret saved lifecycle measurements against a preregistered, matching policy."""
import argparse
import datetime as dt
import hashlib
import importlib.util
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
METRICS = ("heapBytes", "mappedBytes", "fd", "threads", "liveOwnedProcesses")
PHASES = ("active-before-gc", "active-after-gc", "closed-before-gc", "closed-after-gc")
RESOURCE = re.compile(r"\bevent=resource phase=(\S+) cycle=(\d+) "
                      r"heapBytes=(-?\d+) mappedBytes=(-?\d+) fd=(-?\d+) threads=(-?\d+) "
                      r"liveOwnedProcesses=(-?\d+) gcCollections=(-?\d+) gcTimeMs=(-?\d+)")


def digest(path):
    with Path(path).open("rb") as stream:
        h = hashlib.file_digest(stream, "sha256")
    return h.hexdigest()


def load(path):
    return json.loads(Path(path).read_text(encoding="utf-8"))


def ranges(rows):
    return {key: {"available": len(values), "missing": len(rows) - len(values),
                  "min": min(values) if values else None, "max": max(values) if values else None,
                  "first": values[0] if values else None, "last": values[-1] if values else None}
            for key in METRICS
            for values in [[row[key] for row in rows if row[key] >= 0]]}


def baseline_evidence_errors(policy, binding):
    """Validate two independent saved runs, including their original measurement bytes."""
    references = policy.get("baselineEvidence")
    if not isinstance(references, list) or not 2 <= len(references) <= 16:
        return ["baseline requires at least two independently completed saved runs"]
    errors, directories = [], set()
    for reference in references:
        try:
            path = Path(reference["analysisPath"]).resolve(strict=True)
            if digest(path) != reference["sha256"]:
                raise ValueError("analysis hash changed")
            recorded = load(path)
            directory = Path(recorded["runResultPath"]).resolve(strict=True).parent
            if directory in directories:
                raise ValueError("the same run was supplied twice")
            directories.add(directory)
            # No policy is used while verifying baseline measurements. This cannot
            # recursively grant a baseline from another policy's claimed PASS.
            actual = analyze(directory)
            if recorded != actual:
                raise ValueError("saved analysis does not match its original measurements")
            if actual["binding"] != binding:
                raise ValueError("source/host/Java/platform/tools/workload differ")
            run = load(actual["runResultPath"])
            config = load(directory / "execution-config.json")
            requested = config.get("durationSeconds")
            elapsed = run.get("summary", {}).get("elapsedSeconds")
            command_seconds = run.get("command", {}).get("durationSeconds")
            if (type(requested) is not int or requested < 900
                    or run.get("durationRequestedSeconds") != requested
                    or type(elapsed) is not int or elapsed < 900
                    or type(command_seconds) not in (int, float) or command_seconds < 900):
                raise ValueError("baseline must request and actually complete at least 900 seconds")
            text = (directory / "lifecycle.log").read_text(encoding="utf-8", errors="replace")
            starts = re.findall(r"event=start .*?durationSeconds=(\d+)\b", text)
            ends = re.findall(r"event=summary status=PASS .*?elapsedSeconds=(\d+)\b", text)
            if starts != [str(requested)] or ends != [str(elapsed)]:
                raise ValueError("baseline duration must match the original start and successful terminal log")
            if actual["failures"] or actual["unverifiedReasons"] != ["no preregistered matching resource policy supplied"]:
                raise ValueError("baseline has failed or missing measurement/cleanup evidence")
        except (OSError, ValueError, TypeError, KeyError) as error:
            errors.append("baseline evidence invalid: " + str(error))
    return errors


def phase_evidence_errors(directory, config, command, snapshots):
    if not config.get("phaseSampling"):
        return []
    phased = command.get("phaseSampling", {})
    pairs = phased.get("completedPairs", [])
    expected = (config["durationSeconds"] - 1) // 30
    if (phased.get("status") != "COMPLETE" or phased.get("errors")
            or phased.get("intervalSeconds") != 30 or phased.get("expectedPairs") != expected
            or len(pairs) != expected or expected < 1):
        return ["bounded active/closed sampling coordination is incomplete"]

    def properties(path):
        if path.is_symlink() or not path.is_file():
            raise ValueError("phase marker is not a regular task file")
        fields = {}
        for line in path.read_text().splitlines():
            key, separator, value = line.partition("=")
            if not separator or key in fields:
                raise ValueError("damaged or duplicated phase field")
            fields[key] = value
        return fields

    try:
        control = properties(directory / "measurement-phases/control.properties")
        if (set(control) != {"nonce", "deadlineUtcMillis", "holdMillis"}
                or not re.fullmatch(r"[0-9a-f]{32}", control["nonce"]) or control["holdMillis"] != "5000"):
            raise ValueError("phase control mismatch")
        phased_paths = []
        for sequence, pair in enumerate(pairs, 1):
            values = pair["samples"]
            if pair["sequence"] != sequence or [v["phase"] for v in values] != ["active-after-gc", "closed-after-gc"]:
                raise ValueError("phase pair sequence/order mismatch")
            active_rows = None
            active_finished = None
            for value in values:
                original_path = Path(value["path"])
                path = original_path.resolve(strict=True)
                if original_path.is_symlink() or path.parent != directory / "resources" or digest(path) != value["sha256"]:
                    raise ValueError("phase sample path/hash mismatch")
                sample = load(path)
                marker = sample["measurementPhase"]
                ready = directory / "measurement-phases" / f"sample-{sequence:06}" / (value["phase"] + ".ready")
                if Path(marker["readyPath"]) != ready or digest(ready) != marker["readySha256"]:
                    raise ValueError("phase marker path/hash mismatch")
                actual_marker = properties(ready)
                required = {"nonce", "sequence", "phase", "cycle", "pid", "hostPids", "terminals", "readyUtc"}
                if (set(actual_marker) != required or any(marker.get(key) != actual_marker[key] for key in required)
                        or marker["nonce"] != control["nonce"] or marker["sequence"] != str(sequence)
                        or marker["pid"] != str(command["pid"]) or marker["phase"] != value["phase"]
                        or int(marker["cycle"]) != pair["cycle"]):
                    raise ValueError("phase sample identity/cycle/marker mismatch")
                ack = properties(ready.with_suffix(".ack"))
                if ack != {key: marker[key] for key in ("nonce", "sequence", "phase")}:
                    raise ValueError("phase acknowledgement mismatch")
                ready_time = dt.datetime.fromisoformat(marker["readyUtc"])
                sample_time = dt.datetime.fromisoformat(sample["utc"])
                finished = dt.datetime.fromisoformat(marker["sampleFinishedUtc"])
                if (not ready_time <= sample_time <= finished or (finished - ready_time).total_seconds() >= 5
                        or finished.timestamp() * 1000 >= int(control["deadlineUtcMillis"])):
                    raise ValueError("phase sampling time/absolute deadline mismatch")
                rows = sample["processTree"]["processes"]
                if value["phase"] == "active-after-gc":
                    hosts = [int(pid) for pid in marker["hostPids"].split(",")]
                    if (len(hosts) < 2 or len(set(hosts)) != len(hosts)
                            or not set(hosts) <= {row["pid"] for row in rows}):
                        raise ValueError("active phase lacks two measured hosts")
                    active_rows, active_finished = rows, finished
                else:
                    if marker["hostPids"] or ready_time < active_finished or any(row["pid"] != command["pid"] for row in rows):
                        raise ValueError("closed phase order/descendants mismatch")
                    terminals = {}
                    for row in marker["terminals"].split(","):
                        pid, birth, alive = row.split("|")
                        if not pid.isdigit() or alive != "false" or int(pid) in terminals:
                            raise ValueError("invalid closed handle witness")
                        birth_time = dt.datetime.fromisoformat(birth).astimezone()
                        terminals[int(pid)] = f"{birth_time:%a %b} {birth_time.day} {birth_time:%H:%M:%S %Y}"
                    if any(row["pid"] != command["pid"] and terminals.get(row["pid"]) != row["started"] for row in active_rows):
                        raise ValueError("active identity lacks matching closed handle witness")
                phased_paths.append(str(path))
        if len(set(phased_paths)) != len(phased_paths) or set(phased_paths) != {v["path"] for v in snapshots}:
            raise ValueError("missing, duplicated or unassociated phase snapshot")
    except (OSError, ValueError, KeyError, TypeError) as error:
        return ["phase coordination evidence invalid: " + str(error)]
    return []


def analyze(directory, policy_path=None):
    directory = Path(directory).resolve(strict=True)
    result_path = directory / "lifecycle-measurements.json"
    if not result_path.is_file():
        result_path = directory / "result.json"
    result = load(result_path)
    config = load(directory / "execution-config.json")
    text = (directory / "lifecycle.log").read_text(encoding="utf-8", errors="replace")
    rows = [{"phase": m[0], "cycle": int(m[1]), **dict(zip(
        (*METRICS, "gcCollections", "gcTimeMs"), map(int, m[2:])))} for m in RESOURCE.findall(text)]
    counts = result.get("summary", {})
    cycles = counts.get("cycles", 0)
    if not cycles:
        summaries = re.findall(r"event=summary status=(\w+).*?cycles=(\d+) operations=(\d+)", text)
        cycles = int(summaries[0][1]) if len(summaries) == 1 else 0
    expected = {(cycle, phase) for cycle in range(cycles) for phase in PHASES}
    observed = [(row["cycle"], row["phase"]) for row in rows]
    coverage = set(observed) == expected and len(observed) == len(expected) and cycles > 0
    warm, steady = config["warmupCycles"], config["steadyCycles"]
    closed = [row for row in rows if row["phase"] == "closed-after-gc"]
    windows = []
    for begin in range(warm, cycles, steady):
        chunk = [row for row in closed if begin <= row["cycle"] < begin + steady]
        windows.append({"firstCycle": begin, "lastCycle": begin + len(chunk) - 1,
                        "count": len(chunk), "metrics": ranges(chunk)})
    missing = [{"cycle": row["cycle"], "phase": row["phase"], "metric": key}
               for row in rows for key in METRICS if row[key] < 0]
    snapshots, external_missing, identity_gaps, rss, rss_gaps = [], [], [], [], []
    for path in sorted((directory / "resources").glob("*.json")):
        sample = load(path)
        tree = sample.get("processTree", {})
        snapshots.append({"path": str(path), "sha256": digest(path), "utc": sample.get("utc")})
        if tree.get("status") != "OBSERVED":
            identity_gaps.append({"path": str(path), "reason": tree.get("reason", "tree unobserved")})
        processes = tree.get("processes", [])
        total = tree.get("totalRssKiB")
        if (not processes or type(total) is not int or total < 0
                or any(type(p.get("rssKiB")) is not int or p["rssKiB"] < 0 for p in processes)
                or total != sum(p["rssKiB"] for p in processes)):
            rss_gaps.append({"path": str(path), "reason": "RSS missing or inconsistent with observed processes"})
        else:
            rss.append(total * 1024)
        for process in processes:
            for key in ("fdCount", "threadCount"):
                if process.get(key) is None:
                    external_missing.append({"path": str(path), "pid": process["pid"], "metric": key})
            if process.get("metricIdentity", {}).get("status") != "MATCHED":
                identity_gaps.append({"path": str(path), "pid": process["pid"],
                                      "identity": process.get("metricIdentity", {"status": "NOT_RECORDED"})})
    binding = {"sourceManifestSha256": digest(directory / "source-manifest.json"),
               "hostManifestSha256": digest(directory / "host-manifest.json"),
               "javaIdentity": result.get("javaIdentity"),
               "platform": result.get("platform"),
               "measurementTools": result.get("measurementTools"),
               "instances": config["instances"], "warmupCycles": warm, "steadyCycles": steady}
    failures = []
    if config.get("lifecycleClassEvidence"):
        binding["compiledClasses"] = result.get("compiledClasses")
        class_spec = importlib.util.spec_from_file_location("vlxwebview_quality_class_identity", Path(__file__).with_name("class_identity.py"))
        class_module = importlib.util.module_from_spec(class_spec)
        class_spec.loader.exec_module(class_module)
        failures.extend(class_module.verify_saved(directory, binding["compiledClasses"]))
        if result.get("compiledClassesChangedDuringRun"):
            failures.append("compiled lifecycle classes changed during the original run")
    command = result.get("command", {})
    if result.get("status") == "FAIL" or command.get("exitCode") != 0 or "event=summary status=FAIL" in text:
        failures.append("original lifecycle command did not pass")
    if (result.get("sourcesChangedDuringRun") or result.get("snapshotChangesDuringRun")
            or result.get("workingTreeChangesDuringRun")):
        failures.append("fixed source inputs changed")
    if result.get("hostChangedDuringRun") or result.get("bundleChangedDuringRun"):
        failures.append("fixed host or bundle changed")
    if result.get("measurementToolsChangedDuringRun"):
        failures.append("fixed measurement tools changed")
    if any(row["liveOwnedProcesses"] > 0 for row in closed):
        failures.append("closed-after-gc observed an owned process still alive")
    gaps = []
    gaps.extend(phase_evidence_errors(directory, config, command, snapshots))
    cleanup = command.get("ownedProcessCleanup", {})
    if (cleanup.get("status") != "OBSERVED_EXITED" or cleanup.get("remainingObserved")
            or cleanup.get("error") or cleanup.get("rootStillAlive") is not False
            or command.get("actualExitCode") != 0):
        gaps.append("observed command identities were not confirmed exited")
    attempts, signal_counts = cleanup.get("signalAttempts"), cleanup.get("signalAttemptCounts")
    if (not isinstance(attempts, list) or not isinstance(signal_counts, dict)
            or set(signal_counts) != {"SIGTERM", "SIGKILL"}
            or any(type(value) is not int or value < 0 for value in signal_counts.values())
            or any(not isinstance(item, dict) or item.get("signal") not in signal_counts for item in attempts)
            or any(signal_counts[name] != sum(item["signal"] == name for item in attempts) for name in signal_counts)):
        gaps.append("actual cleanup signal counts are missing or inconsistent")
    if attempts:
        failures.append("cleanup required a signal after the lifecycle command")
    if not coverage or cycles <= warm + steady:
        gaps.append("complete warmup/steady/stress measurement coverage is missing")
    if missing or external_missing or identity_gaps or not snapshots:
        gaps.append("measurements or matching measured process identities are missing")
    if rss_gaps or not rss:
        gaps.append("observed-tree RSS measurements are missing or inconsistent")
    policy_evidence = None
    if policy_path:
        policy = load(policy_path)
        policy_sha = digest(policy_path)
        policy_evidence = {"path": str(Path(policy_path).resolve()), "sha256": policy_sha,
                           "bindingMatched": policy.get("binding") == binding,
                           "recordedBeforeRun": config.get("resourcePolicySha256") == policy_sha}
        if (not policy_evidence["bindingMatched"] or not policy_evidence["recordedBeforeRun"]
                or not binding["javaIdentity"] or not binding["platform"] or not binding["measurementTools"]):
            gaps.append("policy was not fixed before this run with matching source/host/Java/platform")
        if not policy.get("rationale"):
            gaps.append("policy lacks baseline interpretation")
        gaps.extend(baseline_evidence_errors(policy, binding))
        limits = policy.get("closedAfterGcMaximum", {})
        if set(limits) != set(METRICS) or any(type(value) is not int or value < 0 for value in limits.values()):
            gaps.append("policy requires explicit nonnegative bounds for all closed metrics")
        elif policy_evidence["bindingMatched"] and policy_evidence["recordedBeforeRun"]:
            failures.extend(f"cycle {row['cycle']}: {key}={row[key]} exceeds fixed {limits[key]}"
                            for row in closed for key in METRICS if row[key] > limits[key])
        rss_limit = policy.get("observedTreeRssMaximumBytes")
        if type(rss_limit) is not int or rss_limit < 0:
            gaps.append("policy lacks an explicit observed-tree RSS bound")
        elif policy_evidence["bindingMatched"] and policy_evidence["recordedBeforeRun"] and any(value > rss_limit for value in rss):
            failures.append("observed-tree RSS exceeds its fixed bound")
    else:
        gaps.append("no preregistered matching resource policy supplied")
    return {"status": "FAIL" if failures else "UNVERIFIED" if gaps else "PASS_BOUNDED_RESOURCES",
            "failures": failures, "unverifiedReasons": gaps, "binding": binding, "policy": policy_evidence,
            "runResultPath": str(result_path), "runResultSha256": digest(result_path),
            "lifecycleLogSha256": digest(directory / "lifecycle.log"), "cycles": cycles,
            "jvmRecords": len(rows), "exactPhaseCoverage": coverage, "closedWindows": windows,
            "jvmMissingMetrics": missing, "externalSnapshots": snapshots,
            "externalMissingMetrics": external_missing, "metricIdentityGaps": identity_gaps,
            "rssMeasurementGaps": rss_gaps,
            "observedTreeRssBytes": {"min": min(rss) if rss else None, "max": max(rss) if rss else None},
            "unobservedTree": "UNVERIFIED",
            "boundary": "Saved measurements and preregistered bounds only; no general leak, detached-tree, support-version or 24h completion inference"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run", required=True)
    parser.add_argument("--policy")
    parser.add_argument("--output", required=True)
    args = parser.parse_args()
    output = Path(args.output).resolve()
    if (ROOT / "target").resolve() not in output.parents or output.exists():
        raise ValueError("analysis output must be fresh and below repository target")
    value = analyze(args.run, args.policy)
    output.mkdir(parents=True)
    (output / "result.json").write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({key: value[key] for key in ("status", "cycles", "jvmRecords", "exactPhaseCoverage", "unverifiedReasons")}, ensure_ascii=False))
    return 1 if value["status"] == "FAIL" else 2 if value["status"] == "UNVERIFIED" else 0


if __name__ == "__main__":
    raise SystemExit(main())
