# compose-browser: Compose Desktop Sample

Created: 2026-10-21 17:18

Updated: 2026-12-27 15:36

Embeds a browser inside a Compose Desktop window with the same features as `swing-browser`. Compose requires Kotlin, so this sample is a Kotlin + Maven project.

## Prerequisites and Running

Follow the prerequisites (JDK 17+, Maven 3.9+, local `cd java && mvn install -DskipTests`, and native host setup) in [swing-browser](../swing-browser/README.md#prerequisites), then run:

```sh
mvn compile exec:exec
```

The window provides an address bar and three buttons: "Open", "Read Title" (calling page JavaScript from Kotlin), and "Dialog Test" (opening a local test page to exercise file selection, downloads, and `alert`/`confirm`). When using a packaged platform host JAR, the native browser host is extracted to the system temporary directory on first launch. If you built `native/host` locally without packaging a host JAR, pass `-Dvlxwebview.host=/path/to/vlxhost`.

## Key Notes

- Dependencies: `io.vlinx.webview:vlx-webview-compose` (transitively pulls Compose and the current platform's Skia runtime), `material-desktop`, and `kotlin-stdlib`. Align Kotlin and Compose versions with `vlx-webview-compose`: Kotlin 2.0.21 and Compose 1.7.3.
- Use the `-desktop`-suffixed Compose artifacts in Maven; the unsuffixed artifacts rely on Gradle module metadata that Maven does not resolve. Several transitive `androidx` artifacts are hosted on Google's Maven repository (`https://maven.google.com`), which is configured in `pom.xml`.
- Maven has no built-in integration for the Compose compiler plugin: `pom.xml` resolves the plugin JAR path via `maven-dependency-plugin` and passes it to the Kotlin compiler via `-Xplugin`.
- Embed the browser with `BrowserView(browser, modifier)`, which disposes automatically when leaving composition. On window close, call `engine.close()` on a background thread and invoke `exitApplication()` once shutdown completes.
- Trigger the initial `loadUrl` inside `LaunchedEffect(Unit)`; calling it directly in the `application` block would reload the page on every recomposition.
- File dialogs: the Compose integration defaults to AWT `FileDialog`, which uses native OS file panels on macOS and Windows.
