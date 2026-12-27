#!/usr/bin/env python3
"""Exercise the CI class metadata gate without compiling or loading classes."""
import argparse
import ast
import hashlib
import json
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--runner", required=True)
    parser.add_argument("--class-file", required=True)
    parser.add_argument("--output", required=True)
    args = parser.parse_args()
    runner = Path(args.runner).resolve()
    source = Path(args.class_file).resolve()
    output = Path(args.output).resolve()
    if output.exists():
        raise ValueError("contract output must be fresh")
    data = source.read_bytes()
    if data[:4] != b"\xca\xfe\xba\xbe" or int.from_bytes(data[6:8], "big") != 61:
        raise ValueError("fixture must originate from an actual major61 class")
    nodes = [node for node in ast.parse(runner.read_text()).body
             if isinstance(node, ast.FunctionDef) and node.name == "ci_class_evidence"]
    if len(nodes) != 1:
        raise ValueError("expected one existing CI class gate")
    namespace = {"Path": Path, "hashlib": hashlib}
    exec(compile(ast.Module(body=nodes, type_ignores=[]), str(runner), "exec"), namespace)
    gate = namespace["ci_class_evidence"]
    modules = ("vlx-webview-core", "vlx-webview-swing", "vlx-webview-javafx",
               "vlx-webview-swt", "vlx-webview-compose")
    cases = (
        ("five-major61", "PASS_JAVA17_CLASSES"),
        ("wrong-major65", "FAIL"),
        ("missing-module", "UNVERIFIED"),
    )
    output.mkdir(parents=True)
    results = []
    for name, expected in cases:
        java = output / name / "java"
        for index, module in enumerate(modules):
            if name == "missing-module" and index == 4:
                continue
            path = java / module / "target/classes/Fixture.class"
            path.parent.mkdir(parents=True)
            fixture = data
            if name == "wrong-major65" and index == 4:
                fixture = data[:6] + (65).to_bytes(2, "big") + data[8:]
            path.write_bytes(fixture)
        actual = gate(java)
        passed = actual["status"] == expected
        results.append({"name": name, "expected": expected, "passed": passed, "actual": actual})
        print(f"{'PASS' if passed else 'FAIL'} {name}: {actual['status']}")
    result = {
        "checks": len(results), "failures": sum(not item["passed"] for item in results),
        "cases": results,
        "runner": {"path": str(runner), "sha256": hashlib.sha256(runner.read_bytes()).hexdigest()},
        "actualClassFixture": {"path": str(source), "sha256": hashlib.sha256(data).hexdigest(), "bytes": len(data)},
        "scope": "Synthetic five-module metadata layout with one actual class copied into each module; no JVM, compilation, product or actual five-module build execution",
    }
    (output / "result.json").write_text(json.dumps(result, indent=2) + "\n")
    return 1 if result["failures"] else 0


if __name__ == "__main__":
    raise SystemExit(main())
