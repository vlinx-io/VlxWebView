# Browser Resource Baseline and 24-Hour Soak Testing

This guide specifies the setup, commands, workload structure, and acceptance criteria for running short resource baselines (900 seconds) and continuous 24-hour soak tests (86,400 seconds) using `tools/quality/run.py lifecycle`.

## Prerequisites

- Dedicated, non-contended execution window (do not run concurrently with heavy native builds or competing UI/stress suites).
- Frozen, SHA-256-verified inputs: Java source snapshot, native host executable, helper executables, CEF framework/resources bundle, and CEF patches.
- A valid `host-manifest.json` containing absolute `host`, `sha256`, `cefVersion`, `sandbox: true`, `bundleRoot`, `bundleInventory`, and `runtimeArtifacts`. A 24-hour soak additionally requires `supportedEvidence` (confirming a supported CEF release branch) and a preregistered `--resource-policy` derived from at least two independent 900-second baseline runs (see [resources.md](resources.md)).
- Fresh task-owned output (`target/quality/<run-id>`) and short temporary runtime directory (`/tmp/...`) so Unix domain socket paths stay within platform limits. Never access personal browser profiles, user data directories, or OS keychains.

## Commands

### 900-Second Baseline Run

The baseline runs for 900 seconds (completing the active bounded cycle when the duration elapses) and requires completing 10 warmup cycles, 10 steady-state cycles, and subsequent stress/fault cycles. Failure to complete all required phases marks the run as failed.

```sh
nice -n 19 python3 tools/quality/run.py lifecycle \
  --java-home /path/to/jdk-17 \
  --lease-file /path/to/resource-leases.json \
  --host-manifest /path/to/host-manifest.json \
  --runtime-directory /tmp/vlx-baseline-1 \
  --duration 900 --instances 2 --warmup-cycles 10 --steady-cycles 10 \
  --output target/quality/baseline-1
```

Without `--resource-policy`, a baseline run that passes all scenarios exits `2` with `SCENARIOS_PASS` and `resourceVerdict=UNVERIFIED` until evaluated against a frozen policy.

### 24-Hour Continuous Soak Run

Once two independent 900-second baselines have been analyzed and a matching resource policy JSON has been frozen:

```sh
nice -n 19 python3 tools/quality/run.py lifecycle \
  --java-home /path/to/jdk-17 \
  --lease-file /path/to/resource-leases.json \
  --host-manifest /path/to/host-manifest.json \
  --resource-policy /path/to/resource-policy.json \
  --runtime-directory /tmp/vlx-soak-24h-1 \
  --duration 86400 --instances 2 --warmup-cycles 10 --steady-cycles 10 \
  --output target/quality/soak-24h-1
```

External process-tree snapshots are collected every 30 seconds, and the internal command timeout is `duration + 180` seconds.

## Workload and Failure Criteria

Each cycle launches two independent headless `Browser` instances (`640x480`, 15 fps, custom-scheme HTML page) and performs navigation, JavaScript evaluation, DOM queries, custom-scheme `fetch`, frame polling, resize, a 1-second idle pause with resume, and clean close. Per-operation timeouts are 10 seconds; startup timeout is 30 seconds.

- **Warmup (10 cycles) and steady-state window (10 cycles)**: Run without injected faults to establish steady-state resource behavior.
- **Stress / fault phase**: Periodically injects renderer crashes and controlled host termination to verify crash notifications, explicit caller re-navigation / instance recreation, and sibling instance isolation (no implicit auto-recovery is assumed).
- **Resource measurements**: Records JVM heap, mapped buffer pool, threads, and FDs before and after GC in both active and closed phases, alongside external PID, PPID, start time, RSS, threads, FDs, and shared-memory sizes. Exited `ProcessHandle` references are released each cycle to avoid artificial heap retention in the test harness.

Hard failure conditions:
- Incomplete warmup, steady-state, or stress phases; hung or swallowed errors; invalid fault event ordering.
- Owned processes still alive after the 10-second post-close stability window, or leftover instance runtime directories.
- Source snapshot, compiled class, host binary, bundle, or resource policy hash drift during the run.
- For 24-hour runs: actual elapsed duration `< 86400` seconds or `continuous24h != true`.

## Scope Boundaries

- `lifecycle` exercises headless CEF integration and custom-scheme networking; HTTP/TLS semantics, interactive four-toolkit UI behavior, profile storage/incognito contracts, and OS keychain/migration behavior are verified by their respective acceptance suites (see [coverage.md](coverage.md) and [docs/testing.md](../../docs/testing.md)).
- Temporary instance runtime directory cleanup checks harness resource reclamation and does not replace dedicated incognito persistence or profile isolation tests.
