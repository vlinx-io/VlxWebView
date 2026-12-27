# VlxWebView Native Host (`native/host`)

`vlxhost` is the out-of-process C++/Objective-C++ Chromium host executable for **VlxWebView**. It embeds the Chromium Embedded Framework (CEF), manages browser lifecycles, profiles, off-screen frame buffers, GPU shared textures, DOM/JavaScript bridges, network interception, and platform sandboxing, and communicates with the pure-Java client (`vlx-webview-core`) over a Unix domain socket control channel and memory-mapped frame regions.

For wire-level specifications and test execution instructions, see:

* [Control-Plane Protocol](../../docs/control-protocol.md)
* [Shared Memory Layout](../../docs/shared-memory-layout.md)
* [GPU Shared Texture and UI Toolkits](../../docs/gpu-shared-texture-and-ui-toolkits.md)
* [Testing Guide](../../docs/testing.md)

## Supported Targets and Build Instructions

`CMakeLists.txt` supports seven target platforms (`windows32`, `windows64`, `windowsarm64`, `macosx64`, `macosarm64`, `linux64`, `linuxarm64`) pinned by [`cef-build/cef-lock.json`](cef-build/cef-lock.json).

### 1. Prepare a CEF Distribution

Download and verify the locked official prebuilt CEF package for your platform (or install a custom patched build from [`cef-build/`](cef-build/README.md)):

```sh
./fetch_cef.sh
# Inspect locked metadata or verify an existing installation:
./fetch_cef.sh macosarm64 --describe
./fetch_cef.sh macosarm64 --verify-only
```

`fetch_cef.sh` invokes `fetch_cef.py`, verifies the upstream archive SHA-1 and byte size, extracts it into `third_party/cef_binary_<version>_<target>`, checks binary headers and sandbox files, and writes `VLX_DISTRIBUTION.json`. Official prebuilt packages allow building and running the core host; extended patched capabilities (autofill CRUD storage, spell-checker configuration, Chrome extensions, and macOS off-screen `<select>` popups) require the patched CEF build produced via [`cef-build/build.py`](cef-build/README.md) (pass `-DVLX_REQUIRE_PATCHED_CEF=ON` to CMake to enforce a patched distribution).

### 2. Build `vlxhost`

**macOS (`arm64` or `x86_64`, requires CMake 3.21+, Ninja, and Xcode):**

```sh
mkdir -p build && cd build
cmake -G Ninja -DPROJECT_ARCH=arm64 -DCMAKE_BUILD_TYPE=Release ..
nice -n 19 ninja -j2 vlxhost
```

Output: `build/Release/vlxhost.app` (plus `engine-version.properties` inside `Contents/Resources/`).

**Windows (`x86`, `x86_64`, or `arm64`, inside the matching Visual Studio developer prompt):**

```bat
mkdir build && cd build
cmake -G Ninja -DPROJECT_ARCH=x86_64 -DUSE_SANDBOX=ON -DCMAKE_BUILD_TYPE=Release ..
ninja -j2 vlxhost
```

Output: `build/Release/vlxhost.exe` (official CEF sandbox bootstrap), `vlxhost.dll`, `libcef.dll`, `chrome_elf.dll`, resources, and `engine-version.properties`.

**Linux (`x86_64` or `arm64`):**

```sh
mkdir -p build && cd build
cmake -G Ninja -DPROJECT_ARCH=x86_64 -DUSE_SANDBOX=ON -DCMAKE_BUILD_TYPE=Release ..
nice -n 19 ninja -j2 vlxhost
```

Output: `build/Release/vlxhost` (with `$ORIGIN` RPATH) alongside `libcef.so`, resource files, and `engine-version.properties`.

### Bundle Layout Across Operating Systems

* **macOS:** Produces the main `vlxhost.app` bundle and five helper app bundles under `vlxhost.app/Contents/Frameworks/` (`vlxhost Helper.app`, `GPU`, `Plugin`, `Renderer`, and `Alerts`), generated from `mac/helper-Info.plist.in` with `LSUIElement = 1` so helper processes never appear in the Dock. All `.pak` files, `icudtl.dat`, V8 snapshots, `.lproj` locales, ANGLE libraries, and `libcef_sandbox.dylib` reside inside `Chromium Embedded Framework.framework`. Helper bundle copy steps are attached to each helper target's own `POST_BUILD` rule (rather than `vlxhost`) so modifying renderer-only sources such as `render_app.cc` or `dom_runtime.cc` always refreshes the embedded helper bundle, and a post-build step repairs directory symlinks left by `COPY_MAC_FRAMEWORK` so `codesign --verify --strict` succeeds cleanly. On macOS, CMake also builds `libvlxwebview-mac.dylib` (`src/mac_layer_jni.mm`) into `Contents/Frameworks/` for `HARDWARE_ACCELERATED` mode (`CALayer` / `IOSurface` attachment).
* **Windows:** Browser and helper processes share the entry point (`src/main_win.cc`). With `USE_SANDBOX=ON`, `vlxhost` compiles as a shared library (`vlxhost.dll`) exporting `RunWinMain`, loaded by the matching CEF `bootstrap.exe` renamed to `vlxhost.exe`, with LPAC read/execute ACLs applied via `SET_LPAC_ACLS`.
* **Linux:** Browser and renderer sources compile into a single `vlxhost` executable (`src/main_linux.cc`), linked against `Xrandr` for per-monitor display capture enumeration.

## Rendering, Viewport Resizing, HiDPI, and Popups

### Shared-Memory Frame Pipeline and Resize Negotiation

In `OFF_SCREEN` mode, `CefRenderHandler::OnPaint` writes BGRA pixels into memory-mapped files (`frame-<seq>.shm`) formatted per [Shared Memory Layout](../../docs/shared-memory-layout.md), writing pixel data and dimensions before incrementing the sequence counter. Default browser background color is opaque white so pages without an explicit CSS background do not render transparent alpha.

When the viewport size or display scale changes, Java debounces rapid drag events (100 ms) and sends `0x0005 RESIZE` (logical width, logical height, scale factor in milli-units). Rather than calling `ftruncate` in place -- which could cause `SIGBUS` if Java is concurrently reading the mapped buffer -- `vlxhost` creates a fresh `frame-<seq>.shm` file with `O_EXCL`, switches output to it, replies with `0x0103 RESIZED` (see [Control-Plane Protocol](../../docs/control-protocol.md)), and triggers CEF invalidation. Java unlinks the retired shared-memory file once it remaps to the new buffer.

### HiDPI Scaling and Logical Coordinates

Because off-screen browsers lack a native window, CEF cannot query monitor scaling directly. Java detects the display scale factor (e.g., `2.0` on Retina) and reports it to `vlxhost`, which populates `device_scale_factor` in `CefRenderHandler::GetScreenInfo`. A `1280x800` logical viewport at `2x` scale renders sharp `2560x1600` physical frames (`16 + 2560 * 1600 * 4` bytes).

Mouse and popup coordinates in CEF remain in **device-independent logical pixels (DIP)** regardless of `device_scale_factor`. Java toolkit mouse coordinates (also in logical pixels) map 1:1 without multiplying by the display scale; coordinate scaling is only applied transiently during the 100 ms resize debounce window while the previous frame is stretched.

### Off-Screen Popups (`<select>` and Date Pickers)

Chromium renders dropdowns and date pickers as a separate popup layer rather than compositing them into `PET_VIEW`:

* Position arrives via `OnPopupSize` (logical DIP coordinates, preserved unclamped so hit-testing matches CEF's internal popup geometry), visibility via `OnPopupShow`, and pixels via `OnPaint(PET_POPUP)` into a dedicated `popup-<seq>.shm` buffer sized from the exact pixel dimensions delivered by `OnPaint`.
* `GetRootScreenRect` and `GetScreenPoint` must be implemented on `CefRenderHandler` (mapping the off-screen viewport itself as the screen bounds); omitting them prevents Chromium from creating popup widgets at all.
* Because `OnPopupShow(true)` fires before `OnPopupSize` and before the first `PET_POPUP` frame arrives, UI toolkits wait until visibility, bounds, and valid pixels are all present before compositing, and re-overlay the popup buffer on every main-frame repaint.
* On macOS, Chromium defaults `<select>` menus to native `NSMenu` (`ExternalPopupMenu`), which fails without an `NSView`. Patch `cef/0001-osr-mac-internal-select-popup.patch` sets `should_disable_external_popups = true` for windowless browsers on macOS so Blink renders `<select>` through its internal `WebPagePopup`.

### GPU Shared Texture and Windowed Mode

Passing `--vlx-shared-texture` switches frame output from `OnPaint` to `OnAcceleratedPaint`. On macOS, CEF delivers a pooled `IOSurface` per frame; `vlxhost` blits each frame via Metal into a triple-buffered ring of host-owned `IOSurface` allocations (preventing read/write races after CEF recycles its pooled surface) and coordinates surface IDs via `--vlx-gpu-handoff-path=<file>` or Mach port handoff (`WINDOW_ATTACH`, opcode `0x004C`) in `HARDWARE_ACCELERATED` mode. `--vlx-frame-rate=<1..240>` configures `CefBrowserSettings::windowless_frame_rate` (default `30`) for both CPU and GPU paths. See [GPU Shared Texture and UI Toolkits](../../docs/gpu-shared-texture-and-ui-toolkits.md) for details.

## Input, Focus, Keyboard, and IME

All control-channel messages are parsed on the socket reader thread and posted onto CEF's UI thread via `CefPostTask(TID_UI, ...)` because `CefBrowserHost` methods are not thread-safe (pass `--vlx-trace-input` to log event arrival and UI-thread dispatch timestamps).

### Focus and Key Event Translation

* **Explicit focus forwarding:** Windowless browsers default to unfocused and silently drop key events unless `CefBrowserHost::SetFocus` is called. Java forwards both focus-gained and focus-lost transitions via `0x000A FOCUS` so text carets stop blinking when focus leaves the component, and disables toolkit Tab traversal on the browser widget so `Tab` reaches web content.
* **Three-phase key events and macOS `NSEvent` synthesis:** Full keystrokes emit `RAWKEYDOWN`, `CHAR`, and `KEYUP`. On Windows and Linux, `windows_key_code` drives key resolution (`WindowsKeyCodes` remaps colliding Java virtual key codes such as period `0x2E` vs `VK_DELETE` and minus `0x2D` vs `VK_INSERT`). On macOS, CEF ignores `windows_key_code` and synthesizes an `NSEvent` from `native_key_code`, `character`, and `unmodified_character`:
  * Passing `0` for `native_key_code` maps to physical ANSI key `0` (`KeyA`), breaking Backspace, arrows, Tab, and Command shortcuts; `NativeKeyCodes` maps physical ANSI scan codes and falls back to `0xFFFF` for unknown keys.
  * Leaving both `character` and `unmodified_character` as `0` causes CEF to classify the event as `NSEventTypeFlagsChanged` (modifier state change) rather than a key press; only true modifier keys pass `0`, while non-printable navigation keys supply their macOS private-use Unicode values (e.g., `0xF700` range for arrows).
* **macOS editing shortcuts:** Blink intentionally delegates `Cmd+A/C/V/X/Z` to the AppKit responder chain (`NSResponder`), which does not exist in off-screen mode. `vlxhost` handles unhandled Command shortcuts in `CefKeyboardHandler::OnKeyEvent` (after `OnPreKeyEvent` and page JavaScript, preserving page `preventDefault()` handlers) and invokes `SelectAll`, `Copy`, `Paste`, `Cut`, or `Undo` on the focused `CefFrame`.

### Input Method Editor (IME)

IME composition maps toolkit input-method events onto four control messages (`0x000B`..`0x000E`) invoking `ImeSetComposition`, `ImeCommitText`, `ImeFinishComposingText`, and `ImeCancelComposition`. When a single toolkit event carries both committed text and a new pre-edit string, committed text is always dispatched before updating the composition string so committing does not clear the new pre-edit text.

Candidate window positioning follows a four-step round-trip: `CefRenderHandler::OnImeCompositionRangeChanged` reports caret bounds in logical viewport DIPs -> `vlxhost` emits event `0x0206` -> the Java UI component converts viewport DIPs to screen DIPs -> the OS input method positions its candidate popup beside the active caret.

## JavaScript Bridge and DevTools

Because V8 exists exclusively inside renderer processes (`CefV8Context`, `CefV8Value`, `CefV8Handler`), script evaluation and Java-JS interop span two IPC hops: Java <-> `vlxhost` browser process (`src/js_service.cc`, tracking pending evaluations, frame callbacks, and handle ownership) and browser process <-> renderer process (`src/render_app.cc`, running inside the Renderer helper on macOS) via `CefProcessMessage`.

* **Object handles and lifecycle:** Primitive values (`Number`, `String`, `Boolean`, `null`, `undefined`) cross by value; JavaScript objects, arrays, functions, and dates remain in a per-context renderer handle table, returning a 64-bit handle ID (salted in its upper 32 bits with the renderer process/child identity so cross-site process swaps never collide) plus a snapshot. Handles are freed explicitly via `vlx.js.release` or reclaimed in bulk when `OnContextReleased` fires on navigation or frame teardown. Arguments passed from page JS into Java callbacks do not allocate persistent handles unless explicitly retained.
* **Proxy injection:** On every `OnContextCreated` (including main frames, iframes, and post-navigation contexts), `render_app.cc` injects a `Proxy` object under the configured `--vlx-js-object` name (propagated to child processes via `OnBeforeChildProcessLaunch`). Accessing any method name (excluding `then`, `catch`, and `toString` so the proxy is never treated as a `Promise` thenable) invokes Java asynchronously and returns a `Promise`. Using a `Proxy` avoids synchronizing dynamic Java method registrations across renderer process swaps.
* **Remote debugging / DevTools:** When DevTools remote debugging is enabled (`BrowserOptions.devTools(true)` or an explicit high port `>= 10000`), `vlxhost` reads the actual bound port and browser WebSocket endpoint from `DevToolsActivePort` inside the cache directory on CEF's file thread without blocking the UI thread, alongside direct CDP execution via `DEVTOOLS_CALL`.

## Cross-Process DOM Service

`CefDOMDocument` and `CefDOMNode` in `cef_dom.h` are valid only synchronously inside a `VisitDOM` callback, whereas VlxWebView exposes long-lived `Node` handles with explicit `close()` semantics, CSS selectors, XPath evaluation, geometry queries, and event listeners. The DOM subsystem therefore runs directly against V8 across three modules:

* `src/dom_runtime.cc` (renderer process): maintains an isolated dispatch table, node handle map, and event bridge invisible to page scripts.
* `src/dom_service.cc` (browser process): routes `vlx.dom.*` requests and tracks frame/context ownership per node handle.
* `src/dom_ops.cc`: shared operation opcode table verified against the renderer runtime at startup.

Key implementation guarantees:

* **Tamper-proof native prototypes:** The renderer captures unbound native DOM getters and methods during `OnContextCreated` before any page scripts run, so page overrides on `Element.prototype` or `Event` properties cannot spoof or break host DOM operations. Prototype lookups dispatch by node/event type where Web IDL defines distinct getters (such as instance-owned `[LegacyUnforgeable]` `Event.isTrusted`, separate `MouseEvent` vs `KeyboardEvent` `getModifierState`, `Element`/`Document`/`DocumentFragment` `children`, and per-control `value`/`disabled` accessors).
* **Handle deduplication and dual invalidation:** A renderer-side `WeakMap` ensures repeated traversals return the same handle ID for an already-exposed DOM node (self-healing if the handle was previously closed). Handles are invalidated both on in-process document replacement (`OnContextReleased` -> `vlx.dom.context-gone`) and on cross-site renderer swaps (`CefFrameHandler::OnFrameDetached` in the browser process).
* **Event dispatch:** Because DOM events dispatch synchronously on the renderer main thread, `preventDefault` and `stopPropagation` behaviors are declared at listener registration time (`EventOptions`) and applied immediately in the renderer while a fixed-layout flattened event payload is streamed asynchronously to Java.

## Networking, Custom Schemes, and Interception

Network observation, interception, custom URL schemes, authentication, TLS certificate callbacks, and cookie management live in `src/net_service.{h,cc}` and `src/scheme_service.{h,cc}`.

* **CEF thread boundaries:**
  * Resource lifecycle callbacks (`OnBeforeResourceLoad`, `OnResourceResponse`, `GetResourceResponseFilter`, `OnResourceLoadComplete`) run on the **IO thread**.
  * TLS server/client certificate callbacks and `CefCookieVisitor` operations run on the **UI thread**.
  * Control-channel responses arriving from Java never touch CEF objects on the socket reader thread; they always hop to the required CEF thread via `CefPostTask`.
  * `CefResourceHandler::Open` runs on an unspecified worker thread where calling `CefURLRequest::Create` directly silently stalls; `RewriteResourceHandler` builds the request parameters in `Open` and posts `CefURLRequest::Create` to the IO thread.
* **Custom URL schemes:** Scheme names must be registered identically before `CefInitialize` in both the browser process and every child process (`CefApp::OnRegisterCustomSchemes`), so `vlxhost` forwards `--vlx-scheme=<name>` registrations to child processes via `OnBeforeChildProcessLaunch`. `SchemeResourceHandler` pauses in `Open`, forwards the request to Java, and resumes via `CefCallback::Continue()` once headers and body arrive (up to 16 MB per control frame, with streaming `UrlRequestJob` support layered on top).
* **Async interception and response rewriting:** `OnBeforeResourceLoad` returns `RV_CONTINUE_ASYNC`, allowing Java to inspect, mutate, redirect, or cancel `CefRequest` asynchronously without blocking the IO thread. Response bodies support two modes: synchronous streaming keyword replacement via `CefResponseFilter` (with boundary tail buffering for matches spanning chunk boundaries), and full asynchronous status/header/body rewriting via `RewriteResourceHandler` (tagging internal upstream fetches with `X-Vlx-Passthrough` and stripping the header before network transmission to prevent recursion).
* **Chromium time epoch:** `cef_basetime_t` counts microseconds since the Windows epoch (`1601-01-01 UTC`), offset by `11,644,473,600` seconds from the Unix epoch (`1970-01-01 UTC`). Cookie creation and expiration timestamps convert explicitly between the two epochs.

## Browser Extras, Printing, Audio, and Context Menus

* **Logarithmic zoom levels:** CEF's `GetZoomLevel` / `SetZoomLevel` use `log(scaleFactor) / log(1.2)` rather than linear percentages. The control protocol always exchanges linear zoom multipliers, and `vlxhost` converts and reapplies per-origin or per-browser zoom factors across navigations in `OnAddressChange`.
* **PDF printing and viewer preference:** `PrintToPDF` maps `cef_pdf_print_settings_t` (dimensions in inches) for headless and UI PDF generation. The built-in PDF viewer toggle updates the boolean request-context preference `plugins.always_open_pdf_externally` (avoiding `CefValue::Create()` null-typed values, which `SetPreference` rejects for typed preferences).
* **Downloads:** `CefBeforeDownloadCallback` cancels a download by dropping the callback without invoking `Continue` (passing an empty path downloads to the default suggested filename). Because `OnDownloadUpdated` can fire before `OnBeforeDownload` and `IsComplete()` can report true on canceled items, cancellation and interruption flags are evaluated before completion.
* **Opt-in audio monitoring:** Returning an active `CefAudioHandler` with `GetAudioParameters` returning `true` intercepts audio packets in the host and mutes OS speaker playback; `vlxhost` therefore attaches `CefAudioHandler` only when audio stream observation is explicitly requested, tracking playback state atomically across the audio capture thread.
* **Off-screen context menus and cursors:** Off-screen browsers execute context menu commands through `RunContextMenu` + `CefRunContextMenuCallback::Continue`, serializing the full menu item model (preserving raw Windows-style `&` mnemonics alongside stripped labels) to Java. Cursor updates map CEF's ~50 cursor types onto toolkit cursors, including an explicit transparent cursor for `CT_NONE`.

## Three-Platform Default Sandbox

Chromium sandboxing is enabled by default across macOS, Windows, and Linux (`-DUSE_SANDBOX=ON`):

* **macOS:** Uses CEF's Seatbelt sandbox (`libcef_sandbox.dylib`) linked into the helper bundles.
* **Windows:** Uses the official CEF `bootstrap.exe` (copied to `vlxhost.exe`) passing `sandbox_info` into `vlxhost.dll` (`RunWinMain`), verifies exact version parity across bootstrap, headers, and `libcef.dll`, applies LPAC directory ACLs at build time, and ensures `PerMonitorV2` DPI awareness on the browser UI thread before window creation.
* **Linux:** Uses unprivileged user, PID, and network namespaces combined with `seccomp-bpf`, explicitly disabling SUID sandbox helpers and requiring zero root privileges or system `sysctl`/AppArmor modifications. At startup, `vlxhost` runs a bounded (< 5 s) preflight subprocess check verifying namespace and `seccomp` availability.

Sandboxing is never downgraded silently: if sandboxing is requested (the default) on a host binary built with `USE_SANDBOX=OFF` or in an OS environment that blocks user namespaces, `vlxhost` logs `yyyy-MM-dd HH:mm:ss [ERROR] [system] event=startup_failed reason=...`, writes the diagnostic to `startup-error.txt` in the instance directory, and exits immediately so Java throws a descriptive `IOException` rather than running unsandboxed. Callers must invoke `EngineOptions.builder().disableSandbox()` to opt out explicitly.

Renderer isolation is verified end-to-end by `SandboxAcceptance` (`src/sandbox_probe.cc`); see [Testing Guide](../../docs/testing.md) for platform requirements and test suites.
