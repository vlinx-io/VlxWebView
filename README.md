# VlxWebView

**English** | [简体中文](README.zh-CN.md)

[![License](https://img.shields.io/badge/License-Apache--2.0-blue?style=flat-square)](LICENSE)
[![Java](https://img.shields.io/badge/Java-17%2B-orange?style=flat-square)](java/pom.xml)
[![CEF](https://img.shields.io/badge/CEF-151.3.24-green?style=flat-square)](native/host/cef-build/cef-lock.json)

<p>
  <a href="https://github.com/vlinx-io/VelaTerm">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/vlinx-io/VelaTerm/main/docs/assets/badges/built-with-velaterm-dark.svg">
      <source media="(prefers-color-scheme: light)" srcset="https://raw.githubusercontent.com/vlinx-io/VelaTerm/main/docs/assets/badges/built-with-velaterm-light.svg">
      <img alt="Built with VelaTerm" src="https://raw.githubusercontent.com/vlinx-io/VelaTerm/main/docs/assets/badges/built-with-velaterm-dark.svg" width="196" height="44">
    </picture>
  </a>
</p>

**VlxWebView** is an open-source library for embedding Chromium into Java desktop applications, designed as an open-source alternative to JxBrowser with comprehensive API and capability parity. Chromium runs out-of-process inside a standalone native host executable (`vlxhost`), while the Java client is 100% pure Java communicating with the host over Unix domain sockets and shared memory.

> **This project is built with [VelaTerm](https://github.com/vlinx-io/VelaTerm).**

For step-by-step setup, API recipes, platform packaging, code signing, and troubleshooting, read the **[User & Operations Manual](docs/user-guide.md)**.

## Architecture

- **Built on CEF.** VlxWebView uses the Chromium Embedded Framework (CEF) embedding layer together with targeted Chromium/CEF patches. Official prebuilt CEF distributions can build the base host, while extended capabilities -- such as autofill storage, spell checking, Chrome extensions, folder uploads, and off-screen `<select>` popups on macOS -- are powered by the patched CEF build under `native/host/cef-build/`.
- **Out-of-process.** The Java core contains zero lines of JNI or native code and is unaffected by JNI restrictions in JDK 24+. If a web page or native process crashes, the JVM keeps running, and Chromium's memory footprint remains completely outside the JVM heap.
- **Java 17 baseline.** Uses modern Java 17 features such as records and sealed interfaces while keeping `vlx-webview-core` completely free of third-party dependencies.
- **Off-screen rendering first (`OFF_SCREEN`).** A unified shared-memory frame pipeline serves four desktop UI toolkits -- Swing, JavaFX, SWT, and Compose Desktop -- with toolkit-specific input forwarding, default dialog/menu integration, and lifecycle management.
- **Windowed / hardware-accelerated mode (`HARDWARE_ACCELERATED`).** Supported for SWT (`BrowserView` / `BrowserCanvas`):
  - On Windows and Linux (X11), Chromium's native browser window is reparented directly into the UI widget.
  - On macOS, the browser remains off-screen while GPU textures are shared via `IOSurface` Mach ports onto a native `CALayer` attached to the widget's `NSView`, with input events forwarded from Java. See opcode `0x004C` (`WINDOW_ATTACH`) in [docs/control-protocol.md](docs/control-protocol.md).
- **Chromium sandbox enabled by default.** Windows uses the official CEF bootstrap (`vlxhost.exe` loading `vlxhost.dll`), Linux uses unprivileged user namespaces and `seccomp`, and macOS uses the CEF seatbelt sandbox. Disable explicitly via `EngineOptions.newBuilder(...).disableSandbox()`. Startup fails explicitly if sandboxing cannot be initialized when enabled.

## Capabilities

- **Engine, Profiles & Navigation:** Multi-browser engines, isolated persistent and incognito profiles, crash isolation, navigation waiting, history management, HiDPI/per-origin zoom persistence, and find-in-page.
- **JavaScript & DevTools:** Bidirectional JavaScript-Java interop (`@JsAccessible` proxy objects, synchronous JS-to-Java `JsFunctionCallback`, `JsObject` handles, `JsPromise` chaining, `JsMap`/`JsSet`/`JsArrayBuffer`), Chrome DevTools Protocol (`devToolsCall`), and remote debugging.
- **Cross-Process DOM & Events:** Rich DOM traversal, mutation, XPath, element geometry, file input control, `EditorCommand` execution, and DOM events accessed via `browser.mainFrame().flatMap(Frame::document)`.
- **Networking & Security:** Custom URL schemes with streaming `UrlRequestJob`, request/upload interception, response byte observation, cookie access filters, proxy configuration (`Custom`, `Url`/PAC, `Direct`, `System`, `AutoDetect`), HTTP authentication & auth cache, and TLS certificate callbacks.
- **Page UI, Media & Capture:** Off-screen popups (`<select>`, date pickers), cursor synchronization, context menus, popup windows, JS/file/color/external-app dialogs, drag-and-drop, PDF printing & PDF viewer toggle, unpacked Chrome extensions, spell checking, autofill stores, audio control, Cast routing, and screen/window capture.

## Quick Start

> See the full **[User & Operations Manual](docs/user-guide.md)** for Windows/Linux instructions, patched CEF builds, platform binary JAR packaging, and complete API examples.

### 1. Build the Native Host (`vlxhost`)

```bash
cd native/host
./fetch_cef.sh
mkdir -p build && cd build
cmake -G Ninja -DPROJECT_ARCH=arm64 -DCMAKE_BUILD_TYPE=Release ..
ninja vlxhost
```

Adjust `-DPROJECT_ARCH` for your target platform (`arm64`, `x86_64`, or `x86`).

### 2. Build and Install the Java Modules

```bash
cd java && mvn install -DskipTests
```

### 3. Embed in Java (Swing Example)

Add `vlx-webview-swing` (or `-javafx`, `-swt`, `-compose`) to your Maven `pom.xml`:

```xml
<dependency>
  <groupId>io.vlinx.webview</groupId>
  <artifactId>vlx-webview-swing</artifactId>
  <version>0.1.1-SNAPSHOT</version>
</dependency>
```

Minimal application:

```java
Engine engine = Engine.newInstance(
        EngineOptions.newBuilder(RenderingMode.OFF_SCREEN)
                .userDataDir(Path.of(System.getProperty("user.home"), ".my-app", "profile"))
                .build());
Browser browser = engine.newBrowser();

SwingUtilities.invokeLater(() -> {
    JFrame frame = new JFrame("VlxWebView");
    frame.add(BrowserView.newInstance(browser), BorderLayout.CENTER);
    frame.setSize(1200, 800);
    frame.setVisible(true);
    browser.navigation().loadUrl("https://example.com");
});
```

Launch with `-Dvlxwebview.host=/path/to/vlxhost` (or include a packaged platform binary JAR on the classpath for automatic extraction). Complete runnable examples for Swing, JavaFX, SWT, JFace, and Compose Desktop are available under [samples/](samples/).

## Repository Layout

| Path | Description |
| --- | --- |
| `java/vlx-webview-core` | Core client: protocol, shared-memory frames, engine/profile/browser lifecycle, DOM, networking, JS interop (**zero third-party dependencies**) |
| `java/vlx-webview-swing` | Swing `BrowserView` / `BrowserPanel` component (zero third-party dependencies) |
| `java/vlx-webview-javafx` | JavaFX `BrowserView` component (zero-copy `PixelBuffer` frame path) |
| `java/vlx-webview-swt` | SWT `BrowserView` / `BrowserCanvas` component (`OFF_SCREEN` + `HARDWARE_ACCELERATED` windowed mode) |
| `java/vlx-webview-compose` | Compose Desktop `BrowserView` component (Kotlin) |
| `native/host/` | C++/Objective-C++ native host (`vlxhost`), CMake build, `package_native.py`, and CEF/Chromium patch build system under `cef-build/` |
| `samples/` | Five standalone Maven sample browsers (Swing, JavaFX, SWT, JFace, Compose Desktop) |
| `docs/` | Manuals, protocol specifications, shared-memory layout, and testing guides |
| `tools/` | Cross-platform regression runner (`regress.py`), manual test launchers, integration suites, and quality probes |

## UI Toolkits

| Module | Component | Rendering Modes | Off-Screen Pixel Copies | Per-Frame Allocation |
| --- | --- | --- | --- | --- |
| `vlx-webview-swing` | `swing.BrowserView` / `BrowserPanel` | `OFF_SCREEN` | 1 | Reused buffer |
| `vlx-webview-javafx` | `javafx.BrowserView` | `OFF_SCREEN` | **0** (`PixelBuffer` direct view) | Reused buffer |
| `vlx-webview-swt` | `swt.BrowserView` / `BrowserCanvas` | `OFF_SCREEN`, `HARDWARE_ACCELERATED` | 2 (in-place `CocoaSurface` on macOS) | Reused on macOS |
| `vlx-webview-compose` | `compose.BrowserView` | `OFF_SCREEN` | 2 | Per-frame bitmap |

## Documentation

- **[User & Operations Manual (English)](docs/user-guide.md)** / **[用户与操作手册（简体中文）](docs/user-guide.zh-CN.md)** -- End-to-end guide: building, host discovery, configuration, UI toolkits, JS/DOM/Network/Printing/Extensions APIs, packaging, macOS code signing, and troubleshooting
- **[Control Protocol](docs/control-protocol.md)** -- Binary control-plane protocol specification
- **[Shared Memory Layout](docs/shared-memory-layout.md)** -- Frame buffer layout and lock-free synchronization
- **[GPU Shared Texture & UI Toolkits](docs/gpu-shared-texture-and-ui-toolkits.md)** -- Rendering pipelines across Swing, JavaFX, SWT, and Compose Desktop
- **[Testing Guide](docs/testing.md)** -- Automated regression suites, sandbox verification, and manual test procedures
- **[Native Host Guide](native/host/README.md)** & **[Patched CEF Build Guide](native/host/cef-build/README.md)** -- Native compilation and custom CEF/Chromium patch workflow
- **[Sample Projects](samples/README.md)** -- Standalone Maven applications for all supported toolkits

## License

Licensed under the [Apache License, Version 2.0](LICENSE).
