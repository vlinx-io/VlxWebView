# Quality Verification Coverage Matrix

This matrix summarizes what each acceptance suite and quality probe in VlxWebView covers, along with explicit scope boundaries that require separate verification.

## Acceptance Suites Overview

| Entry Point | Covered Scenarios | Out of Scope (Verify Separately) |
| --- | --- | --- |
| Swing `Acceptance` | Two browser instances, click navigation, host crash notification while sibling survives, animation | Long-running resource trends, concurrent close stress, real OS IME input |
| `PageAcceptance` | Page navigation, mouse events, `<select>` controls, baseline page interactions | Long-running memory trends, exhaustive error event ordering |
| `JsAcceptance` | Primitives/objects/arrays/functions, Java bridge, post-navigation handles, DevTools | High-concurrency cancellation stress |
| `DomAcceptance` | Tree traversal, attributes, queries, content, mutations, forms, events, frames, identity, repeated close, navigation invalidation | Multi-instance concurrent cross-origin invalidation races |
| `NetAcceptance` | Lifecycle events, redirects/blocking, cookies, header/body interception, auth/proxy/TLS callbacks, preferences | Control-plane fuzzing, sustained high throughput, cross-restart profile isolation |
| `ExtrasAcceptance` | Renderer `chrome://crash` notification and explicit re-navigation, profile and auxiliary services | Automatic host recovery, 24-hour soak stability |
| `SandboxAcceptance` | Default sandbox enabled, explicit `disableSandbox()`, and fail-fast when sandbox is unavailable (when `-Dvlxwebview.sandboxUnsupportedHost` is provided) | OS-wide policy changes; platforms where the suite was not executed |
| `EngineAcceptance` | Spell checking, autofill profiles/cards, password store, suggestions, extensions (requires patched CEF; exits 3 or reports unsupported on stock CEF) | Stock CEF vs. patched CEF parity; CEF version upgrade migration |
| `FxAcceptance` | JavaFX synthetic events, page state, frame rendering, close lifecycle | Real OS IME/physical input devices, multi-window stress |
| `SwtAcceptance` | SWT synthetic events, page state, frame rendering, close lifecycle, macOS `-XstartOnFirstThread` | Native OS IME input, long-term handle trends across platforms |
| `ComposeAcceptance` | Compose/AWT synthetic events, page state, frame rendering, close lifecycle | Real CJK IME input, toolkit-specific multi-display behaviors |

See [docs/testing.md](../../docs/testing.md) for instructions on running the full regression suite (`tools/regress.py`) and individual acceptance suites.

## Quality Probe Coverage (`tools/quality/`)

| Verification Area | Tool / Probe | Scope and Boundary |
| --- | --- | --- |
| Control protocol encoding, limits, framing, concurrency, and close | `run.py protocol` (`ProtocolProbe`, `native_probe.cc`) | Production `ControlChannel` and native `protocol.cc`/`control_channel.cc` without CEF; live native business dispatch is verified with a real host |
| Control-channel request reclamation diagnostics | `run.py protocol --diagnostics` / `diagnostics.py` (`ProtocolDiagnosticsProbe`) | Cancellation (256), timeout (50 ms), and close backpressure (64 x 64 KiB) using `ControlChannel.diagnostics()` |
| Shared-memory reader/writer bounds & handoff | `frames.py` (`FrameBoundaryProbe`, `frame_probe.cc`) | 10 Java + 9 POSIX native checks plus native-to-Java file handoff; Windows handle/file-share semantics need a Windows-specific run |
| Native `PhysicalPixels` and `FrameWriter::Recreate` limits | `native_boundaries.py` (`native_boundaries.cc`) | 5 POSIX checks under `setrlimit` (1 MiB file, 256 MiB address space); macOS rejects `RLIMIT_AS` and exits `UNVERIFIED` (2), while Linux executes all 5 cases |
| Process tree resource sampling | `run.py snapshot` (`process_metrics.py`, `process_scope.py`) | Read-only PID, PPID, start time, RSS, FD, and thread counts; missing metrics remain `null` |
| Multi-instance headless lifecycle & soak | `run.py lifecycle` (`LifecycleProbe`, `resources.py`) | Repeated create/navigate/JS/DOM/scheme-fetch/resize/frame/fault/close cycles; custom-scheme fetch does not replace HTTP tests |
| Sandbox wrapper with fixed inputs & cleanup | `sandbox.py` | Wraps `SandboxAcceptance` with verified source/class/bundle hashes and bounded process cleanup |
| Semantic suite wrapper | `semantics.py` | Wraps `CoreSemanticAcceptance` and `ProfileRestartAcceptance` with isolated temporary home and bounded cleanup |
| Local CI orchestration | `run.py ci` | Two-pass Maven Java 17 build, bytecode major `61` check, `vlx-webview-core` zero-dependency enforcer check, Kotlin incremental check, and configured quality stages |
| CEF support status & patch lock integrity | `security.py` | Captures official CEF branch support table, checks `cef-lock.json` SHA-256 hashes, and exercises tamper detection on copied patches |

## Platform and UI Toolkit Verification Notes

Each target platform (`mac-arm64`, `mac-x64`, `win64`, `win32`, `win-arm64`, `linux-x64` X11/Wayland, `linux-arm64`) and UI toolkit (`Swing`, `JavaFX`, `SWT`, `Compose`) must be verified independently on matching native hardware/toolchains. Cross-compilation or headless IPC probes do not substitute for interactive UI testing or platform-specific native runs.
