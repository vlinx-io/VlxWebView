# jface-browser: JFace Sample

A browser embedded inside a JFace `ApplicationWindow`, offering the same features as `swing-browser`. JFace builds on top of SWT, so the browser integration is identical to `swt-browser`.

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

The window provides an address bar and three toolbar actions: **Open**, **Read Title** (calling JavaScript in the page from Java), and **Dialog Test** (opening a test page for file pickers, downloads, and `alert`/`confirm`). When using the platform binary artifact, the browser host is extracted into the system temporary directory on first launch.

## Highlights

- Dependencies: `vlx-webview-swt` plus `org.eclipse.platform:org.eclipse.jface:3.35.0`. Match the JFace version to the SWT version (`vlx-webview-swt` uses SWT 3.128.0 from Eclipse 2024-12).
- JFace declares a dependency on the platform-independent `org.eclipse.swt` artifact, which cannot resolve a platform fragment directly in Maven. The `pom.xml` excludes it so the platform-specific SWT pulled in by `vlx-webview-swt` is used instead.
- The window subclasses `ApplicationWindow`: `createContents` builds the address bar, a `ToolBarManager` backed by JFace `Action` instances, and the VlxWebView SWT `BrowserView`; **Read Title** displays a `MessageDialog`.
- `window.open()` blocks until the window is closed, after which `engine.close()` and `display.dispose()` clean up.
- On macOS, `-XstartOnFirstThread` is required and is already configured in the `pom.xml`. File dialogs use SWT's native OS dialogs.
