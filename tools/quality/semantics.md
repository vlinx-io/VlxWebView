# Semantic Acceptance Suites CI Wrapper

`tools/quality/semantics.py` wraps `CoreSemanticAcceptance` and `ProfileRestartAcceptance` without modifying production assertions. Before and after execution, it verifies the SHA-256 integrity of source snapshots, compiled core and test class directories, the JDK 17 binary, and the native host bundle.

## Modes and Verification

- `--prepare-only`: Validates all fixed manifest inputs read-only without launching Java, a compiler, or the native host.
- Full execution: Requires `--lease-file` and `--grant`, constraining output to a fresh directory under `--artifact-root`'s `target/` directory and the permitted lease location.
- Expected counts: `CoreSemanticAcceptance` requires `35` passed / `0` failed; `ProfileRestartAcceptance` requires `52` passed / `0` failed.

## Runtime Isolation and Process Cleanup

- Preserves the suite's JVM arguments while redirecting `user.home` and `java.io.tmpdir` to a fresh short synthetic temporary directory and explicitly setting UTF-8 encoding (`-Dfile.encoding=UTF-8`).
- Enforces per-suite timeouts (120 seconds for `CoreSemanticAcceptance`, 180 seconds for `ProfileRestartAcceptance`) plus bounded JDK 17 version verification and cleanup budgets.
- Uses `owned_command.py` (`Evidence.command` and `ProcessScope`) to track recursive descendant PIDs and run a shared 5-second `SIGTERM`/`SIGKILL` cleanup pass that checks PID, start time, and executable path before signaling. Any cleanup signal intervention causes the suite to fail.
- Passes only explicit environment keys (`HOME`, `PATH`, `LANG`, `JAVA_HOME`, `TMPDIR`, `PYTHONDONTWRITEBYTECODE=1`) and verifies that `JAVA_HOME` matches `--java-home`.
- Deletes the synthetic temporary home only after all observed processes exit without monitor errors. Unobserved short-lived descendants and one-second `ps` timestamp granularity remain explicit measurement boundaries (`UNVERIFIED`).
