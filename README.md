# VlxWebView

**VlxWebView** is an open-source library for embedding Chromium into Java desktop applications, designed as an open-source alternative to JxBrowser with full API and capability parity. Chromium runs out-of-process inside a standalone native host executable (`vlxhost`), while the Java client is 100% pure Java communicating with the host over Unix domain sockets and shared memory.

## Architecture

**Built on CEF.** VlxWebView uses the Chromium Embedded Framework (CEF) embedding layer together with targeted Chromium/CEF patches. Official prebuilt CEF distributions can build the base host, while extended capabilities -- such as autofill storage, spell checking, Chrome extensions, and off-screen `<select>` popups on macOS -- are powered by the patched CEF build under `native/host/cef-build/`.

**Out-of-process.** The Java core contains zero lines of JNI or native code and is unaffected by JNI restrictions in JDK 24+. If a web page or native process crashes, the JVM keeps running, and Chromium's memory footprint remains completely outside the JVM heap.

**Java 17 baseline.** Uses modern Java 17 features such as records and sealed interfaces while keeping `vlx-webview-core` completely free of third-party dependencies.

**Off-screen rendering first (`OFF_SCREEN`).** A unified shared-memory frame pipeline serves four desktop UI toolkits -- Swing, JavaFX, SWT, and Compose Desktop -- with toolkit-specific input forwarding, default dialog/menu integration, and lifecycle management.

**Windowed / hardware-accelerated mode (`HARDWARE_ACCELERATED`).** Available for the SWT component (`BrowserCanvas`), matching JxBrowser's rendering modes:

- On Windows and Linux (X11), Chromium's native browser window is reparented directly into the UI widget.
- On macOS, the browser remains off-screen while GPU textures are shared via `IOSurface` Mach ports onto a native `CALayer` attached to the widget's `NSView`, with input events forwarded from Java. See opcode `0x004C` (`WINDOW_ATTACH`) in [docs/control-protocol.md](docs/control-protocol.md).

**Chromium sandbox enabled by default.** On Windows, the official CEF bootstrap (`vlxhost.exe`) loads `vlxhost.dll`; on Linux, unprivileged user namespaces and `seccomp` isolate child processes; on macOS, the CEF seatbelt sandbox is used. Call `EngineOptions.builder().disableSandbox()` to disable the sandbox explicitly. When enabled in an environment that cannot initialize sandboxing, engine startup fails explicitly rather than silently degrading. See [docs/testing.md](docs/testing.md) for sandbox verification details.

## Capabilities

- **Engine, Profiles, and Navigation:** Multi-instance engines, isolated disk and incognito profiles, crash detection and isolation, forward/back/reload, navigation waiting, load lifecycle and failure events, HiDPI and per-origin/per-instance zoom persistence, and find-in-page.
- **JavaScript & DevTools:** Bidirectional JavaScript-Java interop (`@JsAccessible` proxy objects, `JsObject` handles, `JsPromise` chaining, `ArrayBuffer` byte transfer), Chrome DevTools Protocol execution (`DEVTOOLS_CALL`), and remote debugging.
- **Cross-Process DOM & Events:** Rich DOM traversal, mutation, XPath, geometry, and event API accessed via `browser.mainFrame().flatMap(Frame::document)`. Synchronous DOM calls receive responses on the control-channel reader thread (use `frame.async(...)` to run chained operations off UI threads). DOM event listeners support registration-time `EventOptions` such as `EventOptions.builder().preventDefault(true).build()`.
- **Networking & Security:** Custom URL schemes (buffered and streaming `UrlRequestJob`), network observation, request interception and response rewriting, proxy configuration, cookie management, HTTP Basic authentication, and TLS server/client certificate callbacks.
- **Page UI, Media & Capture:** Off-screen popup rendering (`<select>`, date pickers), cursor synchronization, customizable context menus, popup window policies, JavaScript dialogs (`alert`, `confirm`, `prompt`, `beforeunload`), file chooser dialogs, file drag-and-drop, PDF printing and built-in PDF viewer control, audio mute/playback state, Cast media routing, and screen/window capture (`browser.screenCapture()`).

## Repository Layout

- `java/` -- Multi-module Maven project targeting Java 17:
  - `vlx-webview-core` -- Binary control-plane protocol, shared-memory frame reader, engine/profile/browser lifecycle, DOM, networking, and JavaScript interop (**zero third-party dependencies**)
  - `vlx-webview-swing` -- Swing `BrowserPanel` component (uses JDK Swing; zero third-party dependencies)
  - `vlx-webview-javafx` -- JavaFX `BrowserView` component
  - `vlx-webview-swt` -- SWT `BrowserCanvas` component
  - `vlx-webview-compose` -- Compose Desktop `BrowserView` component (Kotlin)

  Depend only on the UI module your application uses; unused UI toolkits and their dependencies are never pulled in.
- `native/host/` -- Native host executable (`vlxhost`) written in C++ on top of CEF, supporting macOS (`arm64`, `x64`), Windows (`x86`, `x64`, `arm64`), and Linux (`x64`, `arm64`), including custom Chromium/CEF patches under `native/host/cef-build/`.
- `samples/` -- Standalone sample browsers for Swing, JavaFX, SWT, JFace, and Compose Desktop.
- `docs/` -- Protocol and architecture specifications:
  - [docs/control-protocol.md](docs/control-protocol.md) -- Binary control-plane protocol specification
  - [docs/shared-memory-layout.md](docs/shared-memory-layout.md) -- Shared-memory frame buffer layout and synchronization
  - [docs/gpu-shared-texture-and-ui-toolkits.md](docs/gpu-shared-texture-and-ui-toolkits.md) -- GPU shared textures and UI toolkit rendering pipelines
  - [docs/testing.md](docs/testing.md) -- Automated acceptance suites and manual testing guide
- `tools/` -- Regression test runner (`regress.py`), manual test launchers (`manual-test.sh`, `manual-test.cmd`), and integration/quality scripts.

## Building from Source

### 1. Build the Native Host (`vlxhost`)

Fetch the CEF binary distribution (or prepare a patched CEF build; see [native/host/README.md](native/host/README.md) and [native/host/cef-build/README.md](native/host/cef-build/README.md)), then build `vlxhost` with CMake and Ninja:

```bash
cd native/host
./fetch_cef.sh
mkdir -p build && cd build
cmake -G Ninja -DPROJECT_ARCH=arm64 -DCMAKE_BUILD_TYPE=Release ..
ninja vlxhost
```

Adjust `-DPROJECT_ARCH` for your target platform (for example `arm64` or `x86_64`).

### 2. Build and Install the Java Modules

Install all VlxWebView Java modules into your local Maven repository (`0.1.1-SNAPSHOT`):

```bash
cd java && mvn install -DskipTests
```

### 3. Run the Demos and Acceptance Suites

Run the Swing two-browser demo by pointing `-Dvlxwebview.host` to your built `vlxhost` binary (on macOS: `native/host/build/Release/vlxhost.app/Contents/MacOS/vlxhost`):

```bash
cd java
java -cp vlx-webview-core/target/classes:vlx-webview-swing/target/classes \
     -Dvlxwebview.host=/path/to/vlxhost \
     io.vlinx.webview.demo.TwoBrowsersDemo
```

Replace the main class with any of the built-in verification entry points:

- `io.vlinx.webview.demo.Acceptance` -- Verifies multi-instance isolation, click navigation, and crash resilience (`kill -9` on one host while the second browser continues rendering). Saves screenshots to `~/Temp/vlx-webview-acceptance/`.
- `io.vlinx.webview.demo.PageAcceptance` -- Verifies page-level features (popups, cursor updates, custom schemes, history navigation, title/address/loading events, context menus, popup windows, file dialogs, and drag-and-drop). Saves screenshots to `~/Temp/vlx-webview-page-acceptance/`.
- `io.vlinx.webview.demo.DomAcceptance` -- Headless DOM and DOM event acceptance suite (`DomBench` benchmarks DOM latency; `DomEventProbe` inspects the DOM event pipeline).
- `io.vlinx.webview.demo.CaptureAcceptance` -- Screen and window capture verification (`CaptureProbe` enumerates available capture sources without assertions). On macOS, grant **Screen Recording** permission beforehand.

## Using VlxWebView in Your Application

After installing the Java artifacts locally (`cd java && mvn install -DskipTests`), add the desired UI toolkit dependency to your `pom.xml`. See [samples/swing-browser](samples/swing-browser/) and sibling projects under [samples/](samples/) for complete standalone examples:

```xml
<dependency>
  <groupId>io.vlinx.webview</groupId>
  <artifactId>vlx-webview-swing</artifactId> <!-- or -javafx, -swt, -compose; brings in vlx-webview-core -->
  <version>0.1.1-SNAPSHOT</version>
</dependency>
```

You can provide the native host binary either directly from a local build or via a packaged platform binary JAR:

- **Direct host path or directory:** Pass `-Dvlxwebview.host=/path/to/vlxhost` on the JVM command line, or stage the host bundle (on macOS, `native/host/stage_mac.zsh /path/to/chromium-dir`) and configure `EngineOptions.builder().chromiumDir(Path.of("/path/to/chromium-dir"))`.
- **Packaged native binary JARs:** `native/host/package_native.py` packages platform host archives into Maven JARs (`vlx-webview-mac-arm`, `vlx-webview-mac`, `vlx-webview-win64`, `vlx-webview-linux64`, etc.) containing a `.tar.gz` bundle. When neither `chromiumDir` nor `vlxwebview.host` is specified, `Engine.newInstance` automatically extracts the bundle to `<system-temp>/VlxWebView/<version>` (or into an empty `chromiumDir` if provided). You can also pre-extract via `ChromiumBinaries.deliverTo*` or customize extraction with `BinariesDelivery`.
- **SWT and JavaFX Maven profiles:** `vlx-webview-swt` and `vlx-webview-javafx` select OS/architecture-specific toolkit artifacts through Maven profiles. Maven projects resolve them automatically; Gradle does not evaluate OS-activated Maven profiles in dependencies, so Gradle builds should declare platform SWT/JavaFX artifacts explicitly.
- **Runtime directory:** Control sockets, shared-memory frame buffers, and default browser caches default to `~/Temp/vlx-webview`. Distributed applications should override this path using the `vlxwebview.runtimeDir` system property or the `VLXWEBVIEW_RUNTIME_DIR` environment variable. If a socket path exceeds the 104-byte Unix domain socket limit, VlxWebView automatically falls back to a shorter directory.
- **macOS bundling and code signing:**
  - `vlxhost` disables Chromium's `MacAppCodeSignClone` feature so it does not leave bundle clones under `$TMPDIR/../X/` on each launch.
  - `vlxhost.app` can be nested inside an outer application bundle (for example `Some.app/Contents/app/webview/`); the host automatically resolves CEF's `main_bundle_path` and `framework_dir_path` to its own bundle.
  - Never use `codesign --deep` when re-signing an outer bundle. Sign from the inside out: helper apps first, then `Chromium Embedded Framework.framework`, then `Contents/Frameworks/libvlxwebview-mac.dylib` (loaded into the Java process in `HARDWARE_ACCELERATED` mode), and finally `vlxhost.app`. If the Java launcher uses Hardened Runtime, either sign `libvlxwebview-mac.dylib` with the same Team ID or add the `com.apple.security.cs.disable-library-validation` entitlement to the JVM.

## UI Toolkits

All four desktop UI toolkits share the same out-of-process `vlx-webview-core` runtime and off-screen shared-memory frame buffer, with toolkit-specific rendering optimizations and input/IME integration:

| Module | Component | Off-Screen Java-Side Pixel Copies | Per-Frame Image Allocation |
| --- | --- | --- | --- |
| `vlx-webview-swing` | `swing.BrowserPanel` | 1 | Reused buffer |
| `vlx-webview-javafx` | `javafx.BrowserView` | **0** (`PixelBuffer` direct ByteBuffer view) | Reused buffer |
| `vlx-webview-swt` | `swt.BrowserCanvas` | 2 (or native bitmap reuse on macOS; `HARDWARE_ACCELERATED` also supported) | Reused on macOS (`CocoaSurface`) |
| `vlx-webview-compose` | `compose.BrowserView` | 2 | Per-frame bitmap |

- **JavaFX (`PixelBuffer`):** Directly wraps the mapped shared-memory `ByteBuffer`, avoiding pixel-by-pixel conversion copies in Java (toolkit-internal GPU texture upload still applies).
- **SWT (`CocoaSurface` & Windowed Mode):** On macOS off-screen mode, `swt.CocoaSurface` updates native bitmap bytes in place and recreates the `Image` only on resize, falling back to `ImageData` conversion if unavailable (force fallback with `-Dvlxwebview.swt.reuseImage=false`). SWT also supports `RenderingMode.HARDWARE_ACCELERATED` across Windows, Linux (X11), and macOS.

See [docs/gpu-shared-texture-and-ui-toolkits.md](docs/gpu-shared-texture-and-ui-toolkits.md) for detailed rendering pipeline notes.

### Running JavaFX, SWT, and Compose Demos

```bash
# JavaFX (replace FxDemo with FxAcceptance for automated acceptance)
java --module-path /path/to/openjfx-jars --add-modules javafx.controls \
     -cp vlx-webview-core/target/classes:vlx-webview-javafx/target/classes \
     -Dvlxwebview.host=/path/to/vlxhost \
     io.vlinx.webview.javafx.demo.FxDemo

# SWT on macOS requires -XstartOnFirstThread (replace SwtDemo with SwtAcceptance for acceptance)
java -XstartOnFirstThread -Djava.awt.headless=true \
     -cp vlx-webview-core/target/classes:vlx-webview-swt/target/classes:/path/to/swt.jar \
     -Dvlxwebview.host=/path/to/vlxhost \
     io.vlinx.webview.swt.demo.SwtDemo

# Compose Desktop (Kotlin top-level main compiles to ComposeDemoKt / ComposeAcceptanceKt)
java -cp vlx-webview-compose/target/classes:/path/to/compose-classpath \
     -Dvlxwebview.host=/path/to/vlxhost \
     io.vlinx.webview.compose.demo.ComposeDemoKt
```

To generate the Compose Desktop runtime classpath after running `mvn install -DskipTests`, run `mvn -pl vlx-webview-compose dependency:build-classpath`.

## License

Licensed under the [Apache License, Version 2.0](LICENSE).
