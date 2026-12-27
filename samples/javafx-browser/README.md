# javafx-browser: JavaFX Sample

Created: 2026-10-21 17:18

Updated: 2026-12-27 15:36

Embeds a browser inside a JavaFX window with the same features as `swing-browser`.

## Prerequisites and Running

Follow the prerequisites (JDK 17+, Maven 3.9+, local `cd java && mvn install -DskipTests`, and native host setup) in [swing-browser](../swing-browser/README.md#prerequisites), then run:

```sh
mvn compile exec:exec
```

The window provides an address bar and three buttons: "Open", "Read Title" (calling page JavaScript from Java), and "Dialog Test" (opening a local test page to exercise file selection, downloads, and `alert`/`confirm`). When using a packaged platform host JAR, the native browser host is extracted to the system temporary directory on first launch. If you built `native/host` locally without packaging a host JAR, pass `-Dvlxwebview.host=/path/to/vlxhost`.

## Key Notes

- Dependency: `io.vlinx.webview:vlx-webview-javafx`, which transitively brings in the platform-specific JavaFX modules (`javafx-controls`, etc.); the native browser host is selected per OS/arch via `vlx-webview-mac-arm`, `-win64`, or `-linux64`.
- The entry-point class cannot extend `Application` directly: when JavaFX is loaded from the classpath rather than the module path, launching an `Application` subclass directly fails with `"JavaFX runtime components are missing"`, so `Main` delegates to `Application.launch(JavaFxBrowser.class)`.
- Create `BrowserView.newInstance(browser)` on the JavaFX Application Thread (`start()` runs on that thread). After the window closes, `stop()` closes `view.close()` first and then `engine.close()`.
- Browser event listeners and JavaScript execution callbacks run off the JavaFX Application Thread; marshal UI updates with `Platform.runLater`.
- File dialogs: the JavaFX integration uses `FileChooser` and `DirectoryChooser` by default, which are native OS dialogs. Web `alert` and `confirm` dialogs use JavaFX alerts.
