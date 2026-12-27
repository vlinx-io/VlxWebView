#!/usr/bin/env python3
"""Check the runner's child environment contract with Popen mocked; starts no process."""
import argparse
import importlib.util
import json
from pathlib import Path
from unittest.mock import patch


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--runner", required=True)
    parser.add_argument("--output", required=True)
    args = parser.parse_args()
    root = Path(args.output).resolve()
    root.mkdir(parents=True, exist_ok=False)
    spec = importlib.util.spec_from_file_location("quality_environment_contract", args.runner)
    runner = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(runner)
    captured, checks = [], []

    class FakeProcess:
        pid = 12345

    def fake_popen(argv, **kwargs):
        captured.append(kwargs["env"])
        return FakeProcess()

    def fake_wait(self, process, scope, clock, timeout, interval, record):
        record.update(exitCode=0, status="EXECUTED")

    def fake_cleanup(self, process, scope, record):
        record.update(actualExitCode=0, ownedProcessCleanup={"status": "SYNTHETIC_NO_PROCESS"})

    environment = {name: "synthetic-" + name for name in runner.CHILD_ENVIRONMENT_NAMES}
    environment["SYNTHETIC_UNEXPECTED"] = "synthetic-only-not-a-real-secret"
    with patch.dict(runner.os.environ, environment, clear=True), \
            patch.object(runner.subprocess, "Popen", side_effect=fake_popen), \
            patch.object(runner, "ProcessScope", return_value=object()), \
            patch.object(runner, "snapshot", return_value={"scope": "synthetic"}), \
            patch.object(runner.Evidence, "_posix_wait", fake_wait), \
            patch.object(runner.Evidence, "_posix_cleanup", fake_cleanup):
        evidence = runner.Evidence.__new__(runner.Evidence)
        evidence.output, evidence.commands = root, []
        record = evidence.command("implicit-environment", ["SYNTHETIC_NOT_EXECUTED"])
        expected = {**{name: environment[name] for name in runner.CHILD_ENVIRONMENT_NAMES}, "PYTHONDONTWRITEBYTECODE": "1"}
        checks.append({"name": "implicit_environment", "passed": captured[-1] == expected,
                       "environmentKeys": sorted(captured[-1]), "recordKeys": record["environmentKeys"]})
        supplied = {"HOME": "synthetic-explicit-environment"}
        evidence.command("explicit-environment", ["SYNTHETIC_NOT_EXECUTED"], env=supplied)
        checks.append({"name": "explicit_environment_preserved", "passed": captured[-1] is supplied})
        del runner.os.environ["JAVA_HOME"]
        calls_before = len(captured)
        try:
            evidence.command("missing-environment", ["SYNTHETIC_NOT_EXECUTED"])
        except ValueError as error:
            checks.append({"name": "missing_required_key_stops_before_launch",
                           "passed": len(captured) == calls_before and "JAVA_HOME" in str(error)})
        else:
            checks.append({"name": "missing_required_key_stops_before_launch", "passed": False})
    result = {"scope": "Tool contract only; Popen mocked, no real child/JVM/CEF/compiler/SSH execution",
              "runnerPath": str(Path(args.runner).resolve()), "runnerSha256": runner.digest(args.runner),
              "checks": checks, "failures": sum(not check["passed"] for check in checks)}
    (root / "contract-result.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(result))
    return 1 if result["failures"] else 0


if __name__ == "__main__":
    raise SystemExit(main())
