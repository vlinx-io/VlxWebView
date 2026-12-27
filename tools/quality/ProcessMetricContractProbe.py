#!/usr/bin/env python3
"""Synthetic sampler race regressions; observe never launches a command."""
import argparse
import hashlib
import importlib.util
import json
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sampler", required=True)
    parser.add_argument("--output", required=True)
    args = parser.parse_args()
    output = Path(args.output)
    output.mkdir(parents=True, exist_ok=False)
    spec = importlib.util.spec_from_file_location("metric_contract_sampler", args.sampler)
    sampler = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(sampler)
    birth = "Sat Oct 10 12:25:23 2026"
    inventory = f"777 1 40 S {birth} /fixture/root\n778 777 20 S {birth} /fixture/child\n999 1 30 S {birth} /unrelated\n"
    after = f"777 S {birth} /fixture/root\n778 S {birth} /fixture/child\n"
    fd = "p777\nf0\nf1\np778\nf0\n"
    threads = "777\n777\n778\n"
    cases = [
        ("complete_batch", after, fd, threads, 0, 0, "MEASURED_MATCHED", False),
        ("actual_Darwin_M_format", after, fd,
         "USER PID TT %CPU STAT PRI STIME UTIME COMMAND\n"
         "fixture 777 ?? 0.0 S 31T 0:00.01 0:00.01 /fixture 777\n"
         "fixture 778 ?? 0.0 S 31T 0:00.01 0:00.01 /fixture 778\n",
         0, 0, "MEASURED_MATCHED", False),
        ("actual_Darwin_M_thread_continuations", after, fd,
         "USER PID TT %CPU STAT PRI STIME UTIME COMMAND\n"
         "fixture 777 ?? 0.0 S 31T 0:00.01 0:00.01 /fixture 777\n"
         "        777    0.0 S 31T 0:00.00 0:00.00          777\n"
         "fixture 778 ?? 0.0 S 31T 0:00.01 0:00.01 /fixture 778\n"
         "        778    1.6 R 12T 0:00.47 0:00.42          778\n"
         "        778    0.0 S 12T 0:00.00 0:00.00          778\n",
         0, 0, "MEASURED_MATCHED", False),
        ("mismatched_continuation_PID", after, fd,
         "fixture 777 ?? 0.0 S 31T 0:00.01 0:00.01 /fixture 777\n"
         "        778    1.6 R 12T 0:00.47 0:00.42          777\n"
         "fixture 778 ?? 0.0 S 31T 0:00.01 0:00.01 /fixture 778\n",
         0, 0, "LIVE_IDENTITY_MATCHED_METRIC_ACQUISITION_FAILED", True),
        ("orphan_continuation", after, fd,
         "USER PID TT %CPU STAT PRI STIME UTIME COMMAND\n"
         "        777    0.0 S 31T 0:00.00 0:00.00          777\n"
         "fixture 778 ?? 0.0 S 31T 0:00.01 0:00.01 /fixture 778\n",
         0, 0, "LIVE_IDENTITY_MATCHED_METRIC_ACQUISITION_FAILED", True),
        ("continuation_wrong_group", after, fd,
         "USER PID TT %CPU STAT PRI STIME UTIME COMMAND\n"
         "fixture 777 ?? 0.0 S 31T 0:00.01 0:00.01 /fixture 777\n"
         "fixture 778 ?? 0.0 S 31T 0:00.01 0:00.01 /fixture 778\n"
         "        777    0.0 S 31T 0:00.00 0:00.00          777\n",
         0, 0, "LIVE_IDENTITY_MATCHED_METRIC_ACQUISITION_FAILED", True),
        ("damaged_seven_columns", after, fd,
         "USER PID TT %CPU STAT PRI STIME UTIME COMMAND\n"
         "fixture 777 ?? 0.0 S 31T 0:00.01 0:00.01 /fixture 777\n"
         "        777    text S 31T 0:00.00 0:00.00          777\n"
         "fixture 778 ?? 0.0 S 31T 0:00.01 0:00.01 /fixture 778\n",
         0, 0, "LIVE_IDENTITY_MATCHED_METRIC_ACQUISITION_FAILED", True),
        ("damaged_header", after, fd,
         "USER PID TT %CPU STAT PRI STIME UTIME EXTRA\n"
         "fixture 777 ?? 0.0 S 31T 0:00.01 0:00.01 /fixture 777\n"
         "fixture 778 ?? 0.0 S 31T 0:00.01 0:00.01 /fixture 778\n",
         0, 0, "LIVE_IDENTITY_MATCHED_METRIC_ACQUISITION_FAILED", True),
        ("repeated_full_group", after, fd,
         "USER PID TT %CPU STAT PRI STIME UTIME COMMAND\n"
         "fixture 777 ?? 0.0 S 31T 0:00.01 0:00.01 /fixture 777\n"
         "fixture 778 ?? 0.0 S 31T 0:00.01 0:00.01 /fixture 778\n"
         "fixture 777 ?? 0.0 S 31T 0:00.01 0:00.01 /fixture 777\n",
         0, 0, "LIVE_IDENTITY_MATCHED_METRIC_ACQUISITION_FAILED", True),
        ("live_metric_failed", after, fd, threads, 1, 0, "LIVE_IDENTITY_MATCHED_METRIC_ACQUISITION_FAILED", True),
        ("absent_during_sample", after.splitlines()[0]+"\n", fd, threads, 0, 0, "ABSENT_DURING_SAMPLE_EXIT_TIME_UNCONFIRMED", True),
        ("zombie_exit_observed", after.replace("778 S", "778 Z"), fd, threads, 0, 0, "EXITED_ZOMBIE_OBSERVED", True),
        ("changed_identity", after.replace("12:25:23", "12:25:24"), fd, threads, 0, 0, "IDENTITY_CHANGED_OR_UNVERIFIED", True),
        ("identity_timeout", "", fd, threads, 0, 124, "IDENTITY_QUERY_FAILED", True),
        ("absent_thread_rows", after, fd, "777\n", 0, 0, "LIVE_IDENTITY_MATCHED_METRIC_ACQUISITION_FAILED", True),
    ]
    checks = []
    for name, end, fds, thread_rows, fd_exit, identity_exit, expected, missing in cases:
        commands = []
        def observe(command, timeout=5):
            commands.append(command)
            if "-axo" in command:
                stdout, exit_code = inventory, 0
            elif command[0] == "lsof":
                stdout, exit_code = fds, fd_exit
            elif "-M" in command:
                stdout, exit_code = thread_rows, 0
            else:
                stdout, exit_code = end, identity_exit
            return {"command": command, "pid": 1000, "exitCode": exit_code, "stdout": stdout, "stderr": ""}
        result = sampler.collect(777, "Darwin", observe)
        child = next(x for x in result["processes"] if x["pid"] == 778)
        passed = (child["metricIdentity"]["classification"] == expected
                  and bool(result["missingMetrics"]) == missing
                  and len(commands) == 4 and {row["pid"] for row in result["processes"]} == {777, 778}
                  and all(line.split()[0] in {"777", "778"}
                          for line in result["metricObservations"][0].get("stdout", "").splitlines())
                  and all("777,778" in c for c in commands[1:])
                  and (not missing or child["fdCount"] is None or child["threadCount"] is None))
        if name == "actual_Darwin_M_thread_continuations":
            passed = passed and {row["pid"]: row["threadCount"] for row in result["processes"]} == {777: 2, 778: 3}
        (output/(name+".json")).write_text(json.dumps(result, indent=2)+"\n")
        checks.append({"case": name, "expected": expected, "actual": child["metricIdentity"]["classification"],
                       "missingMetrics": result["missingMetrics"], "commandCount": len(commands), "passed": passed})
    result = {"scope": "Synthetic subprocess observations only; actual process/JVM/compiler/CEF executions=0",
              "samplerSha256": hashlib.sha256(Path(args.sampler).read_bytes()).hexdigest(),
              "checks": checks, "failures": sum(not c["passed"] for c in checks)}
    (output/'result.json').write_text(json.dumps(result, indent=2)+"\n")
    print(json.dumps(result))
    return int(bool(result["failures"]))


if __name__ == "__main__":
    raise SystemExit(main())
