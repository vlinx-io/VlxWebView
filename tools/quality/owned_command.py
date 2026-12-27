"""Use the existing CI identity guard in an already validated suite output."""
import re
from pathlib import Path

from run import Evidence, ci_child_environment, save, snapshot


def suite_evidence(output, artifact_root, java_home):
    output = Path(output).resolve()
    target = (Path(artifact_root).resolve() / "target").resolve(strict=True)
    if target not in output.parents or not output.is_dir():
        raise ValueError("suite output must remain below the validated artifact target")
    environment = ci_child_environment()
    if Path(environment["JAVA_HOME"]).resolve() != Path(java_home).resolve():
        raise ValueError("JAVA_HOME does not match the fixed suite argument")
    evidence = Evidence.__new__(Evidence)
    evidence.output, evidence.commands = output, []
    save(output / "environment.json", snapshot())
    return evidence, environment


def version_command(evidence, argv, environment):
    record = evidence.command("java-version", argv, timeout=10, cwd=evidence.output, env=environment)
    save(evidence.output / "java-version.json", record)
    if record["exitCode"] or not re.search(r'version "17[.\"]', Path(record["log"]).read_text()):
        raise ValueError("actual Java17 and observed version-command exit are required")
    return record


def suite_command(evidence, name, argv, timeout, environment):
    record = evidence.command(name, argv, timeout=timeout, cwd=evidence.output, env=environment)
    cleanup = record["ownedProcessCleanup"]
    record.update(argv=record["command"], environmentKeys=sorted(environment),
                  observedIdentities=cleanup["observedIdentities"],
                  remainingObservedIdentities=cleanup["remainingObserved"],
                  cleanupSignals=cleanup["signalAttempts"],
                  monitorErrors=record.get("identitySampleErrors", []) + ([cleanup["error"]] if cleanup["error"] else []),
                  unobservedProcessIdentities="UNVERIFIED; transient or detached descendants are not inferred absent")
    return record


def finish_home(record, home):
    import shutil
    record["syntheticHomeRemainingFilesBeforeCleanup"] = sum(path.is_file() for path in home.rglob("*"))
    if record["ownedProcessCleanup"]["status"] == "OBSERVED_EXITED" and not record["monitorErrors"]:
        shutil.rmtree(home)
    record["syntheticHomeCleaned"] = not home.exists()
