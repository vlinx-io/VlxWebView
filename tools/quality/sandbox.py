#!/usr/bin/env python3
"""Wrap the existing SandboxAcceptance scenarios with fixed inputs and owned cleanup."""
import argparse
import json
import logging
import os
import platform
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

sys.dont_write_bytecode = True
import owned_command
from run import ROOT, bundle_inventory, digest, java_paths, save, utc, verify_host_bundle

LOG = logging.getLogger("vlxwebview.quality.sandbox")
ARTIFACT_ROOT = (ROOT / "target").resolve().parent


def repository_path(value):
    path = Path(value).resolve(strict=True)
    if ARTIFACT_ROOT not in path.parents:
        raise ValueError("fixture inputs must be inside the fixed repository or its target snapshots")
    return path


def class_inventory(directory):
    return {str(path.relative_to(directory)): digest(repository_path(path))
            for path in sorted(directory.rglob("*")) if path.is_file()}


def inputs(fixture):
    manifest_path = repository_path(fixture["coreSourceManifest"])
    if digest(manifest_path) != fixture["coreSourceManifestSha256"]:
        raise ValueError("core source manifest changed")
    core = json.loads(manifest_path.read_text())
    if core.get("commit") != fixture["coreCommit"] or core.get("gitObjectsMatch") is not True:
        raise ValueError("core source manifest must identify the actual Git object build")
    if core.get("sourceUnchanged") is not True:
        raise ValueError("core compilation did not establish unchanged source inputs")
    source_root = repository_path(core["snapshot"])
    source_hashes = {name: digest(repository_path(source_root / name)) for name in core["sourceHashes"]}
    if source_hashes != core["sourceHashes"]:
        raise ValueError("compiled core source inputs changed")
    classes = repository_path(fixture["classDirectory"])
    actual_classes = class_inventory(classes)
    if not actual_classes or actual_classes != fixture["classHashes"]:
        raise ValueError("whole class directory does not match the fixture")
    if "io/vlinx/webview/demo/SandboxAcceptance.class" not in actual_classes:
        raise ValueError("existing production SandboxAcceptance entry is missing")
    on_path = repository_path(fixture["onHostManifest"])
    if digest(on_path) != fixture["onHostManifestSha256"]:
        raise ValueError("ON host manifest changed")
    on = json.loads(on_path.read_text())
    repository_path(on["host"])
    on_inventory = verify_host_bundle(on)
    off = fixture["off"]
    off_root, off_host = repository_path(off["bundleRoot"]), repository_path(off["host"])
    if off_root not in off_host.parents or digest(off_host) != off["hostSha256"]:
        raise ValueError("OFF host does not match its fixed bundle")
    off_inventory = bundle_inventory(off_root)
    if not off_inventory or off_inventory != off["bundleInventory"]:
        raise ValueError("whole OFF bundle changed")
    off_build_path = repository_path(off["buildEvidence"])
    if digest(off_build_path) != off["buildEvidenceSha256"]:
        raise ValueError("OFF build evidence changed")
    off_build = json.loads(off_build_path.read_text())
    if off_build.get("exitCode") != 0 or off_build.get("allCompileCommandsCEFUseSandboxAbsent") is not True:
        raise ValueError("OFF fixture requires the recorded successful no-sandbox build")
    return {"coreSourceManifestSha256": digest(manifest_path), "coreCommit": fixture["coreCommit"],
            "sourceHashes": source_hashes, "classes": actual_classes, "classDirectory": str(classes),
            "onHost": on["host"], "onHostSha256": on["sha256"], "onBundle": on_inventory,
            "offHost": str(off_host), "offHostSha256": digest(off_host), "offBundle": off_inventory,
            "offBuildEvidenceSha256": digest(off_build_path)}


def process_table():
    argv = ["ps", "-axo", "pid=,ppid=,lstart=,comm="]
    result = subprocess.run(argv, capture_output=True, text=True, timeout=5)
    if result.returncode != 0:
        raise RuntimeError("process identity inventory unavailable")
    rows = {}
    for line in result.stdout.splitlines():
        fields = line.split(None, 7)
        if len(fields) == 8:
            pid, parent = int(fields[0]), int(fields[1])
            rows[pid] = {"pid": pid, "parentPid": parent, "birth": " ".join(fields[2:7]), "executable": fields[7]}
    return rows


def same_identity(record, current):
    return bool(record and current and all(record[key] == current[key] for key in ("pid", "birth", "executable")))


def launch(args, output, fixture, before):
    lease = json.loads(Path(args.lease_file).read_text())["resources"]["global-acceptance"]
    if lease.get("owner") != "E" or lease.get("state") not in ("granted", "running") or lease.get("grantMessage") != args.grant:
        raise ValueError("a matching explicit grant for this Sandbox/CI run is required")
    if not lease.get("output"):
        raise ValueError("grant must record the permitted output location")
    permitted_output = Path(lease["output"]).resolve()
    if output != permitted_output and permitted_output not in output.parents:
        raise ValueError("output lies outside the granted location")
    evidence, environment = owned_command.suite_evidence(output, ARTIFACT_ROOT, args.java_home)
    java, _ = java_paths(args.java_home)
    owned_command.version_command(evidence, [str(java), "-version"], environment)
    home = Path(tempfile.mkdtemp(prefix="vlxEsb-", dir="/tmp")).resolve()
    relative = Path(fixture["runtimeRelativePath"])
    if relative.is_absolute() or ".." in relative.parts:
        home.rmdir()
        raise ValueError("runtimeRelativePath must remain below this synthetic home")
    socket = home / relative / "1234567890123-abcdefgh" / "control.sock"
    socket_bytes = len(str(socket).encode("utf-8"))
    if socket_bytes > (103 if platform.system() == "Darwin" else 107):
        home.rmdir()
        raise ValueError("synthetic-home runtime socket exceeds the platform payload limit")
    argv = ["nice", "-n", "19", str(java), "-Xmx256m", "-Xdump:none", "-Djava.awt.headless=true",
            "-Dfile.encoding=UTF-8",
            "-Duser.home=" + str(home), "-Dvlxwebview.hostLog=true",
            "-Dvlxwebview.host=" + before["onHost"],
            "-Dvlxwebview.sandboxUnsupportedHost=" + before["offHost"],
            "-cp", before["classDirectory"], "io.vlinx.webview.demo.SandboxAcceptance"]
    record = owned_command.suite_command(evidence, "sandbox", argv, 120, environment)
    record.update(artifactRoot=str(ARTIFACT_ROOT), outputEncoding="UTF-8", grantMessage=args.grant,
                  home=str(home), socketPathExample=str(socket), socketUtf8BytesExample=socket_bytes)
    owned_command.finish_home(record, home)
    save(output / "sandbox-command.json", record)
    return record


def main():
    global ARTIFACT_ROOT
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--fixture", required=True)
    parser.add_argument("--java-home", required=True)
    parser.add_argument("--output", required=True)
    parser.add_argument("--artifact-root", default=str(ARTIFACT_ROOT),
                        help="fixed root containing the owner fixture inputs and target outputs")
    parser.add_argument("--lease-file")
    parser.add_argument("--grant")
    parser.add_argument("--prepare-only", action="store_true")
    args = parser.parse_args()
    ARTIFACT_ROOT = Path(args.artifact_root).resolve(strict=True)
    if not ARTIFACT_ROOT.is_dir() or ARTIFACT_ROOT == Path(ARTIFACT_ROOT.anchor):
        raise ValueError("artifact root must be a bounded existing project directory")
    artifact_target = (ARTIFACT_ROOT / "target").resolve(strict=True)
    if not artifact_target.is_dir() or ARTIFACT_ROOT not in artifact_target.parents:
        raise ValueError("artifact target must remain inside the fixed artifact root")
    output = Path(args.output).resolve()
    if artifact_target not in output.parents or output.exists():
        raise ValueError("output must be a fresh directory under this repository target")
    output.mkdir(parents=True)
    if platform.system() not in ("Darwin", "Linux"):
        save(output / "result.json", {"status": "UNVERIFIED", "reason": "this observer has no approved Windows identity/cleanup adapter", "executedScenarios": 0})
        return 2
    fixture_path = repository_path(args.fixture)
    fixture_sha = digest(fixture_path)
    fixture = json.loads(fixture_path.read_text())
    counts = fixture["expectedCounts"]
    if (fixture["platform"] != platform.system() or len(counts) != 3 or any(type(value) is not int for value in counts)
            or counts[0] < 1 or counts[1:] != [0, 0]):
        raise ValueError("owner must specify this platform and its existing pass/fail/blocked counts")
    before = inputs(fixture)
    save(output / "inputs-before.json", {"fixture": str(fixture_path), "fixtureSha256": fixture_sha,
         "artifactRoot": str(ARTIFACT_ROOT), "artifactTarget": str(artifact_target), "inputs": before})
    if args.prepare_only:
        save(output / "result.json", {"status": "PREPARED_ONLY", "executedScenarios": 0,
             "compilerOrHostStarted": False, "artifactRoot": str(ARTIFACT_ROOT)})
        return 0
    if not args.lease_file or not args.grant:
        raise ValueError("execution requires --lease-file and --grant")
    command = launch(args, output, fixture, before)
    after = inputs(fixture)
    save(output / "inputs-after.json", after)
    text = Path(command["log"]).read_text(errors="replace")
    counts = [len(re.findall(pattern, text, re.M)) for pattern in (r"\[PASS\]", r"\[FAIL\]", r"\[BLOCKED\]")]
    headings = ["1. Default options: sandbox enabled", "2. disableSandbox(): sandbox disabled", "3. Sandbox unavailable: fails fast by default, succeeds when explicitly disabled"]
    verified = (command["exitCode"] == 0 and counts == fixture["expectedCounts"] and all(heading in text for heading in headings)
                and "All executed sandbox checks passed" in text and before == after and digest(fixture_path) == fixture_sha
                and not command["remainingObservedIdentities"] and command["syntheticHomeCleaned"]
                and not command["monitorErrors"] and not command.get("cleanupSignals"))
    result = {"status": "PASS_SANDBOX" if verified else "FAIL", "counts": counts, "expectedCounts": fixture["expectedCounts"],
              "executedScenarios": sum(heading in text for heading in headings), "command": command,
              "inputsUnchanged": before == after, "fixtureUnchanged": digest(fixture_path) == fixture_sha,
              "boundary": "existing three SandboxAcceptance scenarios; fixed source/class/bundle bounds; does not imply full CI, supported upgrade, or general leak-freedom"}
    save(output / "result.json", result)
    return 0 if verified else 1


if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO, format="%(asctime)s [%(levelname)-5s] [system] %(message)s", datefmt="%Y-%m-%d %H:%M:%S")
    try:
        sys.exit(main())
    except Exception:
        LOG.exception("event=sandbox-wrapper status=UNVERIFIED")
        sys.exit(2)
