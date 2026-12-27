# Lifecycle Resource Analysis and Policy Verification

`tools/quality/resources.py` performs read-only analysis on an existing `run.py lifecycle` output directory (its `result.json`, `execution-config.json`, source/host manifests, lifecycle log, and external resource snapshots). The analysis output must be written to a fresh directory under `target/`. The tool never launches a JVM, native host, or sampling subprocess, and never modifies the original run logs or exit codes.

## Measurement Structure

Each completed lifecycle cycle must emit four internal records:
- `active-before-gc`
- `active-after-gc`
- `closed-before-gc`
- `closed-after-gc`

Using the configured warmup and steady-state window sizes, `resources.py` summarizes closed-after-GC ranges and start/end values for JVM heap, mapped buffer pool, file descriptors, threads, and live owned processes.

Strict accounting rules:
- Missing metrics remain missing (`null`); missing external FD/thread metrics, process identity mismatches across before/after verification, missing phases, or unverified cleanup prevent a pass verdict.
- Process identity checks cover only the observed sampling table; short-lived or detached descendants missed between polls remain unverified.
- On macOS, batch thread output must contain valid headers, PID group headers, and continuation lines with valid PID/CPU/state/priority/time fields; malformed or orphaned lines remain `null`.
- Raw query outputs, timestamps, and identity re-checks are stored separately. Observed zombie exits, post-check absences, live metric-read errors, and identity changes are classified distinctly rather than coerced to zero.
- On macOS, `lsof` exit code 1 may indicate either an exited PID or a general error; partial output from a non-zero `lsof` run is never trusted or coerced to zero.

Without `--policy`, `resources.py` reports trends and gaps and exits `2` (`UNVERIFIED`).

## Coordinated Phase Sampling (`lifecycle --phase-sampling`)

On POSIX platforms, `lifecycle --phase-sampling` coordinates external snapshots with internal lifecycle phase boundaries using private marker files inside the run output directory (no OS process pausing, extra IPC connections, or JNI):
1. At `active-after-gc`, the probe writes a nonce, sequence number, cycle number, JVM PID, and host PIDs and waits up to 5 seconds.
2. The parent runner collects process inventory, `lsof`, thread counts, identity re-checks, and `vm_stat` within a bounded 4-second budget (capped by the overall command deadline), writes the raw outputs, verifies completeness, and acknowledges continuation only if all metrics and identities are valid.
3. After workload operations, controlled faults, close, and instance-directory / process-exit checks, the probe records final `ProcessHandle` / `startInstant` state and triggers the paired `closed-after-gc` measurement.
4. Any unknown identity, unexpected exit, query/cleanup failure, or deadline miss leaves the metric `null`/`UNVERIFIED` and cancels coordination without extending command deadlines.

Analysis verifies pair count, ordering, matching cycle numbers, raw query and marker SHA-256 hashes, task paths, nonce/JVM identity, acknowledgement files, timestamps, and closed handle birth correlation.

## Resource Policy Schema

Before freezing a numeric resource policy, collect at least two independent full 900-second baseline runs using the same source, host bundle, JDK 17, platform, and sampling tools. Short diagnostic runs (60-120 seconds) validate tooling only and cannot serve as baseline evidence. Never fabricate bounds prior to measurement or relax bounds after a failure.

A policy JSON file requires:
- `binding`: SHA-256 of `source-manifest.json` and `host-manifest.json`, actual Java binary SHA-256 and version, platform string, SHA-256 of measurement tools, full compiled classpath fingerprint (relative paths, byte hashes, class count, Java 17 major `61`), and `instances` / `warmupCycles` / `steadyCycles`.
- `baselineEvidence`: At least two distinct completed baseline analyses (`{"analysisPath": "/abs/path/to/resource-analysis.json", "sha256": "<sha256>"}`). The tool re-reads and re-verifies the original run logs, manifests, and snapshots; both baselines must match `binding` with zero missing measurements or cleanup errors.
- `rationale`: Explanation of each bound and cross-run repeatability (including ownership justification for any non-zero retained `mappedBytes`).
- `closedAfterGcMaximum`: Explicit non-negative integer upper bounds for `heapBytes`, `mappedBytes`, `fd`, `threads`, and `liveOwnedProcesses`.
- `observedTreeRssMaximumBytes`: Explicit non-negative integer upper bound for observed process-tree RSS.

Before launching a gated lifecycle or 24-hour run, `execution-config.json` records `resourcePolicySha256`. Any mismatch or drift skips threshold comparison and fails/blocks the run.

## Usage and Verdict Scope

```sh
nice -n 19 python3 tools/quality/resources.py \
  --run target/quality/lifecycle-run-1 \
  --policy /path/to/resource-policy.json \
  --output target/quality/resource-analysis-1
```

`PASS_BOUNDED_RESOURCES` certifies only that the recorded measurements satisfied the preregistered policy with complete identity and cleanup evidence. It does not by itself prove general leak freedom across arbitrary workloads, unobserved process trees, or 24-hour completion (which additionally requires `elapsedSeconds >= 86400` and `continuous24h=true`).
