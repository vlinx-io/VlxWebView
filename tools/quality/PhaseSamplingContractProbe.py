"""Synthetic file/clock coordination regressions; no process or CEF queries."""
import argparse
import datetime as dt
import importlib.util
import json
from pathlib import Path


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--coordinator", required=True)
    parser.add_argument("--output", required=True)
    parser.add_argument("--reader")
    args = parser.parse_args()
    output = Path(args.output)
    output.mkdir(parents=True, exist_ok=False)
    spec = importlib.util.spec_from_file_location("phase_contract", args.coordinator)
    phase = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(phase)
    checks = []
    original_clock = phase.time.monotonic
    try:
        for name in ("two_complete_pairs", "stale_nonce", "wrong_pid", "wrong_cycle", "marker_deadline",
                     "sample_deadline_raw_retained", "pending_at_exit", "terminal_birth_mismatch",
                     "live_fd_failure", "identity_change", "terminal_unknown", "query_cleanup_unknown"):
            clock = [100.0]
            phase.time.monotonic = lambda: clock[0]
            directory = output / name
            directory.mkdir()
            sampler = phase.PhaseSampler(directory, 90)
            sampler.begin(100, 270)
            calls = []
            def save(path, value):
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(json.dumps(value) + "\n")
            def snapshot(pid, deadline=None):
                calls.append(pid)
                ids = [777, 778, 779] if sampler.pending["phase"] == "active-after-gc" else [777]
                rows = [{"pid": p, "started": "Sat Oct 10 13:00:00 2026", "rssKiB": 10, "fdCount": 7,
                         "threadCount": 32, "metricIdentity": {"status": "MATCHED"}} for p in ids]
                if name == "live_fd_failure": rows[0]["fdCount"] = None
                if name == "identity_change": rows[1]["metricIdentity"]["status"] = "CHANGED"
                if name == "sample_deadline_raw_retained":
                    clock[0] = deadline + 0.01
                tree = {"status": "OBSERVED", "processes": rows}
                if name == "query_cleanup_unknown": tree["queryRemainingObserved"] = [{"pid": 999}]
                return {"utc": dt.datetime.now(dt.timezone.utc).isoformat(), "processTree": tree}
            def ready(which, cycle=22):
                pending = sampler.pending
                marker = {"nonce": sampler.nonce, "sequence": pending["sequence"], "phase": which,
                    "cycle": cycle, "pid": 777, "hostPids": "778,779" if which == "active-after-gc" else "",
                    "terminals": "" if which == "active-after-gc" else
                        "778|2026-10-10T05:00:00Z|false,779|2026-10-10T05:00:00Z|false",
                    "readyUtc": dt.datetime.now(dt.timezone.utc).isoformat()}
                if name == "stale_nonce": marker["nonce"] = "0" * 32
                if name == "wrong_pid": marker["pid"] = 999
                if name == "wrong_cycle" and which == "closed-after-gc": marker["cycle"] = 23
                if name == "terminal_birth_mismatch" and which == "closed-after-gc":
                    marker["terminals"] = marker["terminals"].replace("05:00:00", "05:00:01")
                if name == "terminal_unknown" and which == "closed-after-gc":
                    marker["terminals"] = marker["terminals"].replace("2026-10-10T05:00:00Z", "UNOBSERVED")
                phase.write_properties(pending["directory"] / (which + ".ready"), marker)
            clock[0] = 130
            sampler.tick(777, snapshot, save)
            if name == "marker_deadline":
                clock[0] = 160.01
                sampler.tick(777, snapshot, save)
            elif name != "pending_at_exit":
                ready("active-after-gc")
                sampler.tick(777, snapshot, save)
                if not sampler.errors:
                    ready("closed-after-gc")
                    sampler.tick(777, snapshot, save)
                if name == "two_complete_pairs":
                    clock[0] = 160
                    sampler.tick(777, snapshot, save)
                    ready("active-after-gc", 30)
                    sampler.tick(777, snapshot, save)
                    ready("closed-after-gc", 30)
                    sampler.tick(777, snapshot, save)
            result = sampler.finish()
            passed = result["status"] == ("COMPLETE" if name == "two_complete_pairs" else "UNVERIFIED")
            if name == "two_complete_pairs":
                passed = passed and len(calls) == 4 and len(result["completedPairs"]) == 2
            if name in ("stale_nonce", "wrong_pid", "marker_deadline", "pending_at_exit"):
                passed = passed and not calls
            if name == "sample_deadline_raw_retained":
                passed = passed and (directory / "resources/000000.json").is_file()
            if name in ("live_fd_failure", "identity_change", "query_cleanup_unknown"):
                passed = passed and (directory / "resources/000000.json").is_file() and not (
                    directory / "measurement-phases/sample-000001/active-after-gc.ack").exists()
            save(directory / "result.json", result)
            checks.append({"case": name, "passed": passed, "actual": result["status"], "fakeQueries": len(calls)})
            if name == "two_complete_pairs" and args.reader:
                reader_spec = importlib.util.spec_from_file_location("phase_reader_contract", args.reader)
                reader = importlib.util.module_from_spec(reader_spec)
                reader_spec.loader.exec_module(reader)
                directory = directory.resolve()
                snapshots = [{"path": str(path.resolve())} for path in sorted((directory / "resources").glob("*.json"))]
                command = {"pid": 777, "phaseSampling": result}
                actual = reader.phase_evidence_errors(directory, {"phaseSampling": True, "durationSeconds": 90}, command, snapshots)
                checks.append({"case": "reader_complete_pairs", "passed": not actual, "actual": actual})
                for corruption in ("ack_nonce", "ready_cycle", "control_nonce", "late_sample", "alive_terminal", "orphan_sample", "root_changed"):
                    import copy
                    altered_command, altered_snapshots = copy.deepcopy(command), copy.deepcopy(snapshots)
                    sample_path = Path(result["completedPairs"][0]["samples"][0]["path"])
                    closed_path = Path(result["completedPairs"][0]["samples"][1]["path"])
                    ack_path = directory / "measurement-phases/sample-000001/active-after-gc.ack"
                    ready_path = directory / "measurement-phases/sample-000001/active-after-gc.ready"
                    control_path = directory / "measurement-phases/control.properties"
                    restored = {path: path.read_bytes() for path in (sample_path, closed_path, ack_path, ready_path, control_path)}
                    if corruption == "ack_nonce": ack_path.write_text(ack_path.read_text().replace(sampler.nonce, "0" * 32))
                    if corruption == "ready_cycle": ready_path.write_text(ready_path.read_text().replace("cycle=22", "cycle=23"))
                    if corruption == "control_nonce": control_path.write_text(control_path.read_text().replace(sampler.nonce, "0" * 32))
                    if corruption in ("late_sample", "alive_terminal"):
                        path = sample_path if corruption == "late_sample" else closed_path
                        value = json.loads(path.read_text())
                        if corruption == "late_sample": value["measurementPhase"]["sampleFinishedUtc"] = "2030-01-01T00:00:00Z"
                        else: value["measurementPhase"]["terminals"] = value["measurementPhase"]["terminals"].replace("|false", "|true")
                        save(path, value)
                        index = 0 if corruption == "late_sample" else 1
                        altered_command["phaseSampling"]["completedPairs"][0]["samples"][index]["sha256"] = reader.digest(path)
                    if corruption == "orphan_sample": altered_snapshots.append({"path": str(directory / "resources/orphan.json")})
                    if corruption == "root_changed": altered_command["pid"] = 999
                    actual = reader.phase_evidence_errors(directory, {"phaseSampling": True, "durationSeconds": 90}, altered_command, altered_snapshots)
                    checks.append({"case": "reader_reject_" + corruption, "passed": bool(actual), "actual": actual})
                    for path, content in restored.items(): path.write_bytes(content)
    finally:
        phase.time.monotonic = original_clock
    result = {"scope": "Synthetic task files and clock; actual process/JVM/CEF queries=0", "checks": checks,
              "failures": sum(not x["passed"] for x in checks)}
    (output / "result.json").write_text(json.dumps(result, indent=2) + "\n")
    print(json.dumps(result))
    return int(bool(result["failures"]))


if __name__ == "__main__":
    raise SystemExit(main())
