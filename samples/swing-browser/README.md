# swing-browser: Minimal VlxWebView Application

A Swing window with an address bar demonstrating the basic steps for building an application with VlxWebView.

## Prerequisites

- JDK 17 or newer, Maven 3.9 or newer.
- Build and install the VlxWebView Java modules to your local Maven repository from the repository root:

```sh
cd java && mvn install -DskipTests
```

- Build the native host (`native/host`, see `native/host/README.md`) and either install the platform binary artifact (`vlx-webview-mac-arm` / `vlx-webview-win64` / `vlx-webview-linux64`) into your local Maven repository or pass `-Dvlxwebview.host=/path/to/vlxhost` at runtime.

## Running

```sh
mvn compile exec:exec
```

If you built `vlxhost` directly instead of installing the platform binary artifact, pass its path via `-Dvlxwebview.host`:

```sh
mvn compile exec:exec -Dexec.args="-Dvlxwebview.host=/path/to/vlxhost -classpath %classpath samples.SwingBrowser"
```

By default this opens `https://www.example.com/`. To open another URL, pass it as an argument:

```sh
mvn compile exec:exec -Dexec.args="-classpath %classpath samples.SwingBrowser https://..."
```

When running with a bundled platform binary artifact, VlxWebView extracts the native browser host (around 300 MB depending on platform) into `VlxWebView/<version>` under the system temporary directory on first launch and reuses it afterwards.

## Highlights

**Two-part dependencies** (following the JxBrowser model):

| Dependency | Role |
|---|---|
| `io.vlinx.webview:vlx-webview-swing` | Swing integration (transitively pulls in `vlx-webview-core`). Use `-javafx`, `-swt`, or `-compose` for JavaFX, SWT, or Compose |
| `io.vlinx.webview:vlx-webview-mac-arm` / `-win64` / `-linux64` | Native browser host for the target platform |

`pom.xml` uses three Maven profiles to select the platform host matching the build machine. When packaging for a single target platform, declare that platform artifact directly in `<dependencies>`.

**Four steps in code** (see `src/main/java/samples/SwingBrowser.java`):

1. Create an engine with `Engine.newInstance(EngineOptions...)`. Providing `userDataDir` persists cookies, `localStorage`, etc.; omitting it uses a temporary directory removed when the engine closes.
2. Create a browser with `engine.newBrowser()`.
3. Create `BrowserView.newInstance(browser)` on the Event Dispatch Thread (EDT) and add it to the window. Default handlers for download save dialogs, file pickers, JS dialogs, and context menus are built in.
4. Call `engine.close()` when the window closes to shut down all browsers and host processes. Because it blocks briefly, run it off the EDT.

Other common operations:

- Navigate: `browser.navigation().loadUrl(url)`.
- Execute JavaScript: `browser.mainFrame().ifPresent(f -> f.executeJavaScript(code, result -> ...))`.
- Subscribe to events: `browser.on(TitleChanged.class, e -> ...)`. Event callbacks run off the EDT, so update Swing UI through `SwingUtilities.invokeLater`.

## Native OS File Dialogs

`BrowserView` uses Swing's `JFileChooser` by default for file selection and download save dialogs. `NativeDialogs` in this sample registers callbacks backed by `java.awt.FileDialog`, which presents the native Finder panel on macOS and standard OS open/save dialogs on Windows:

| Web action | Callback |
|---|---|
| `<input type="file">` | `OpenFileCallback` |
| `<input type="file" multiple>` | `OpenFilesCallback` |
| `<input type="file" webkitdirectory>` | `OpenFolderCallback` (uses native panel on macOS; falls back to `JFileChooser` on Windows/Linux where `FileDialog` cannot select folders) |
| Save As | `SaveFileCallback` |
| Download | `StartDownloadCallback` |

All callbacks follow the same pattern: they are invoked on a background thread, display the dialog on the EDT, and answer exactly once with `tell.open(...)`, `tell.save(...)`, `tell.download(...)`, or `tell.cancel()`. Registered callbacks take precedence over `BrowserView`'s default handlers.

Click **Dialog Test** in the toolbar to open the test page and try each dialog. Page `alert` and `confirm` dialogs continue to use `BrowserView`'s default handlers.

## Distributing Your Application

- By default, the bundled host extracts to the system temporary directory. To choose another location, configure `EngineOptions.chromiumDir(dir)` or pre-extract during installation with `ChromiumBinaries.deliverTo(dir)`.
- Runtime files (sockets, shared memory) default to `~/Temp/vlx-webview`; shipped applications should override this with the `vlxwebview.runtimeDir` system property pointing to their own cache directory.
- When bundling the host inside your own `.app` on macOS, do not re-sign the outer bundle with `codesign --deep`.

This sample centers its window on a secondary display if one is available; your own application does not need that helper.
