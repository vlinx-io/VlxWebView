#!/usr/bin/env python3
"""Synthetic class-header and evidence guards; never load or execute a class."""
import argparse
import importlib.util
import json
from pathlib import Path


def module(path, name):
    spec = importlib.util.spec_from_file_location(name, path)
    value = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(value)
    return value


def save(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, indent=2) + "\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", required=True)
    args = parser.parse_args()
    root = Path(args.output).resolve()
    root.mkdir(parents=True, exist_ok=False)
    here = Path(__file__).parent
    identity = module(here / "class_identity.py", "class_identity_contract")
    reader = module(here / "resources.py", "class_resource_contract")
    fixture = module(here / "ResourcePolicyContractProbe.py", "saved_fixture_contract")
    header = b"\xca\xfe\xba\xbe\x00\x00\x00\x3d" + b"synthetic-header-only"
    checks = []

    def check(name, passed):
        checks.append({"name": name, "passed": bool(passed)})

    def classes(directory):
        (directory / "build/classes/pkg").mkdir(parents=True)
        (directory / "build/classes/pkg/A.class").write_bytes(header)
        (directory / "build/classes/version.properties").write_text("fixture=true\n")
        value = identity.inventory(directory / "build/classes")
        save(directory / "lifecycle-classes-before.json", value)
        save(directory / "lifecycle-classes-after.json", value)
        return value

    first = root / "independent-output-1"
    second = root / "independent-output-2"
    one, two = classes(first), classes(second)
    check("relative_paths_same_bytes_independent_outputs", one == two and identity.binding(one) == identity.binding(two))
    check("actual_header_major61", one["classCount"] == 1 and one["status"] == "PASS_JAVA17_CLASSES")
    check("whole_classpath_resource_is_bound", "version.properties" in one["files"])
    check("unchanged_before_after_and_current", not identity.verify_saved(first, identity.binding(one)))
    check("different_expected_fingerprint_rejected", bool(identity.verify_saved(first, {**identity.binding(one), "sha256": "0" * 64})))
    (first / "build/classes/pkg/A.class").write_bytes(header + b"changed")
    check("actual_byte_drift_rejected", bool(identity.verify_saved(first, identity.binding(one))))
    save(first / "lifecycle-classes-after.json", identity.inventory(first / "build/classes"))
    check("after_record_drift_rejected", bool(identity.verify_saved(first, identity.binding(one))))
    (second / "build/classes/pkg/A.class").write_bytes(b"\xca\xfe\xba\xbe\x00\x00\x00\x3c")
    check("major60_rejected", identity.inventory(second / "build/classes")["status"] == "FAIL")
    (second / "build/classes/pkg/A.class").write_bytes(b"broken")
    check("damaged_header_rejected", identity.inventory(second / "build/classes")["status"] == "FAIL")
    (second / "build/classes/pkg/A.class").unlink()
    check("zero_classes_rejected", identity.inventory(second / "build/classes")["status"] == "FAIL")
    (second / "build/classes/pkg/A.class").symlink_to(first / "build/classes/pkg/A.class")
    check("class_symlink_rejected", identity.inventory(second / "build/classes")["status"] == "FAIL")
    check("missing_original_evidence_rejected", bool(identity.verify_saved(root / "absent", identity.binding(one))))

    run = fixture.fixture(root, reader, "saved-lifecycle")
    value = classes(run)
    config = json.loads((run / "execution-config.json").read_text())
    config["lifecycleClassEvidence"] = True
    save(run / "execution-config.json", config)
    result = json.loads((run / "result.json").read_text())
    result["compiledClasses"] = identity.binding(value)
    result["compiledClassesChangedDuringRun"] = False
    save(run / "result.json", result)
    complete = reader.analyze(run)
    check("saved_reader_binds_actual_classes", complete["binding"]["compiledClasses"] == result["compiledClasses"]
          and complete["unverifiedReasons"] == ["no preregistered matching resource policy supplied"] and not complete["failures"])
    (run / "build/classes/version.properties").write_text("fixture=changed\n")
    check("saved_reader_rejects_resource_drift", reader.analyze(run)["status"] == "FAIL")
    (run / "build/classes/version.properties").write_text("fixture=true\n")
    (run / "lifecycle-classes-after.json").unlink()
    check("saved_reader_rejects_missing_after_evidence", reader.analyze(run)["status"] == "FAIL")
    status = "PASS_TOOL_CLASS_IDENTITY" if all(c["passed"] for c in checks) else "FAIL"
    report = {"status": status, "checks": checks, "passed": sum(c["passed"] for c in checks),
              "failed": sum(not c["passed"] for c in checks), "productExecution": 0,
              "boundary": "Synthetic headers and metadata only; no valid-bytecode or product claim"}
    save(root / "result.json", report)
    print(json.dumps(report))
    return 0 if status != "FAIL" else 1


if __name__ == "__main__":
    raise SystemExit(main())
