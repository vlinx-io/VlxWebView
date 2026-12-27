# Sample Projects

Created: 2026-10-21 16:44

Updated: 2026-12-27 15:36

Each sample is a standalone Maven project depending on `io.vlinx.webview:*:0.1.1-SNAPSHOT` and can be copied out as a starting point for your own application. Before running a sample, install the Java modules from the repository root (`cd java && mvn install -DskipTests`) and either package the platform host JAR or pass `-Dvlxwebview.host=/path/to/vlxhost` after building `native/host`.

| Sample | Description |
|---|---|
| [swing-browser](./swing-browser/) | Swing: create an engine and browser, embed in a window, execute JavaScript, listen for events, shut down cleanly, and replace file dialogs with native OS dialogs via `NativeDialogs` |
| [javafx-browser](./javafx-browser/) | JavaFX: same functionality; file dialogs use native OS choosers by default |
| [swt-browser](./swt-browser/) | SWT: same functionality; launches with `-XstartOnFirstThread` on macOS |
| [jface-browser](./jface-browser/) | JFace (built on SWT): `ApplicationWindow`, `Action`, and `MessageDialog` combined with the SWT `BrowserView` control |
| [compose-browser](./compose-browser/) | Compose Desktop (Kotlin): wiring the Compose compiler plugin in a pure Maven build |

All five samples share the same UI: an address bar and three buttons ("Open", "Read Title", and "Dialog Test"). Run any sample with `mvn compile exec:exec`; see [swing-browser/README.md](./swing-browser/README.md) for prerequisites and build setup.
