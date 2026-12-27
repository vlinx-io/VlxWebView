# Testing Guide and Suite Reference

* Created: 2026-09-03 14:15

* Updated: 2026-12-27 14:15

* Scope: macOS arm64, Windows x64, and Linux x64 using CEF 151.3.24 (Chromium 151.0.7922.174) in off-screen rendering mode. Sections 1 through 9 use macOS paths in examples; Section 10 covers Windows specifics, Section 11 covers Linux specifics, and Section 12 documents the cross-platform regression runner.

***

## 1. Environment Setup

Complete all three steps before running any test suite:

**1. Download the CEF binary distribution** (first time only, ~284 MB on macOS):

```bash
cd native/host && ./fetch_cef.sh
```

**2. Build the native host (`vlxhost`)**:

```bash
cd native/host && mkdir -p build && cd build
cmake -G Ninja -DPROJECT_ARCH=arm64 -DUSE_SANDBOX=ON -DCMAKE_BUILD_TYPE=Release ..
nice -n 19 ninja -j2 vlxhost
```

**3. Compile the five Java/Kotlin modules**:

```bash
# Ensure JAVA_HOME points to JDK 17+ and matches java/javac on PATH.
cd java && nice -n 19 mvn -B -T 1 compile
```

When `JAVA_HOME` is set, `tools/manual-test.sh` and `tools\manual-test.cmd` launch the wizard using `$JAVA_HOME/bin/java` so Maven and the runtime share the exact same JDK (returning exit code `2` before compilation if `JAVA_HOME` is invalid). When unset, `java` from `PATH` is used. You can override the host binary path via `VLXWEBVIEW_HOST` (spaces and non-ASCII characters in paths are preserved). Full manual checks require an active desktop session; `--smoke` runs a non-interactive smoke check.

***

## 2. Running an Individual Acceptance Suite

Each acceptance and demo program exposes a standard `main` entry point and locates the native host via `-Dvlxwebview.host`. Core and Swing suites only need those two module classpaths, whereas JavaFX, SWT, and Compose suites also require their platform runtime dependencies:

```bash
cd java
H=$PWD/../native/host/build/Release/vlxhost.app/Contents/MacOS/vlxhost
CP=vlx-webview-core/target/classes:vlx-webview-swing/target/classes
java -Dvlxwebview.host="$H" -cp "$CP" io.vlinx.webview.demo.NetAcceptance
```

**Check both the exit code and individual assertion lines:** Exit code `0` indicates that all executed assertions passed, though you should still inspect the log for environment-skipped checks (such as missing cameras or single-display setups). Non-zero exit codes--including exit code `3`, which indicates an official CEF build lacking custom VlxWebView engine patches--must not be counted as full passes. Suites log `[PASS]` / `[FAIL]` (or `PASS` / `FAIL`) per assertion.

**Clean up only PIDs owned by the current test run.** Acceptance programs close their own `Browser` and `Engine` instances on exit; if a run is interrupted, inspect the process tree and terminate only the host PID and child processes spawned by that run rather than killing processes indiscriminately by name.

***

## 3. Running All Headless Core Suites in Batch

The eleven core integration suites below should be run sequentially so they do not contend for fixed test ports or CPU resources:

```bash
cd java
H=$PWD/../native/host/build/Release/vlxhost.app/Contents/MacOS/vlxhost
CP=vlx-webview-core/target/classes:vlx-webview-swing/target/classes
LOG_DIR="$HOME/Temp/vlx-webview-regression"
mkdir -p "$LOG_DIR"
for T in Acceptance PageAcceptance JsAcceptance DomAcceptance NetAcceptance \
         ExtrasAcceptance EngineAcceptance CaptureAcceptance KeyAcceptance ImeAcceptance \
         SandboxAcceptance; do
  printf "%-20s " "$T"
  nice -n 19 java -Dvlxwebview.host="$H" -cp "$CP" io.vlinx.webview.demo.$T > "$LOG_DIR/$T.log" 2>&1
  echo "exit $?"
done
```

Windowed UI toolkit acceptance suites open real desktop windows and are run separately (see Section 5).

***

## 4. Core Automated Acceptance Suites

| Suite | Coverage | Typical Assertions |
| --- | --- | --- |
| `Acceptance` | Multi-instance isolation, crash detection, navigation, mouse click | 7 |
| `PageAcceptance` | Popups, cursor changes, custom schemes, back/forward history, title/URL events, load errors, context menus, new windows, file dialogs | 48 |
| `JsAcceptance` | Java-to-JS evaluation and return values, JS-to-Java bridge calls, persistence across navigations, DevTools port, `JsObject` graph (properties, methods, arrays, functions, Promises, Maps, Sets, ArrayBuffers, Symbols, JSON, Java object proxies) | 51 |
| `DomAcceptance` | DOM tree and attributes, queries and content, structural mutations and element actions, form controls and DOM events, Java-synthesized event dispatch, host-injected touch and mouse enter/leave, frame tree, editor commands, hit testing | 166 |
| `NetAcceptance` | Network lifecycle events and cookies, request rewriting and interception, proxy/auth/TLS certificates, response body filtering, form encoding, certificate utilities, `Accept-Language`, auth allowlists, parameterized navigation | 72 |
| `ExtrasAcceptance` | Zoom, find-in-page, fullscreen, cache, permissions, downloads, printing, PDF viewer, audio mute/state, media devices, context menu items, JS dialogs, browser creation options, page events, frame content operations, version/favicon/history utilities, engine launch options, DevTools protocol channel and runtime settings, callback injection, profiles, printer capabilities, native DevTools window, media router (Cast), screen capture | 229 |
| `EngineAcceptance` | Custom patched-CEF capabilities: `<select>` popup handling, autofill store, spellcheck, and Chrome extensions (including load/unload events) | 68 |
| `CaptureAcceptance` | Specific source capture, source enumeration, stopping capture sessions, authorization status query | Platform- and display-dependent (typically 14 on single-display setups) |
| `KeyAcceptance` | Alphanumeric keys, function keys, Shift, Command/Ctrl shortcuts, Tab focus traversal | 15 |
| `ImeAcceptance` | Swing-to-CEF IME composition and commit forwarding | 12 |
| `SandboxAcceptance` | Verifies renderer confinement with default sandbox enabled (cannot read user files) vs. `disableSandbox()` (can read probe file), plus unsupported-sandbox error reporting | Platform-dependent |

***

## 5. Windowed UI Toolkit Acceptance Suites

These four suites open real desktop windows (automatically preferring a secondary display when one is attached). Avoid clicking or switching window focus while they run:

```text
io.vlinx.webview.demo.ResizeAcceptance          # Swing: resize negotiation and HiDPI scaling
io.vlinx.webview.javafx.demo.FxAcceptance       # JavaFX BrowserView
io.vlinx.webview.swt.demo.SwtAcceptance         # SWT BrowserComposite
io.vlinx.webview.compose.demo.ComposeAcceptance # Compose Desktop BrowserView
```

**`ResizeAcceptance` item 4 requires an external display-scale switching helper (`vlxscale`)**: if omitted, item 4 is skipped and the suite exits with code `1` by design. To run all four items:

```text
-Dvlxwebview.scaleTool=/path/to/vlxscale -Dvlxwebview.scaleDisplay=1
```

***

## 6. Manual Verification Checklist

Four end-to-end OS integration paths involve physical input devices, native OS IME candidate windows, or OS file managers that synthetic events cannot fully substitute. Run the interactive manual test wizard before cutting a release:

```bash
tools/manual-test.sh
```

On Windows, run `tools\manual-test.cmd` inside an interactive desktop session.

The wizard opens a split window with the test page on the left and step-by-step instructions on the right. Observable DOM outcomes are checked off automatically, while visual checks (such as IME candidate window placement and native file dialog appearance) provide **Pass** / **Fail** buttons. Clicking **Finish and Generate Report** writes a Markdown summary under `~/Temp/vlx-webview-manual-test/`.

If testing individual items without the wizard:

**1. Physical keyboard input.** `KeyAcceptance` uses synthetic Swing events by default to verify toolkit-to-CEF forwarding; type physical keys, shortcuts, and Tab traversal directly in a demo window to confirm OS window focus and hardware key delivery.

**2. System IME (CJK composition).** Launch `io.vlinx.webview.demo.ImeDemo`, switch to the OS Pinyin (or Japanese/Korean) input method, and verify four behaviors:

* Typing `nihao` displays underlined inline composition text inside the HTML input.

* Selecting a candidate commits the composed characters into the input.

* **The OS candidate window floats next to the text caret**, not in a corner of the screen.

* Pressing `Esc` cancels composition cleanly without leaving residual characters.

**3. Native file chooser.** Click `<input type="file">` on the test page and confirm that the native OS file dialog opens properly and delivers the selected file to the page.

**4. External file drag-and-drop.** Drag a file from Finder / File Explorer / Files onto the page's drop target and confirm that the page receives the dropped file payload.

***

## 7. Diagnostic Probes

Diagnostic probes print detailed runtime telemetry without asserting pass/fail, making them useful when isolating platform or timing issues:

| Probe | Purpose |
| --- | --- |
| `PopupProbe` | Clicks popup-triggering controls sequentially and logs popup lifecycle callbacks |
| `ClickProbe` | Measures repeated click hit rates to diagnose intermittent coordinate/focus misses |
| `KeyProbe` | Dumps every field of incoming key events |
| `DomEventProbe` | Traces cross-process timestamps for DOM event listeners |
| `CaptureProbe` | Reports screen-capture capability boundaries and OS permission state |
| `ExtrasProbe` | Logs callback firing across peripheral APIs |
| `AuthProbe` | Checks HTTP authentication callback delivery across five auth scenarios |
| `StartupProbe` | Measures time-to-first-frame at the display's native HiDPI scale factor |
| `DomBench` / `SwtFrameBench` | Benchmarks DOM round-trip latency and SWT frame presentation throughput |

***

## 8. Regression Testing After Switching CEF Builds

When replacing the official CEF binary distribution with a custom patched CEF build, **verify every suite item-by-item against the official baseline to ensure zero new regressions**.

Switch distributions under `native/host`:

```bash
cd native/host
./cef-build/04-install.sh              # Install locally built patched CEF
./cef-build/04-install.sh --official   # Restore official CEF distribution
./cef-build/04-install.sh --which      # Print which distribution is currently active
```

Always re-run CMake configuration after switching CEF distributions (or keep separate build directories) so cached paths and `VLX_REQUIRE_PATCHED_CEF` flags match the installed package; running `ninja` alone is not sufficient.

***

## 9. Environment Considerations

**Screen Recording permission (macOS).** Without Screen Recording permission, capture checks in `CaptureAcceptance` and `ExtrasAcceptance` cannot read screen pixels. **macOS attributes TCC permissions to the parent process**--because `vlxhost` is spawned by `java`, permissions must be granted to the terminal/IDE/JVM launcher, and `CGPreflightScreenCaptureAccess()` inside `vlxhost` alone does not reflect effective capture authorization.

**Secondary display placement.** Windowed test suites automatically place windows on a secondary display when available, falling back to the primary display on single-monitor setups.

**Chromium sandbox.** The Chromium renderer sandbox is enabled by default on macOS, Windows x64, and Linux x64, and can be disabled explicitly via `EngineOptions.builder().disableSandbox()`. `SandboxAcceptance` verifies active sandboxing from inside the renderer process itself against a real probe file: on Windows it inspects restricted tokens, integrity levels, and AppContainer state; on Linux it verifies PID/user namespaces, `Seccomp=2`, `NoNewPrivs=1`, `NSpid`, and `uid_map` across the host process tree.

When inspecting process arguments manually on macOS, filter by the `vlxhost` bundle path--for example, `ps -axww -o pid,command | grep "vlxhost.app/Contents/Frameworks"`. Filtering only by `Helper (Renderer)` will also match unrelated Electron apps (which often pass `--no-sandbox`).

**macOS Keychain.** The host launches with `--use-mock-keychain` so headless child processes never block on an interactive macOS Keychain authorization prompt for `Chromium Safe Storage`.

**Stale host processes.** An orphaned `vlxhost` holding a profile cache directory lock can cause a newly launched host on the same profile directory to hand off to the existing process and exit without logging. Always ensure previous test instances sharing a profile directory have exited cleanly.

**Test HTTP server ports.** `NetAcceptance` binds to `127.0.0.1:18742` by default; pass `-Dvlxwebview.netPort=<port>` if that port is in use (`lsof -nP -iTCP:18742`).

**Temporary directory length on macOS/Linux.** Unix domain socket paths have a strict 104-byte limit on macOS (108 bytes on Linux). Long default temporary directories (such as `/var/folders/...`) combined with per-instance subdirectories can exceed this limit and throw `SocketException: Unix domain path too long`. Keep test runtime directories under a short path such as `~/Temp`.

***

## 10. Running on Windows

**1. Download CEF for Windows x64** (~338 MB):

```cmd
cd native\host
python fetch_cef.py windows64
```

**2. Build the native host** inside a `vcvars64.bat` Visual Studio x64 Native Tools prompt:

```cmd
cd native\host && mkdir build && cd build
cmake -G Ninja -DPROJECT_ARCH=x86_64 -DUSE_SANDBOX=ON -DCMAKE_BUILD_TYPE=Release ..
ninja -j2 vlxhost
```

The build produces `build\Release\vlxhost.exe` (renamed from the official CEF sandbox bootstrap), `vlxhost.dll`, alongside `libcef.dll`, `chrome_elf.dll`, and CEF resources. Keep the entire `Release` directory intact. CMake runs `SET_LPAC_ACLS` to grant Low Privilege AppContainer read/execute ACLs on the runtime directory, and `vlxhost.dll` configures `PerMonitorV2` DPI awareness before browser creation.

**3. Compile Java modules**:

```cmd
mvn -B -T 1 -f java/pom.xml compile
```

**4. Run an acceptance suite** (use `;` as the classpath separator and point `-Dvlxwebview.host` to `vlxhost.exe`):

```cmd
set J=C:\path\to\vlx-webview\java
set H=C:\path\to\vlx-webview\native\host\build\Release\vlxhost.exe
set CP=%J%\vlx-webview-core\target\classes;%J%\vlx-webview-swing\target\classes
java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dvlxwebview.host="%H%" -cp "%CP%" io.vlinx.webview.demo.JsAcceptance
```

**5. Interactive desktop session requirement.** SSH sessions on Windows run in Session 0 without an interactive desktop: windowed suites cannot open windows there, `CaptureAcceptance` enumerates zero screens/windows, and printer/media enumeration may be incomplete. When triggering tests remotely, dispatch them into an active logged-in console session using Task Scheduler (`/it`):

```cmd
schtasks /create /tn vlxrun /tr "cmd /c C:\path\to\run-tests.cmd" /sc once /st 00:00 /it /f
schtasks /run /tn vlxrun
```

**6. Known Windows platform behaviors:**

* **Shared memory file cleanup:** Windows keeps memory-mapped `.shm` files under the runtime `frames/` subdirectory until the JVM garbage-collects the old `MappedByteBuffer` mappings; rapid resizing may briefly leave several `.shm` files until GC runs.

* **Native file dialogs:** Swing/Compose file choosers use `java.awt.FileDialog` (with `JFileChooser` fallback for folder selection), applying extension wildcards such as `*.png;*.txt` in the filename field when filters are specified.

* **Non-ASCII command-line properties:** On Windows systems where the legacy ANSI code page (e.g., CP1252) cannot represent CJK characters, passing non-ASCII paths via `-D` JVM arguments may be mangled before reaching Java main unless UTF-8 locale settings are enabled; passing Unicode paths via Java APIs (`BrowserOptions` / `EngineOptions`) works regardless of code page.

* **Timezone override:** Applied via DevTools emulation before the first page script executes.

* **Printing:** Printer enumeration and print-to-PDF are supported; direct spooling of PDF bytes to a physical Windows printer throws an explicit unsupported operation error.

***

## 11. Running on Linux

**1. System packages (Ubuntu / Debian):** Install X11 development headers (`libx11-dev`, `libxrandr-dev`), Chromium runtime libraries (`libnss3`, `libgbm1`, `libasound2` / `libasound2t64`, `libatk-bridge2.0-0`, `libxkbcommon0`), plus `xvfb`, `x11-apps` (for `xeyes` during headless `CaptureAcceptance`), and `zsh` (for `tools/manual-test.sh`).

**2. Download CEF for Linux x64** (~644 MB):

```bash
cd native/host && python3 fetch_cef.py linux64
```

**3. Build the native host**:

```bash
cd native/host && mkdir -p build && cd build
cmake -DPROJECT_ARCH=x86_64 -DUSE_SANDBOX=ON -DCMAKE_BUILD_TYPE=Release ..
nice -n 19 make -j2 vlxhost
```

Keep `build/Release/vlxhost` together with `libcef.so` and all sibling resource files in `build/Release/`.

**4. Compile Java modules**:

```bash
nice -n 19 mvn -B -T 1 -f java/pom.xml compile
```

**5. Run acceptance suites under Xvfb (or an active X11/Wayland desktop):**

```bash
cd java
H=$PWD/../native/host/build/Release/vlxhost
CP=vlx-webview-core/target/classes:vlx-webview-swing/target/classes
LANG=C.UTF-8 nice -n 19 xvfb-run -a -s "-screen 0 1600x1000x24" \
  java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dvlxwebview.host="$H" -cp "$CP" \
  io.vlinx.webview.demo.JsAcceptance
```

**Running `CaptureAcceptance` under Xvfb:** A fresh Xvfb display has zero top-level windows, causing window-enumeration assertions to fail unless at least one titled window exists. Launch `xeyes` inside the same Xvfb session first:

```bash
LANG=C.UTF-8 xvfb-run -a -s "-screen 0 1600x1000x24" bash -c \
  "xeyes -title CaptureTestWindow & sleep 1; java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dvlxwebview.host=$H -cp $CP io.vlinx.webview.demo.CaptureAcceptance"
```

When running SWT suites under Xvfb on a machine that also has an active Wayland session, set `GDK_BACKEND=x11` explicitly so GTK binds to the Xvfb X11 display rather than connecting to Wayland.

**6. Known Linux platform behaviors:**

* **First-run suppression and unprivileged sandboxing:** `vlxhost` passes `--no-first-run` automatically and uses unprivileged user/PID/network namespaces plus `seccomp-bpf` without requiring a setuid sandbox helper. On systems where unprivileged user namespaces are restricted (e.g., by AppArmor or `sysctl`), `vlxhost` runs a fast preflight check in a short-lived child process and fails fast with a clear sandbox error rather than silently disabling the sandbox.

* **Password store default:** When `EngineOptions.passwordStore` is not explicitly configured, `vlxhost` defaults to `--password-store=basic` on Linux so headless or background instances do not block for ~25 seconds waiting on a desktop keyring prompt.

***

## 12. Cross-Platform Full Regression Runner (`tools/regress.py`)

`tools/regress.py` executes the unified regression matrix across macOS, Windows, and Linux--covering the demo acceptance suites, integration suites under `tools/integration`, and UI toolkit suites for Swing, JavaFX, SWT, and Compose Desktop. It resolves platform-specific Maven dependencies (JavaFX, SWT, and Skiko runtime JARs) automatically and prints one summary line per suite (`<name> exit <code> :: <summary>`), saving full logs to the output directory.

```bash
JAVA_HOME=/path/to/jdk-17 python3 tools/regress.py [--patched] [--out DIR] [--only NAME,NAME] [--no-clean]
```

* `--patched`: Pass when testing against a custom patched CEF build (`-DVLX_REQUIRE_PATCHED_CEF=ON`) to enforce patched-only capabilities (such as early autofill store readiness, folder upload without modal hang, spellcheck dictionaries, password store service, and Chrome extensions). Without `--patched`, suites hitting `The current engine does not support this capability` are categorized separately as `needs-patched-cef` (`ProfilePreferences`, `AutofillData`, `PasswordStore`, `SpellCheckSwitch`, `IgnoreSpelling`, `EngineAutofillData`, `EngineExtensions`, and `EnginePasswordStore`).

* **Per-platform invocation notes:**

  * **macOS:** Run directly with `--patched` when using the patched CEF distribution.

  * **Linux:** Run inside Xvfb with an English locale so file-type descriptions, Chromium error pages, and `navigator.language` match test expectations:
    `LANG=C.UTF-8 LANGUAGE=en_US:en xvfb-run -a -s "-screen 0 1600x1000x24" python3 tools/regress.py`

  * **Windows:** Run inside an interactive logged-in console session, and ensure Poppler utilities (`pdfinfo`, `pdftotext`, `pdftoppm`) are on `PATH` for `PrintAcceptance`.

**Expected cross-platform behavioral differences accounted for by the suites:**

* **Mouse back/forward buttons:** On Windows, Chromium intercepts mouse button 4/5 press events for history navigation, delivering only release events to page script.

* **Mouse wheel and page scrolling:** One scroll notch corresponds to 120 px on macOS/Linux vs. 100 px on Windows; page-down scrolling advances by the full viewport height on macOS/Linux vs. leaving an overlap margin on Windows (250 px for a 300 px viewport).

* **Word-right caret movement:** Stops at the start of the next word on Windows vs. the end of the current word on macOS and Linux.

* **Forced host termination exit code:** `1` on Windows (`TerminateProcess`) vs. `137` on POSIX (`SIGKILL`).

* **Renderer process hierarchy and environment inspection:** On Linux, renderers fork from the Chromium zygote and rewrite `argv`/environ memory via `setproctitle`; external process environment variable assertions run only on macOS.

* **Windows file locking:** Active profile directories and SQLite `Cookies` databases remain locked by Chromium until the `Engine` shuts down; raw on-disk cookie-file inspection while running is skipped on Windows.

* **GPU and clipboard checks:** Machines using software rendering (Xvfb or Windows Basic Render Driver) skip `disableGpu` comparison checks. On macOS, `EditorCommandAcceptance` skips system clipboard mutation checks unless `-Dvlxb.clipboard=true` is passed explicitly.

***

## 13. Verifying Sandbox Startup Failure Handling

Across all three platforms, sandboxing is mandatory by default and can only be bypassed when the caller explicitly configures `EngineOptions.builder().disableSandbox()`. Building Windows or Linux hosts with `-DUSE_SANDBOX=OFF` causes default-sandbox launches to fail immediately unless `disableSandbox()` is set.

To include unsupported-environment failure verification in `SandboxAcceptance`, pass `-Dvlxwebview.sandboxUnsupportedHost=/path/to/unsupported-vlxhost`: default launch must fail within 10 seconds with a Java `IOException` whose message cites `"sandbox"` and the host exit code, whereas launching with `disableSandbox()` must succeed and allow reading the probe file. On Windows, point this property to a standalone `-DUSE_SANDBOX=OFF` build; on Linux, point it to a wrapper that restricts unprivileged namespace syscalls for child processes without altering system-wide `sysctl` or AppArmor settings.
