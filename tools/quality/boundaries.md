# Shared-Memory and Native Boundary Verification

This document describes the executable shared-memory and native boundary probes under `tools/quality/`, along with the boundaries that still require a live native host process.

## Executable Reader/Writer Shared-Memory Boundaries (`frames.py`)

```sh
nice -n 19 python3 tools/quality/frames.py \
  --java-home /path/to/jdk-17 \
  --lease-file /path/to/resource-leases.json \
  --output target/quality/frame-boundary-1
```

Use `--compile-only` to verify compilation in an isolated directory under `target/quality/` without executing runtime cases. Execution copies a fixed snapshot of `FrameBuffer.java`, `frame_writer.h`, `frame_writer.cc`, and `platform.h` and runs 10 Java checks plus 9 POSIX native checks (including a live handoff where the native writer produces a 32-byte frame and the Java reader maps and verifies it). Java runs with `-Xmx256m` (`-Xdump:none` on OpenJ9) and a 90-second command timeout. Windows handle, file-sharing, and delete-on-close semantics require a separate Windows adapter.

| Production Entry Point | Inputs and Expected Behavior | Scope |
| --- | --- | --- |
| `FrameBuffer.sizeFor` | `2x2` = 32 bytes; `46341^2` uses wide arithmetic or rejects unmappable sizes; `Integer.MAX_VALUE^2 * 4` overflow must be rejected | Pure calculation; no large files created |
| `FrameBuffer.physicalPixels` | `641 * 1500/1000` rounds to 962; `Integer.MAX_VALUE * 8000/1000` must not wrap negative | Pure calculation; complements native `DoResize` checks |
| `FrameBuffer.open` | Opening a 32-byte file as `65536x65536` must be rejected; 64 repeated failures must not leak FDs | Real file/map entry point; no 16 GiB mapping allocated |
| `FrameBuffer.createFile` | Negative dimensions and `long` product overflow must fail before truncating an existing 3-byte sentinel file | Temporary files only |
| `poll(byte[])`, `directPixels` | 15-byte destination rejected; full BGRA payload, sequence number, independent buffer cursor, and capacity verified | Complements `int[]` and torn-frame checks |
| `FrameWriter::Open` | Rejects short files, zero dimensions, and huge dimensions against small files; 64-iteration FD recovery | Production C++ writer without CEF |
| `Recreate` / `Write` / `Close` | Exclusive create preserves existing files, new regions are zero-initialized, stale-size frames discarded, sequence/payload verified, 64 close cycles | Small fixtures (32-40 bytes; capped at 1 MiB) |
| Native writer -> Java reader | Native writer writes 4 BGRA pixels; Java `FrameBuffer` maps, reads, and verifies the same file | Cross-language production integration |

Note: 16 MiB is the **control-protocol message body** limit (`docs/control-protocol.md`). The shared-memory frame region uses a 16-byte header plus physical pixel bytes (`docs/shared-memory-layout.md`), subject to Java NIO and OS mapping bounds.

## Standalone Native Dimension and Recreation Guard (`native_boundaries.py`)

`native_boundaries.py` compiles production `PhysicalPixels` and `FrameWriter::Recreate` directly in an isolated directory and runs 5 POSIX checks under process-scoped `setrlimit` guards (1 MiB file size, 256 MiB address space, 30-second timeout):

```sh
nice -n 19 python3 tools/quality/native_boundaries.py --mode prepare \
  --output target/quality/native-boundaries-1
nice -n 19 python3 tools/quality/native_boundaries.py --mode execute \
  --prepared-source --lease-file /path/to/resource-leases.json \
  --output target/quality/native-boundaries-1
```

| Scenario | Fixed Inputs and Assertions |
| --- | --- |
| Rounding | `1 * 500/1000 -> 1`, `3 * 1500/1000 -> 5`, `640 * 1000/2000` |
| Range & overflow | `INT_MAX * 1000` representable; `* 8000` and `* INT_MAX` return 0; non-positive dimension or scale returns 0 |
| Over-limit mapping | `1 x 536870908` and `INT_MAX x INT_MAX` alternated 64 times; must return explicit 2 GiB limit error without creating files or leaking FDs |
| Non-positive dimensions | `0` and `-1` in width or height must fail without creating files |
| Failed switch preservation | Valid `2x2` (32-byte) region preserved when recreating into a missing directory fails; subsequent `Write` continues updating; repeated `Close` and FD recovery |

If the host OS rejects setting one of the `setrlimit` bounds (for example `RLIMIT_AS` returning `EINVAL` on macOS), the probe exits `2` (`UNVERIFIED`) rather than silently disabling the guard.

## Read-Only Protocol Diagnostics (`ProtocolDiagnosticsProbe`)

Run via `run.py protocol --diagnostics` or standalone via `diagnostics.py`. Exercises 3 scenarios against production `ControlChannel.diagnostics()`:
- Canceling 256 in-flight requests and confirming late responses do not revive cancelled futures while pending/queued counts return to zero.
- Request timeout (50 ms) followed by pending/queued reclamation, late response handling, and continued channel usability.
- Closing a channel with 64 pending 64 KiB requests (4 MiB queued backpressure) and verifying bounded failure, queue reclamation, reader/writer thread exit, and disconnected state.

## Scenarios Requiring a Live Native Host

The headless probes above do not replace live-host verification for:
- **`BrowserClient::HandleRequest` (`kResize` / `DoResize`)**: End-to-end validation of zero/negative/`INT_MAX` logical dimensions, scale bounds (500-8000 per-mille), truncated/extra fields, `requestId` correlation, event ordering, and recovery on subsequent valid resizes.
- **Native message dispatch**: Injecting malformed/wrong-direction opcodes, zero/duplicate/late `requestId`s, truncated bodies, and requests racing with close over a live control channel handshake.
- **Large valid mappings and OS disk/address-space exhaustion**: Validating maximum supported mapping sizes under explicit, isolated OS quotas without creating uncontrolled sparse files.
