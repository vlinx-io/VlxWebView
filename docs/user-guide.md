# VlxWebView User & Operations Manual

**English** | [简体中文](user-guide.zh-CN.md)

This manual covers building **VlxWebView** from source, configuring and operating the native Chromium host (`vlxhost`), integrating VlxWebView into Swing, JavaFX, SWT, and Compose Desktop applications, using core browser APIs, packaging and code signing for distribution, running automated tests, and troubleshooting common issues.

> **This project is built with [VelaTerm](https://github.com/vlinx-io/VelaTerm).**

---

## Table of Contents

1. [Prerequisites & Supported Platforms](#1-prerequisites--supported-platforms)
2. [Building from Source](#2-building-from-source)
3. [Host Discovery & Runtime Configuration](#3-host-discovery--runtime-configuration)
4. [Engine, Profiles & Lifecycle Management](#4-engine-profiles--lifecycle-management)
5. [UI Toolkit Integration](#5-ui-toolkit-integration)
6. [Navigation, Events & Browser Settings](#6-navigation-events--browser-settings)
7. [JavaScript Interop & Cross-Process DOM](#7-javascript-interop--cross-process-dom)
8. [Networking, Cookies, Proxy, TLS & Downloads](#8-networking-cookies-proxy-tls--downloads)
9. [Dialogs, Popups, Printing, DevTools, Extensions & Capture](#9-dialogs-popups-printing-devtools-extensions--capture)
10. [Packaging, Code Signing, Testing & Troubleshooting](#10-packaging-code-signing-testing--troubleshooting)

---

## 1. Prerequisites & Supported Platforms

### Software Requirements

| Component | Minimum Requirement | Notes |
| --- | --- | --- |
| JDK | **Java 17+** | `vlx-webview-core` compiles with `--release 17` and has zero third-party dependencies |
| Maven | **3.9+** | Used to build all 5 Java/Kotlin modules and standalone samples |
| CMake & Ninja | CMake 3.21+, Ninja | Required only when building `vlxhost` from source |
| Python | Python 3.9+ | Used by `fetch_cef.py`, `package_native.py`, `cef-build/build.py`, and `tools/regress.py` |
| C++ Toolchain | Xcode (macOS), VS 2022 MSVC (Windows), Clang/GCC + GTK3/X11 dev headers (Linux) | Required only when building `vlxhost` from source |

### Platform Matrix

| Platform | Target Arch | `OFF_SCREEN` Mode | `HARDWARE_ACCELERATED` (SWT) | Chromium Sandbox |
| --- | --- | --- | --- | --- |
| macOS | `arm64`, `x86_64` | Supported | Supported (`IOSurface` + Mach port -> `CALayer`) | Seatbelt sandbox |
| Windows | `x86_64`, `x86`, `arm64` | Supported | Supported (native child `HWND` reparenting) | Official CEF bootstrap + `chrome_elf.dll` |
| Linux | `x86_64`, `arm64` | Supported | Supported (X11 `XReparentWindow`; Wayland via `GDK_BACKEND=x11`) | Unprivileged user/PID/network namespaces + `seccomp` |

---

## 2. Building from Source

### 2.1 Official Prebuilt CEF vs. Patched CEF

VlxWebView locks CEF **`151.3.24+g2384915+chromium-151.0.7922.174`** in [`native/host/cef-build/cef-lock.json`](../native/host/cef-build/cef-lock.json).

- **Official prebuilt CEF (`fetch_cef.sh` / `fetch_cef.py`)**: Downloads in minutes and supports core browsing, DOM, JS interop, networking, custom schemes, PDF printing, multi-profile isolation, downloads, and windowed mode.
- **Patched CEF (`native/host/cef-build/`)**: Applies 7 CEF patches and 4 Chromium patches to additionally enable:
  - Off-screen `<select>` popups on macOS (`0001-osr-mac-internal-select-popup.patch`)
  - Spell checker API & custom dictionary (`0003-spellcheck-api.patch`)
  - Autofill store & suggestions APIs — addresses, credit cards, passwords (`0004`, `0006`, Chromium `0001`, `0003`)
  - Extension manager API (`0005-extension-manager-api.patch`)
  - In-memory off-the-record profile services (`0007`, Chromium `0002`)
  - Windowless folder upload without invisible modal hang (Chromium `0004`)

When running against an official (unpatched) CEF host, calls to patch-only capabilities fail explicitly with `"The current engine does not support this capability"` instead of crashing.

### 2.2 Building the Native Host (`vlxhost`)

#### macOS (`arm64` / `x86_64`)

```bash
cd native/host
./fetch_cef.sh
mkdir -p build && cd build
cmake -G Ninja -DPROJECT_ARCH=arm64 -DCMAKE_BUILD_TYPE=Release ..
ninja vlxhost
```

Output binary: `native/host/build/Release/vlxhost.app/Contents/MacOS/vlxhost` (plus `Contents/Frameworks/libvlxwebview-mac.dylib` used by SWT `HARDWARE_ACCELERATED` mode).

To stage a clean distributable macOS directory (containing `vlxhost.app` and CEF license files):

```bash
native/host/stage_mac.zsh /path/to/staged-mac-host
```

#### Windows (`x86_64`)

Run inside a **Visual Studio 2022 x64 Native Tools Command Prompt**:

```cmd
cd native\host
python fetch_cef.py --target windows64
cmake -S . -B build -G Ninja -DPROJECT_ARCH=x86_64 -DUSE_SANDBOX=ON -DCMAKE_BUILD_TYPE=Release
ninja -C build vlxhost
```

Output directory: `native\host\build\Release\` containing `vlxhost.exe` (bootstrap), `vlxhost.dll`, `libcef.dll`, `chrome_elf.dll`, and CEF resource `.pak`/`.bin` files. Keep the entire `Release` directory together when copying or packaging.

#### Linux (`x86_64` / `arm64`)

```bash
cd native/host
python3 fetch_cef.py --target linux64
cmake -S . -B build -G Ninja -DPROJECT_ARCH=x86_64 -DUSE_SANDBOX=ON -DCMAKE_BUILD_TYPE=Release
ninja -C build vlxhost
```

Output directory: `native/host/build/Release/` containing `vlxhost`, `libcef.so`, and CEF resource files.

#### Requiring Patched CEF at Configure Time

Pass `-DVLX_REQUIRE_PATCHED_CEF=ON` to CMake to fail fast if the installed CEF distribution under `native/host/third_party/` does not include the VlxWebView patches. See [`native/host/cef-build/README.md`](../native/host/cef-build/README.md) for building patched CEF from source (`00-check-env.sh` through `04-install.sh` or `python3 build.py`).

### 2.3 Building & Installing the Java / Kotlin Modules

```bash
cd java
mvn install -DskipTests
```

This builds and installs `0.1.1-SNAPSHOT` artifacts into your local `~/.m2/repository`:

- `io.vlinx.webview:vlx-webview-parent`
- `io.vlinx.webview:vlx-webview-core` (enforced zero third-party dependencies via `maven-enforcer-plugin`)
- `io.vlinx.webview:vlx-webview-swing`
- `io.vlinx.webview:vlx-webview-javafx`
- `io.vlinx.webview:vlx-webview-swt`
- `io.vlinx.webview:vlx-webview-compose`

### 2.4 Packaging Platform Native Binary JARs

To distribute `vlxhost` as a classpath Maven JAR (matching JxBrowser's `jxbrowser-mac-arm` / `-win64` / `-linux64` model), run `native/host/package_native.py`:

```bash
python3 native/host/package_native.py \
  --build-dir native/host/build \
  --version 0.1.1-SNAPSHOT \
  --out /path/to/native-jars
```

This creates a deterministic `.jar` (containing `io/vlinx/webview/native/<platform>/host.tar.gz` and `host.properties` with SHA-256 verification) and matching `.pom`. Install it locally with:

```bash
mvn install:install-file \
  -Dfile=/path/to/native-jars/vlx-webview-mac-arm-0.1.1-SNAPSHOT.jar \
  -DpomFile=/path/to/native-jars/vlx-webview-mac-arm-0.1.1-SNAPSHOT.pom
```

---

## 3. Host Discovery & Runtime Configuration

### Host Binary Resolution Order

When `Engine.newInstance(...)` or `Browser.launch(...)` starts, VlxWebView resolves `vlxhost` in the following order:

1. **Explicit path in code**: `BrowserOptions.builder().hostExecutable(Path)` (standalone browser launches).
2. **System property or environment variable**: `-Dvlxwebview.host=/path/to/vlxhost` or `VLXWEBVIEW_HOST=/path/to/vlxhost`.
3. **Engine `chromiumDir`**: `EngineOptions.newBuilder(...).chromiumDir(Path.of("/path/to/host-dir"))`. If the directory does not yet contain `vlxhost` and a matching platform binary JAR is on the classpath, VlxWebView extracts the bundle into that directory automatically.
4. **Automatic classpath extraction**: If neither a host path nor `chromiumDir` is set, VlxWebView locates the matching platform native JAR on the classpath and extracts it (with inter-process file locking and SHA-256 verification) to `<system-temp>/VlxWebView/<version>`.

You can pre-extract binaries on application startup or provide a custom delivery source (e.g., downloading on demand from your own CDN):

```java
// Pre-extract to the default directory or a custom directory
ChromiumBinaries.deliverToDefaultDirectory();
ChromiumBinaries.deliverTo(Path.of("/opt/myapp/chromium"));

// Custom delivery implementation
ChromiumBinaries.deliverTo(Path.of("/opt/myapp/chromium"), targetDir -> {
    // Populate targetDir with vlxhost bundle
});
```

### Runtime Directory & Socket Paths

Control sockets, shared-memory frame buffers, and temporary instance data default to `~/Temp/vlx-webview`. For packaged desktop applications, set an application-specific cache directory:

```bash
java -Dvlxwebview.runtimeDir="$HOME/Library/Caches/MyApp/webview" ...
```

Unix domain sockets have a 104-byte path limit on macOS (108 bytes on Linux). If the configured runtime directory produces a socket path that exceeds this limit, VlxWebView automatically falls back to a shorter path under the system temporary directory.

### Configuration Reference

| System Property | Environment Variable | Purpose |
| --- | --- | --- |
| `vlxwebview.host` | `VLXWEBVIEW_HOST` | Explicit path to the `vlxhost` executable |
| `vlxwebview.runtimeDir` | `VLXWEBVIEW_RUNTIME_DIR` | Base directory for control sockets, shared-memory frames, and temp caches |
| `vlxwebview.swt.reuseImage` | -- | Set to `false` to disable macOS `CocoaSurface` in-place bitmap reuse in SWT off-screen mode |
| `vlxwebview.sandboxUnsupportedHost` | -- | Optional path to a restricted host used by `SandboxAcceptance` |

---

## 4. Engine, Profiles & Lifecycle Management

### Creating an Engine

An `Engine` manages one native `vlxhost` process that can host multiple `Profile`s and multiple `Browser` instances:

```java
EngineOptions options = EngineOptions.newBuilder(RenderingMode.OFF_SCREEN)
        .userDataDir(Path.of(System.getProperty("user.home"), ".my-app", "chromium-data"))
        .language(Language.ENGLISH_US)
        .userAgent("MyApp/1.0")
        .remoteDebuggingPort(19222)           // Optional DevTools debugging port (use non-default port)
        .diskCacheSize(128L * 1024 * 1024)    // 128 MiB cache cap
        .timeZone(ZoneId.of("UTC"))
        .enableAutoplay()
        .addSwitch("--enable-logging=stderr")
        .build();

Engine engine = Engine.newInstance(options);
Browser browser = engine.newBrowser();
```

Key `EngineOptions.Builder` flags:

- `.userDataDir(Path)` — Persistent storage directory for cookies, `localStorage`, IndexedDB, cache, extensions, and autofill. If omitted, a temporary directory is created and deleted on `engine.close()`. Two live engines cannot share the same `userDataDir`.
- `.enableIncognito()` — Starts the engine in incognito mode (nothing written to disk).
- `.disableSandbox()` — Disables the Chromium sandbox (enabled by default).
- `.disableGpu()` — Disables hardware GPU acceleration.
- `.disableWebSecurity()` / `.allowFileAccessFromFiles()` — Relaxes same-origin checks for specialized local tools.
- `.addScheme(Scheme.of("app"), interceptCallback)` — Registers a custom URL scheme handler.
- `.passwordStore(PasswordStore.BASIC)` — Controls OS keychain integration on Linux/macOS.

### Multi-Profile Isolation

A single `Engine` supports multiple isolated profiles sharing one host process:

```java
Profiles profiles = engine.profiles();
Profile defaultProfile = profiles.defaultProfile();
Profile workProfile = profiles.newProfile("work");            // Persistent isolated profile
Profile tempProfile = profiles.newIncognitoProfile("temp");   // In-memory incognito profile

Browser workBrowser = workProfile.newBrowser();
Browser tempBrowser = tempProfile.newBrowser();

// Profile-scoped services work even before any Browser is created on that Profile
workProfile.cookieStore().set(Cookie.newBuilder("example.com")
        .name("session")
        .value("abc")
        .path("/")
        .build());
workProfile.proxy().config(CustomProxyConfig.newInstance("http=127.0.0.1:18888", "<local>"));

// Close all browsers on a profile before deleting it
workBrowser.close();
profiles.delete(workProfile);
```

### Engine Events & Clean Shutdown

Subscribe to lifecycle events and always close `Engine` off the UI thread when your application exits:

```java
engine.on(EngineCrashed.class, event ->
        System.err.println("Host process crashed, exitCode=" + event.exitCode()));
engine.on(EngineClosed.class, event ->
        System.out.println("Engine closed"));

// Shutdown sequence: close views on UI thread, then close engine on a worker thread
engine.close();
```

---

## 5. UI Toolkit Integration

### Choosing a Rendering Mode

- **`RenderingMode.OFF_SCREEN`**: Supported on **all four UI toolkits** (Swing, JavaFX, SWT, Compose Desktop). Chromium renders frames into shared memory and Java draws them inside the component. Supports transparent backgrounds, overlapping UI controls, and zero JNI.
- **`RenderingMode.HARDWARE_ACCELERATED`**: Supported on **SWT** across Windows, Linux (X11), and macOS:
  - Windows / Linux (X11): Native Chromium child window is embedded directly inside `BrowserView` for full native GPU compositing. On Linux Wayland desktops, start the JVM with `GDK_BACKEND=x11` so GTK/SWT and Chromium share XWayland.
  - macOS: Chromium shares GPU `IOSurface` frames over Mach ports into `libvlxwebview-mac.dylib`'s `CALayer`, cutting 60 fps animation CPU usage by ~60% compared to software blitting.

```java
// SWT windowed / hardware-accelerated mode
Engine engine = Engine.newInstance(EngineOptions.newBuilder(RenderingMode.HARDWARE_ACCELERATED).build());
Browser browser = engine.newBrowser();
io.vlinx.webview.swt.BrowserView view = io.vlinx.webview.swt.BrowserView.newInstance(shell, browser);
```

### Toolkit Embedding Patterns

#### Swing (`vlx-webview-swing`)

```java
import io.vlinx.webview.swing.BrowserView;

// Create BrowserView on the AWT Event Dispatch Thread
SwingUtilities.invokeLater(() -> {
    BrowserView view = BrowserView.newInstance(browser);
    frame.add(view, BorderLayout.CENTER);
    // On window close: view.close(); then engine.close() on a background thread
});
```

Swing installs default `JOptionPane` / `JFileChooser` / `JPopupMenu` callbacks automatically. See `samples/swing-browser/src/main/java/samples/NativeDialogs.java` for switching file pickers to native OS dialogs.

#### JavaFX (`vlx-webview-javafx`)

```java
import io.vlinx.webview.javafx.BrowserView;

// Inside Application.start(Stage stage):
BrowserView view = BrowserView.newInstance(browser);
BorderPane root = new BorderPane(view);
stage.setScene(new Scene(root, 1200, 800));
// Inside Application.stop(): view.close(); engine.close();
```

JavaFX uses a zero-copy `PixelBuffer` view over the shared-memory frame buffer and native OS `FileChooser` / `DirectoryChooser` dialogs by default.

#### SWT (`vlx-webview-swt`)

```java
import io.vlinx.webview.swt.BrowserView;

Display display = new Display();
Shell shell = new Shell(display);
shell.setLayout(new GridLayout(1, false));
BrowserView view = BrowserView.newInstance(shell, browser);
view.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
// Launch on macOS with: -XstartOnFirstThread
```

#### Compose Desktop (`vlx-webview-compose`, Kotlin)

```kotlin
import io.vlinx.webview.compose.BrowserView

Window(onCloseRequest = { /* close engine off UI thread, then exitApplication() */ }) {
    BrowserView(browser, Modifier.fillMaxSize())
}
```

### Threading Rules (Important)

- **Browser events and callbacks run off the UI thread.** Always marshal UI updates back to the toolkit thread (`SwingUtilities.invokeLater`, `Platform.runLater`, `display.asyncExec`, or `EventQueue.invokeLater`).
- **Avoid blocking UI threads on slow synchronous calls.** Use the asynchronous callback overloads (`frame.executeJavaScript(script, callback)` or `*Async()` methods) when triggered from button clicks or event listeners.
- **Do not call synchronous `Browser`/`Engine` methods from the control-channel reader thread or inside synchronous browser event listeners.** VlxWebView detects this and throws `IllegalStateException` immediately to prevent deadlocks.

---

## 6. Navigation, Events & Browser Settings

### Navigation & History

```java
Navigation nav = browser.navigation();

// Asynchronous or blocking navigation
nav.loadUrl("https://example.com");
nav.loadUrlAndWait("https://example.com", Duration.ofSeconds(15));

// POST navigation with FormData and extra headers
LoadUrlParams params = LoadUrlParams.newBuilder("https://example.com/submit")
        .uploadData(FormData.newBuilder()
                .addPair(FormData.Pair.of("user", "alice"))
                .build())
        .addExtraHeader(HttpHeader.of("X-App", "vlx-webview"))
        .build();
nav.loadUrl(params);

// History operations
if (nav.canGoBack()) nav.goBack();
if (nav.canGoForward()) nav.goForward();
nav.reload();
nav.reloadAndCheckForRepost();
List<NavigationEntry> entries = nav.entries();
nav.goToIndex(0);
```

### Navigation Interception & Error Pages

```java
// Block or allow navigations before they start
browser.set(StartNavigationCallback.class, params ->
        params.url().startsWith("https://")
                ? StartNavigationCallback.Response.start()
                : StartNavigationCallback.Response.ignore());

// Custom network error page
browser.set(ShowNetErrorPageCallback.class, params ->
        ShowNetErrorPageCallback.Response.show(
                "<html><body><h1>Offline</h1><p>" + params.error() + "</p></body></html>"));

// Custom HTTP error page (empty-body 4xx/5xx responses)
browser.set(ShowHttpErrorPageCallback.class, params ->
        ShowHttpErrorPageCallback.Response.show(
                "<html><body><h1>HTTP " + params.httpStatus().value() + "</h1></body></html>"));
```

### Page & Browser Events

```java
Subscription sub = browser.on(TitleChanged.class, e -> System.out.println("Title: " + e.title()));
browser.on(ConsoleMessageReceived.class, e ->
        System.out.println("[" + e.consoleMessage().level() + "] " + e.consoleMessage().message()));
browser.on(RenderProcessTerminated.class, e ->
        System.err.println("Renderer terminated: " + e.status() + " exitCode=" + e.exitCode()));
browser.on(BrowserClosed.class, e -> System.out.println("Browser closed"));

// Unsubscribe when no longer needed
sub.unsubscribe();
```

### Runtime Browser Settings

```java
BrowserSettings settings = browser.settings();
settings.enableJavaScript();
settings.enableImages();
settings.enableLocalStorage();
settings.enableTransparentBackground();
settings.hideScrollbars();
settings.defaultFontSize(16);
settings.webRtcIpHandlingPolicy(WebRtcIpHandlingPolicy.DISABLE_NON_PROXIED_UDP);
```

---

## 7. JavaScript Interop & Cross-Process DOM

### Executing JavaScript from Java

```java
Frame mainFrame = browser.mainFrame().orElseThrow();

// Synchronous (call from a background thread)
String title = mainFrame.executeJavaScript("document.title");

// Asynchronous (safe on UI threads)
mainFrame.<String>executeJavaScript("document.title", result ->
        System.out.println("Title = " + result));
```

### Calling Java from JavaScript (`@JsAccessible` & `JsFunctionCallback`)

Annotate classes or methods with `@JsAccessible` and attach an instance to `window`. JavaScript calls into injected Java objects execute **synchronously** (matching JxBrowser):

```java
public final class AppBridge {
    @JsAccessible
    public String greet(String name) {
        return "Hello, " + name;
    }
}

JsObject window = mainFrame.executeJavaScript("window");
window.putProperty("app", new AppBridge());

// You can also bind a lambda via JsFunctionCallback
window.putProperty("add", (JsFunctionCallback) args ->
        ((Number) args[0]).doubleValue() + ((Number) args[1]).doubleValue());

// In page JavaScript:
//   const msg = window.app.greet("World");  // "Hello, World"
//   const sum = window.add(2, 3);           // 5
```

> **Note:** While the page is suspended inside a synchronous JS-to-Java callback, do not synchronously read properties from a passed `JsObject` on the same callback thread (doing so throws `IllegalStateException`); inspect it asynchronously after returning if needed.

### Working with JS Collections & Promises

JavaScript objects, arrays, maps, sets, functions, array buffers, and promises map to live handles (`JsObject`, `JsArray`, `JsMap`, `JsSet`, `JsFunction`, `JsArrayBuffer`, `JsPromise`):

```java
JsPromise promise = mainFrame.executeJavaScript("Promise.resolve(42)");
promise.then(value -> System.out.println("Resolved: " + value));
```

### Cross-Process DOM & Events

```java
Document doc = browser.mainFrame().flatMap(Frame::document).orElseThrow();

// Query, read, and mutate elements
doc.findElementById("username").ifPresent(el -> {
    if (el instanceof InputElement input) {
        input.value("alice");
    }
});

// Set files on <input type="file"> programmatically
doc.findElementById("upload").ifPresent(el -> {
    if (el instanceof InputElement input) {
        input.file("/path/to/report.pdf");
    }
});

// Register a DOM event listener with registration-time preventDefault
doc.findElementById("submit-btn").ifPresent(btn ->
        btn.addEventListener(EventType.CLICK,
                event -> System.out.println("Clicked!"),
                EventOptions.builder().preventDefault(true).build()));

// Execute Blink editor commands on the focused frame
mainFrame.execute(EditorCommand.selectAll());
```

---

## 8. Networking, Cookies, Proxy, TLS & Downloads

### Cookies, HTTP Cache & HTTP Authentication

```java
CookieStore cookies = engine.cookieStore();
cookies.set(Cookie.newBuilder("example.com")
        .name("theme")
        .value("dark")
        .path("/")
        .secure()
        .httpOnly()
        .sameSite(Cookie.SameSite.LAX_MODE)
        .build());
cookies.persist();

// Clear HTTP cache and HTTP auth credentials cache
engine.httpCache().clear();
engine.httpAuthCache().clear();

// Handle HTTP Basic 401/407 authentication
engine.network().set(AuthenticateCallback.class, (params, tell) ->
        tell.authenticate("username", "password"));
```

### Request Interception, Upload Rewriting & Custom Schemes

```java
Network network = engine.network();

// Redirect or cancel requests before they leave Chromium
network.set(BeforeUrlRequestCallback.class, params -> {
    if (params.urlRequest().url().contains("tracker.example")) {
        return BeforeUrlRequestCallback.Response.cancel();
    }
    return BeforeUrlRequestCallback.Response.proceed();
});

// Modify request headers before transaction starts
network.set(BeforeStartTransactionCallback.class, params -> {
    List<HttpHeader> headers = new ArrayList<>(params.httpHeaders());
    headers.add(HttpHeader.of("X-Client", "VlxWebView"));
    return BeforeStartTransactionCallback.Response.override(headers);
});

// Observe response bytes
network.on(ResponseBytesReceived.class, event ->
        System.out.println(event.urlRequest().url() + " -> " + event.data().length + " bytes"));
```

Streaming custom URL scheme handler (`EngineOptions.Builder.addScheme`):

```java
EngineOptions opts = EngineOptions.newBuilder(RenderingMode.OFF_SCREEN)
        .addScheme(Scheme.of("app"), params -> {
            UrlRequestJob job = params.newUrlRequestJob(
                    UrlRequestJob.Options.newBuilder(HttpStatus.OK)
                            .addHttpHeader(HttpHeader.of("Content-Type", "text/html; charset=utf-8"))
                            .build());
            job.write("<h1>Served from Java</h1>".getBytes(StandardCharsets.UTF_8));
            job.complete();
            return InterceptUrlRequestCallback.Response.intercept(job);
        })
        .build();
```

### Proxy Configuration

```java
Proxy proxy = engine.proxy();
proxy.config(CustomProxyConfig.newInstance("http=127.0.0.1:18888;https=127.0.0.1:18888", "<local>"));
proxy.config(UrlProxyConfig.newInstance("http://127.0.0.1:18889/proxy.pac"));
proxy.config(DirectProxyConfig.newInstance());
proxy.config(SystemProxyConfig.newInstance());
proxy.config(AutoDetectProxyConfig.newInstance());
```

### TLS Certificate Errors & Downloads

```java
// Allow, deny (show error page), or cancel on certificate errors
engine.network().set(CertificateErrorCallback.class, (params, tell) -> {
    if (params.url().startsWith("https://localhost")) {
        tell.allow();
    } else {
        tell.deny();
    }
});

// Control file downloads and track progress
browser.set(StartDownloadCallback.class, (params, tell) -> {
    Path dest = Path.of("/tmp", params.download().target().suggestedFileName());
    params.download().on(DownloadUpdated.class, u ->
            System.out.println("Downloaded " + u.receivedBytes() + " bytes"));
    params.download().on(DownloadFinished.class, f ->
            System.out.println("Saved to " + dest));
    tell.download(dest);
});
```

---

## 9. Dialogs, Popups, Printing, DevTools, Extensions & Capture

### JavaScript Dialogs, File Pickers, Color Picker & External Apps

All browser callbacks follow the `browser.set(XxxCallback.class, ...)` pattern (UI modules install sensible defaults automatically; your explicit callback takes precedence):

- **JS dialogs**: `AlertCallback`, `ConfirmCallback`, `PromptCallback`, `BeforeUnloadCallback`, `BeforeFormRepostCallback`
- **File pickers**: `OpenFileCallback`, `OpenFilesCallback`, `OpenFolderCallback`, `SaveFileCallback`
- **Color picker**: `SelectColorCallback`
- **External protocols**: `OpenExternalAppCallback`
- **Context menu**: `ShowContextMenuCallback`
- **CSS injection**: `InjectCssCallback` (injects a low-priority constructable stylesheet at document start)

### Popup Windows (`window.open`)

```java
browser.set(CreatePopupCallback.class, params ->
        CreatePopupCallback.Response.create());

browser.set(OpenPopupCallback.class, params -> {
    Browser popup = params.popupBrowser();
    // Embed popup in a new window with initial size params.initialBounds()
    return OpenPopupCallback.Response.proceed();
});
```

### Printing to PDF & Built-In PDF Viewer

```java
// Triggered by window.print() or browser.mainFrame().ifPresent(Frame::print)
browser.set(PrintCallback.class, (params, tell) -> tell.print());
browser.set(PrintHtmlCallback.class, (params, tell) -> {
    PdfPrinter<PdfPrinter.HtmlSettings> pdf = params.printers().pdfPrinter();
    PrintJob<PdfPrinter.HtmlSettings> job = pdf.printJob();
    job.settings()
            .pdfFilePath(Path.of("/tmp/page.pdf"))
            .paperSize(PaperSize.ISO_A4)
            .orientation(Orientation.PORTRAIT)
            .enablePrintingBackgrounds()
            .apply();
    tell.proceed(pdf);
});

// Toggle built-in PDF viewer (when disabled, navigating to a PDF triggers a download)
engine.plugins().settings().disablePdfViewer();
```

### DevTools & Chrome DevTools Protocol

```java
// Access remote debugging URL (when remoteDebuggingPort is configured in EngineOptions)
browser.devTools().remoteDebuggingUrl().ifPresent(System.out::println);

// Open or close the DevTools window
browser.devTools().show();
browser.devTools().hide();
```

### Extensions, Spell Check, Autofill & Screen Capture

- **Unpacked Chrome Extensions** *(requires patched CEF)*:

  ```java
  Extension ext = engine.profiles().defaultProfile().extensions()
          .install(Path.of("/path/to/unpacked-extension"));
  ```

- **Spell Checker**:

  ```java
  browser.spellChecker().enable();
  ```

- **Autofill Stores** *(requires patched CEF)*: `profile.userDataProfiles()`, `profile.creditCards()`, and `profile.passwordStore()` provide synchronous add/list/remove/clear operations that persist across restarts when `userDataDir` is set.
- **Screen & Window Capture**: Use `browser.screenCapture()` to enumerate available screens/windows and respond to `navigator.mediaDevices.getDisplayMedia(...)` requests. On macOS, grant **Screen Recording** permission in System Settings.

---

## 10. Packaging, Code Signing, Testing & Troubleshooting

### Running the Sample Applications

After installing the Java modules (`cd java && mvn install -DskipTests`) and either installing your platform native JAR or building `native/host`:

```bash
cd samples/swing-browser
mvn compile exec:exec -Dexec.args="https://example.com"
```

If using a local `vlxhost` build without a packaged native JAR, pass `-Dvlxwebview.host=/path/to/vlxhost` (configured via JVM arguments in your launcher or `pom.xml`). Repeat with `javafx-browser`, `swt-browser`, `jface-browser`, or `compose-browser`.

### Running Automated Verification & Regressions

1. **Static Preflight Check** (verifies Java/C++ protocol constant parity, zero-dependency core, and CEF patch SHA-256 hashes):

   ```bash
   python3 tools/quality/run.py preflight --output target/quality/preflight-check
   ```

2. **Cross-Platform Full Regression Runner** (`tools/regress.py`):

   ```bash
   # macOS (add --patched when running against a patched CEF host)
   JAVA_HOME=/path/to/jdk17 python3 tools/regress.py --patched

   # Linux headless X11
   LANG=C.UTF-8 LANGUAGE=en_US:en xvfb-run -a -s "-screen 0 1600x1000x24" \
     python3 tools/regress.py --java-home /path/to/jdk17 --patched

   # Run a specific subset
   python3 tools/regress.py --java-home /path/to/jdk17 --only NavigationAcceptance,CookieStoreAcceptance
   ```

   See [`docs/testing.md`](testing.md) for Windows console-session execution, sandbox failure acceptance tests, and manual testing instructions.

### macOS Bundling & Code Signing Checklist

- `vlxhost` disables Chromium's `MacAppCodeSignClone` feature so it does not leave helper clones under `$TMPDIR/../X/`.
- `vlxhost.app` can be placed inside an outer application bundle (for example `MyApp.app/Contents/app/webview/vlxhost.app`); the host resolves CEF's `main_bundle_path` and `framework_dir_path` relative to its own bundle.
- **Never run `codesign --deep`.** Sign strictly from the inside out:
  1. All helper `.app` bundles under `vlxhost.app/Contents/Frameworks/`
  2. `Chromium Embedded Framework.framework`
  3. `vlxhost.app/Contents/Frameworks/libvlxwebview-mac.dylib` (used by SWT `HARDWARE_ACCELERATED` mode)
  4. `vlxhost.app` itself
  5. Your outer `.app` bundle
- If your outer Java launcher uses **Hardened Runtime**, sign `libvlxwebview-mac.dylib` with the **same Team ID** as the JVM, or grant the `com.apple.security.cs.disable-library-validation` entitlement to the JVM launcher.

### Troubleshooting

| Symptom | Cause & Fix |
| --- | --- |
| `MissingDependencyException: Host executable not found` | Set `-Dvlxwebview.host=/path/to/vlxhost`, configure `EngineOptions.chromiumDir(...)`, or include the matching platform native JAR (`vlx-webview-mac-arm`, `-win64`, `-linux64`) on the classpath. |
| Sandbox startup error on Linux | Ensure unprivileged user namespaces are enabled (`kernel.unprivileged_userns_clone=1` or non-restricted AppArmor profile for your host binary), or call `EngineOptions.newBuilder(...).disableSandbox()` for constrained containers. |
| SWT hangs or crashes at startup on macOS | Add `-XstartOnFirstThread` to the JVM arguments. |
| SWT `HARDWARE_ACCELERATED` fails on Linux Wayland | Launch the JVM with `GDK_BACKEND=x11` so SWT and Chromium embed via XWayland. |
| `"The current engine does not support this capability"` | You are running against an official prebuilt CEF binary; build and install the patched CEF distribution via `native/host/cef-build/` to enable autofill stores, spell check APIs, extensions, and macOS off-screen `<select>` popups. |
| `IllegalStateException` on synchronous calls inside an event handler | Do not invoke blocking `Browser`/`Engine` methods from the control-channel reader thread or synchronous event callbacks; dispatch to an executor thread or use the `*Async()` / callback overloads. |
| Inspecting native crashes or startup failures | Check `<instance-directory>/host.log` (path is included in `EngineInitializationException` messages). |
