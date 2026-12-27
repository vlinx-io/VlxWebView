# Sandbox Acceptance CI Wrapper

`tools/quality/sandbox.py` wraps `io.vlinx.webview.demo.SandboxAcceptance`, running its three sandbox scenarios (default enabled, explicit `disableSandbox()`, and fail-fast when sandboxing is unavailable) with verified input integrity, an isolated temporary home directory, and bounded descendant process cleanup.

## Fixture Manifest Format

The wrapper consumes a frozen fixture JSON file describing the exact inputs to verify before and after execution:

| Field | Description |
| --- | --- |
| `platform` | Target OS (`Darwin` or `Linux`) |
| `coreCommit` | Git commit SHA of the compiled core module |
| `coreSourceManifest` / `coreSourceManifestSha256` | Build manifest recording `snapshot`, `sourceHashes`, `gitObjectsMatch`, and `sourceUnchanged` |
| `classDirectory` / `classHashes` | Compiled classes directory and relative-path-to-SHA-256 map (must include `SandboxAcceptance.class`) |
| `onHostManifest` / `onHostManifestSha256` | Complete sandbox-enabled (`ON`) host bundle manifest and SHA-256 |
| `off.bundleRoot` / `off.bundleInventory` | Controlled no-sandbox (`OFF`) bundle directory and `run.bundle_inventory()` map |
| `off.host` / `off.hostSha256` | Path and SHA-256 of the no-sandbox host executable |
| `off.buildEvidence` / `off.buildEvidenceSha256` | Build evidence JSON confirming `exitCode == 0` and `allCompileCommandsCEFUseSandboxAbsent == true` |
| `runtimeRelativePath` | Runtime directory relative to `user.home` matching `BrowserOptions` (e.g., `Temp/vlx-webview`) |
| `expectedCounts` | Expected `[passed, failed, blocked]` check counts for the target platform (e.g., `[25, 0, 0]`) |

## Usage

Read-only input verification (no JVM or host started):

```sh
nice -n 19 python3 tools/quality/sandbox.py \
  --prepare-only \
  --fixture /path/to/sandbox-fixture.json \
  --java-home /path/to/jdk-17 \
  --output target/quality/sandbox-prepare-1
```

When running from a separate tool checkout, pass `--artifact-root /path/to/vlx-webview` so fixture inputs and `target/` outputs are validated relative to that project root.

Full execution:

```sh
nice -n 19 python3 tools/quality/sandbox.py \
  --fixture /path/to/sandbox-fixture.json \
  --java-home /path/to/jdk-17 \
  --lease-file /path/to/resource-leases.json \
  --grant <grant-id> \
  --output target/quality/sandbox-run-1
```

## Runtime Isolation and Cleanup

- Creates a fresh short ASCII temporary home directory under `/tmp` and verifies that the resulting Unix domain socket path stays within platform limits (103 bytes on macOS, 107 bytes on Linux).
- Runs JDK 17 with `-Xmx256m -Xdump:none -Djava.awt.headless=true -Dfile.encoding=UTF-8` and a 120-second timeout, passing a sanitized child environment (`HOME`, `PATH`, `LANG`, `JAVA_HOME`, `TMPDIR`, `PYTHONDONTWRITEBYTECODE=1`).
- Tracks recursive descendant PIDs via `owned_command.py` and `ProcessScope`, sharing a 5-second `SIGTERM`/`SIGKILL` cleanup budget and verifying PID, start time, and executable path before signaling. Any cleanup intervention marks the run as failed rather than masking a hang.
- Deletes the temporary synthetic home directory only after all observed processes exit cleanly without monitor errors; logs and evidence JSON files are preserved under the output directory.
- In `run.py ci`, configure the `sandbox` stage with `probeResult` pointing to `<stage-output>/result.json`, `probeStatus: "PASS_SANDBOX"`, and platform-specific `probeCounts`.
