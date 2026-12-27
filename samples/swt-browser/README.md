# swt-browser: SWT Sample

A browser embedded inside an SWT window, offering the same features as `swing-browser`.

## Prerequisites and Running

Prerequisites (JDK 17+, Maven 3.9+, installing VlxWebView locally, and building or providing the native host) are the same as in [swing-browser](../swing-browser/README.md#prerequisites).

From the repository root, install the Java modules first:

```sh
cd java && mvn install -DskipTests
```

Then run this sample (passing `-Dvlxwebview.host=/path/to/vlxhost` if the platform host artifact is not installed in your local Maven repository):

```sh
mvn compile exec:exec
```

The window provides an address bar and three buttons: **Open**, **Read Title** (calling JavaScript in the page from Java), and **Dialog Test** (opening a test page for file pickers, downloads, and `alert`/`confirm`). When using the platform binary artifact, the browser host is extracted into the system temporary directory on first launch.

## Highlights

- Dependency: `io.vlinx.webview:vlx-webview-swt`, which automatically brings in the platform-specific SWT artifact (such as `org.eclipse.swt.cocoa.macosx.aarch64`); the browser host is likewise selected by OS/arch.
- On macOS, SWT requires `-XstartOnFirstThread`, which is already configured in the `mac-arm` profile in `pom.xml`.
- `BrowserView.newInstance(parent, browser)` returns a standard SWT control that participates in SWT layouts like any other widget.
- After the event loop exits (window closed), call `engine.close()` and then `display.dispose()`.
- Browser event and JavaScript result callbacks run off the UI thread; use `display.asyncExec` when updating SWT widgets.
- Dialogs: SWT uses native OS widgets, so file dialogs (`FileDialog`, `DirectoryDialog`) are native by default, and **Read Title** uses a native `MessageBox`. Page `alert` and `confirm` dialogs use SWT-composed dialogs by default; register `AlertCallback` and `ConfirmCallback` if you want them to use `MessageBox`.
