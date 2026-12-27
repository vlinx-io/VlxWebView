#!/usr/bin/env python3
"""Run the two existing semantic suites against an immutable owner handoff."""
import argparse
import json
import logging
import os
import platform
import re
import shutil
import sys
import tempfile
from pathlib import Path

sys.dont_write_bytecode = True
import sandbox
import owned_command
from run import digest, java_paths, save, utc, verify_host_bundle

LOG = logging.getLogger("vlxwebview.quality.semantics")
SUITES = {"CoreSemanticAcceptance": (120, [35, 0]),
          "ProfileRestartAcceptance": (180, [52, 0])}


def fixed_inputs(handoff_path, expected_sha, java_home, suite):
    handoff_path = sandbox.repository_path(handoff_path)
    if digest(handoff_path) != expected_sha:
        raise ValueError("semantic handoff changed")
    handoff = json.loads(handoff_path.read_text())
    records = [row for row in handoff["suiteRecords"] if row["suite"] == suite]
    if len(records) != 1:
        raise ValueError("semantic suite must have exactly one owner record")
    record = records[0]
    if (record["timeoutSeconds"], record["requiredAllPassCounts"]) != SUITES[suite]:
        raise ValueError("existing suite limits or all-pass counts changed")
    source_manifest = sandbox.repository_path(handoff["sourceManifest"])
    class_manifest = sandbox.repository_path(handoff["classesManifest"])
    host_manifest = sandbox.repository_path(handoff["hostManifest"])
    for path, expected in ((source_manifest, handoff["sourceManifestSha256"]),
                           (class_manifest, handoff["classesManifestSha256"]),
                           (host_manifest, handoff["hostManifestSha256"]),
                           (sandbox.repository_path(record["source"]), record["sourceSha256"]),
                           (sandbox.repository_path(handoff["storageProbe"]), handoff["storageProbeSha256"])):
        if digest(path) != expected:
            raise ValueError("semantic owner input changed: " + str(path))
    source = json.loads(source_manifest.read_text())
    if (source["commit"] != handoff["commit"] or source.get("gitObjectsMatch") is not True
            or source.get("sourceUnchanged") is not True):
        raise ValueError("semantic source must match the recorded Git object build")
    root = sandbox.repository_path(source["snapshot"])
    sources = {name: digest(sandbox.repository_path(root / name)) for name in source["sourceHashes"]}
    if sources != source["sourceHashes"]:
        raise ValueError("semantic source snapshot changed")
    classes = json.loads(class_manifest.read_text())
    if classes["commit"] != handoff["commit"] or classes["major"] != 61:
        raise ValueError("semantic classes must identify the matching Java17 build")
    core_dir = sandbox.repository_path(classes["classDirectory"])
    test_dir = sandbox.repository_path(classes["testClassDirectory"])
    core = sandbox.class_inventory(core_dir)
    tests = sandbox.class_inventory(test_dir)
    if not core or not tests or core != classes["classHashes"] or tests != classes["testClassHashes"]:
        raise ValueError("whole semantic class directories changed")
    entry = record["mainClass"].replace(".", "/") + ".class"
    if tests.get(entry) != record["classSha256"] or sandbox.repository_path(record["classDirectory"]) != test_dir:
        raise ValueError("existing suite class does not match the handoff")
    host = json.loads(host_manifest.read_text())
    if host["targetOS"] != platform.system():
        raise ValueError("semantic host must match this actual operating system")
    if host["coreCommit"] != handoff["commit"] or host["nativeSourceCommit"] != handoff["commit"]:
        raise ValueError("semantic core and ON host must match the same source commit")
    sandbox.repository_path(host["host"])
    bundle = verify_host_bundle(host)
    java, _ = java_paths(java_home)
    if java.resolve() != (Path(handoff["javaHome"]) / "bin/java").resolve() or digest(java) != handoff["javaBinarySha256"]:
        raise ValueError("semantic Java binary differs from the fixed owner binary")
    argv = record["argvObserved"]
    class_path = str(core_dir) + os.pathsep + str(test_dir)
    if (argv[:4] != ["nice", "-n", "19", str(java)] or argv[-1] != record["mainClass"]
            or argv[argv.index("-cp") + 1] != class_path
            or "-Dvlxwebview.host=" + host["host"] not in argv):
        raise ValueError("semantic argv does not bind the recorded Java/classes/host")
    return handoff, record, {"commit": handoff["commit"], "handoffSha256": digest(handoff_path),
        "sourceHashes": sources, "coreClasses": core, "testClasses": tests,
        "hostSha256": host["sha256"], "onBundle": bundle, "javaBinarySha256": digest(java)}


def execute(args, output, record):
    lease = json.loads(Path(args.lease_file).read_text())["resources"]["global-acceptance"]
    if lease.get("owner") != "E" or lease.get("state") not in ("granted", "running") or lease.get("grantMessage") != args.grant:
        raise ValueError("a matching explicit F semantic/CI grant is required")
    permitted = Path(lease["output"]).resolve() if lease.get("output") else None
    if permitted is None or (output != permitted and permitted not in output.parents):
        raise ValueError("semantic output lies outside the granted location")
    evidence, environment = owned_command.suite_evidence(output, sandbox.ARTIFACT_ROOT, args.java_home)
    java, _ = java_paths(args.java_home)
    owned_command.version_command(evidence, ["nice", "-n", "19", str(java), "-version"], environment)
    home = Path(tempfile.mkdtemp(prefix="vlxEsem-", dir="/tmp")).resolve()
    (home / "tmp").mkdir()
    argv = list(record["argvObserved"])
    for key, value in (("user.home", str(home)), ("java.io.tmpdir", str(home / "tmp"))):
        indices = [index for index, argument in enumerate(argv) if argument.startswith("-D" + key + "=")]
        if len(indices) != 1:
            shutil.rmtree(home)
            raise ValueError("owner argv must define each synthetic-home property once")
        argv[indices[0]] = "-D" + key + "=" + value
    argv.insert(4, "-Dfile.encoding=UTF-8")
    command = owned_command.suite_command(evidence, "semantic", argv, record["timeoutSeconds"], environment)
    command.update(home=str(home), artifactRoot=str(sandbox.ARTIFACT_ROOT),
                   grantMessage=args.grant, outputEncoding="UTF-8")
    owned_command.finish_home(command, home)
    save(output / "semantic-command.json", command)
    return command


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--handoff", required=True)
    parser.add_argument("--handoff-sha256", required=True)
    parser.add_argument("--suite", choices=SUITES, required=True)
    parser.add_argument("--artifact-root", required=True)
    parser.add_argument("--java-home", required=True)
    parser.add_argument("--output", required=True)
    parser.add_argument("--lease-file")
    parser.add_argument("--grant")
    parser.add_argument("--prepare-only", action="store_true")
    args = parser.parse_args()
    sandbox.ARTIFACT_ROOT = Path(args.artifact_root).resolve(strict=True)
    target = (sandbox.ARTIFACT_ROOT / "target").resolve(strict=True)
    output = Path(args.output).resolve()
    if (sandbox.ARTIFACT_ROOT == Path(sandbox.ARTIFACT_ROOT.anchor)
            or sandbox.ARTIFACT_ROOT not in target.parents or target not in output.parents or output.exists()):
        raise ValueError("semantic output requires a fresh directory below the bounded artifact target")
    output.mkdir(parents=True)
    handoff, record, before = fixed_inputs(args.handoff, args.handoff_sha256, args.java_home, args.suite)
    save(output / "inputs-before.json", before)
    if args.prepare_only:
        save(output / "result.json", {"status": "PREPARED_ONLY", "suite": args.suite, "executedSuites": 0,
             "expectedCounts": SUITES[args.suite][1], "ownerObservedCounts": record["actualCounts"],
             "compilerOrHostStarted": False, "artifactRoot": str(sandbox.ARTIFACT_ROOT)})
        return 0
    if not args.lease_file or not args.grant:
        raise ValueError("semantic execution requires a fresh explicit grant")
    command = execute(args, output, record)
    _, _, after = fixed_inputs(args.handoff, args.handoff_sha256, args.java_home, args.suite)
    save(output / "inputs-after.json", after)
    summaries = re.findall(r"^RESULT passed=(\d+) failed=(\d+)\b", Path(command["log"]).read_text(encoding="utf-8", errors="replace"), re.M)
    counts = list(map(int, summaries[0])) if len(summaries) == 1 else None
    verified = (command["exitCode"] == 0 and counts == SUITES[args.suite][1] and before == after
                and not command.get("remainingObservedIdentities") and command.get("syntheticHomeCleaned")
                and not command["monitorErrors"] and not command["cleanupSignals"])
    save(output / "result.json", {"status": "PASS_SEMANTICS" if verified else "FAIL", "suite": args.suite,
         "counts": counts, "expectedCounts": SUITES[args.suite][1], "executedSuites": 1,
         "inputsUnchanged": before == after, "command": command,
         "resourceVerdict": "UNVERIFIED for unobserved transient descendants; no leak conclusion",
         "boundary": "existing fixed-source suite only; no supported upgrade, full storage/OS identity, real UI or 24h conclusion"})
    return 0 if verified else 1


if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO, format="%(asctime)s [%(levelname)-5s] [system] %(message)s", datefmt="%Y-%m-%d %H:%M:%S")
    try:
        sys.exit(main())
    except Exception:
        LOG.exception("event=semantic-wrapper status=UNVERIFIED")
        sys.exit(2)
