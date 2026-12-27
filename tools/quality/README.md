# Quality, Stability, CI, and Security Verification Tools

The scripts and probes under `tools/quality/` exercise the public APIs of VlxWebView's Java core, IPC control protocol, shared-memory frame pipeline, and native host without modifying production modules. Internal IPC, shared-memory, and headless CEF integration results are recorded separately from interactive UI toolkit tests (see [docs/testing.md](../../docs/testing.md)).

## Prerequisites and Output Layout

- Python 3
- JDK 17 (`--java-home`)
- C++17 compiler on macOS or Linux for the POSIX native probes (Windows native handle/file-share probes require a separate platform adapter)

All build snapshots, logs, and structured JSON results are written to a fresh directory under `target/quality/<run-id>/`, which is git-ignored. Never reuse an existing output directory so previous run evidence is never overwritten.

## Preflight, Compile-Only, and Protocol Probes

```sh
python3 tools/quality/run.py preflight --output target/quality/preflight-1
python3 tools/quality/run.py snapshot --output target/quality/resources-1 --samples 3 --interval 1
nice -n 19 python3 tools/quality/run.py compile-tools \
  --java-home /path/to/jdk-17 --output target/quality/compile-only-1
nice -n 19 python3 tools/quality/run.py protocol \
  --java-home /path/to/jdk-17 --output target/quality/protocol-1
```

- `preflight` checks Java/C++ protocol opcode parity, unique message IDs, the 10-byte header and 16 MiB body limit, JDK 17 compiler release settings, zero declared third-party dependencies in `vlx-webview-core`, explicit Kotlin incremental compilation settings in `vlx-webview-compose`, and CEF patch SHA-256 locks.
- `compile-tools` compiles the probes and referenced production sources into an isolated output directory without running test cases or loading CEF (`PASS_COMPILE_ONLY`).
- `protocol` copies the relevant Java and C++ sources into an isolated snapshot under the output directory, verifies source SHA-256 hashes before and after execution, compiles with `--release 17` / `-std=c++17`, and runs the Java and POSIX native protocol probes (`-Xmx256m`, plus `-Xdump:none` when OpenJ9 is detected; 90-second per-command timeout).
  - Java protocol coverage includes independent encoding vectors, negative/truncated/overflow lengths, 16 MiB boundary and oversized frames, truncated headers/bodies, `requestId` correlation, invalid direction/event IDs, requests during close, cancellation and late responses, 256 concurrent requests, 64 close cycles, and shared-memory valid/torn frames, bounds, and 64 map/unmap cycles.
  - Pass `--diagnostics` to additionally run the 3 read-only `ControlChannel.diagnostics()` reclamation scenarios (`ProtocolDiagnosticsProbe.java`).
  - POSIX native protocol coverage compiles `protocol.cc` and `control_channel.cc` directly without CEF and verifies encoding vectors, length overflow, size limits, truncation, accept timeout, stop-before-connect, and 32 close/socket-reclamation cycles.

## Standalone Diagnostics and Frame / Native Boundary Probes

- `tools/quality/diagnostics.py` runs the 3 `ProtocolDiagnosticsProbe` scenarios (`--mode prepare` then `--mode execute`, or `--prepared-source`) without re-running the full protocol suite.
- `tools/quality/frames.py` runs the 10 Java `FrameBuffer` and 9 POSIX native `FrameWriter` boundary checks, including a real native-writer to Java-reader shared-memory handoff (see [boundaries.md](boundaries.md)).
- `tools/quality/native_boundaries.py` compiles production `PhysicalPixels` and `FrameWriter::Recreate` directly and runs 5 POSIX boundary checks under bounded file-size (1 MiB) and address-space (256 MiB) resource limits (see [boundaries.md](boundaries.md)).
- `tools/quality/linux_native_controller.py` deploys a fixed source archive into a fresh temporary directory on Linux, supervises the native boundary probe with `/proc`-based identity tracking, and collects signed-off evidence archives.

## Process Resource Sampling and Lifecycle / Soak Testing

`snapshot` samples the process tree rooted at a given PID (recording PID, PPID, start time, RSS, FD count, and thread count without capturing command-line arguments, environment variables, or user files). Missing or unverifiable metrics are recorded as `null` rather than zero.

`lifecycle` runs headless multi-instance `Browser` cycles (navigation, JavaScript, DOM, custom-scheme fetch, resize, shared-memory frame reads, idle resume, renderer crash recovery via explicit re-navigation, and host exit notification) over a configured duration:

```sh
nice -n 19 python3 tools/quality/run.py lifecycle \
  --java-home /path/to/jdk-17 \
  --lease-file /path/to/resource-leases.json \
  --host-manifest /path/to/host-manifest.json \
  --duration 900 --instances 2 \
  --warmup-cycles 10 --steady-cycles 10 \
  --runtime-directory /tmp/vlx-lifecycle-1 \
  --output target/quality/lifecycle-short-1
```

Key options and guarantees:
- `--host-manifest` must supply `host`, `sha256`, `cefVersion`, `sandbox: true`, `bundleRoot`, `bundleInventory`, and `runtimeArtifacts` (host, helper, framework, and resources), verified before and after the run. A 24-hour soak (`--duration 86400`) also requires `supportedEvidence` and a preregistered `--resource-policy`.
- `--runtime-directory` points to a fresh, short temporary path so Unix domain socket paths stay within platform limits (103 bytes on macOS, 107 bytes on Linux).
- `--prepare-only` and `--prepared-source` separate source snapshotting from compilation and execution.
- `--phase-sampling` coordinates active-after-GC and closed-after-GC external snapshots on POSIX.
- See [soak.md](soak.md) for soak test criteria and [resources.md](resources.md) for resource policy analysis (`tools/quality/resources.py`).

## Local CI Orchestration

```sh
nice -n 19 python3 tools/quality/run.py ci \
  --java-home /path/to/jdk-17 \
  --lease-file /path/to/resource-leases.json \
  --offline --spec /path/to/ci-spec.json \
  --output target/quality/ci-1
```

The `ci` subcommand:
1. Verifies JDK 17 and Maven's Java 17 runtime.
2. Compiles all five Maven modules twice without `clean` (`-B -T 1 -Dkotlin.compiler.incremental=true`), checking Maven Enforcer zero-dependency rules for `vlx-webview-core`, Kotlin incremental reuse on `vlx-webview-compose`, and bytecode major version `61` (Java 17) across every generated `.class` file.
3. Runs the isolated `protocol`, `frames`, and `diagnostics` suites.
4. Executes configured stages from `--spec` (`audit`, `native`, `nativeBoundaries`, `sandbox`, `semantics`) using a sanitized child environment (`HOME`, `PATH`, `LANG`, `JAVA_HOME`, `TMPDIR`, `PYTHONDONTWRITEBYTECODE=1`) and bounded POSIX descendant cleanup via `process_scope.py`.
5. Exits `0` (`PASS_LOCAL`) only when every required stage passes, `1` (`FAIL`) on any failure or input drift, and `2` (`PARTIAL`) if any required stage or platform adapter is unverified.

See [sandbox.md](sandbox.md) and [semantics.md](semantics.md) for the sandbox and semantic suite wrappers.

## Security and Patch Integrity Checks

```sh
python3 tools/quality/security.py capture-support --output target/quality/support-1
python3 tools/quality/security.py lock-check --output target/quality/lock-check-1
python3 tools/quality/security.py integrity-drill --output target/quality/integrity-drill-1
```

- `capture-support` records the official [CEF Branches and Building](https://chromiumembedded.github.io/cef/branches_and_building.html) support status snapshot (raw HTML, UTC timestamp, and SHA-256).
- `lock-check` verifies `native/host/cef-build/cef-lock.json` against the patch files in the repository.
- `integrity-drill` verifies that tampering with a copied patch inside the output directory is rejected and that restoring it passes verification (`PASS_GUARD_ONLY`), without modifying repository files.
