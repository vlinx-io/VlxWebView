package io.vlinx.webview.javafx.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.javafx.BrowserView;

import javafx.application.Platform;
import javafx.application.Application;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.TextField;
import javafx.scene.control.ToolBar;
import javafx.scene.layout.BorderPane;
import javafx.stage.Screen;
import javafx.stage.Stage;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Interactive JavaFX browser demo window with an address bar, navigation buttons, and a {@link BrowserView}.
 *
 * <pre>
 * java -cp &lt;core&gt;:&lt;javafx-module&gt;:&lt;openjfx-jars&gt; \
 *      -Dvlxwebview.host=&lt;path-to-vlxhost&gt; \
 *      io.vlinx.webview.javafx.demo.FxDemo [url]
 * </pre>
 *
 * <p>Opens on a secondary display when available.
 */
public final class FxDemo extends Application {

    private static final int WIDTH = 1100;
    private static final int HEIGHT = 760;

    private Browser browser;
    private BrowserView view;
    private java.util.function.Consumer<BrowserEvent> browserListener;
    private final AtomicBoolean closing = new AtomicBoolean();

    public static void main(String[] args) {
        launch(args);
    }

    @Override
    public void start(Stage stage) throws Exception {
        Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            Platform.exit();
            return;
        }
        String url = getParameters().getRaw().isEmpty()
                ? "https://example.com" : getParameters().getRaw().get(0);

        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .url(url)
                .size(WIDTH, HEIGHT - 40)
                .deviceScaleFactor(secondaryScreen().getOutputScaleX())
                .build());

        TextField address = new TextField(url);
        address.setPrefColumnCount(60);
        address.setOnAction(event -> browser.navigate(address.getText()));
        Button back = new Button("←");
        back.setOnAction(event -> browser.goBack());
        Button forward = new Button("→");
        forward.setOnAction(event -> browser.goForward());
        Button reload = new Button("⟳");
        reload.setOnAction(event -> browser.reload());
        // Prevent toolbar buttons from stealing keyboard focus away from the web page.
        for (Button button : new Button[] {back, forward, reload}) {
            button.setFocusTraversable(false);
        }

        browserListener = event -> {
            if (event instanceof BrowserEvent.LoadStarted started) {
                Platform.runLater(() -> address.setText(started.url()));
            } else if (event instanceof BrowserEvent.TitleChanged changed) {
                Platform.runLater(() -> stage.setTitle(changed.title() + " - VlxWebView JavaFX"));
            }
        };
        browser.addListener(browserListener);

        view = new BrowserView(browser);
        BorderPane root = new BorderPane();
        root.setTop(new ToolBar(back, forward, reload, address));
        root.setCenter(view);

        stage.setTitle("VlxWebView JavaFX");
        stage.setScene(new Scene(root, WIDTH, HEIGHT));
        placeOnSecondaryScreen(stage);
        stage.setOnCloseRequest(event -> close());
        stage.show();
        view.requestFocus();
        view.start();
    }

    @Override
    public void stop() {
        close();
    }

    /** Releases the JavaFX view on the FX thread, then closes the Browser host on a background thread. */
    private void close() {
        if (!closing.compareAndSet(false, true)) return;
        try {
            if (view != null) view.close();
            if (browser != null && browserListener != null) browser.removeListener(browserListener);
        } finally {
            if (browser != null) {
                new Thread(browser::close, "fx-demo-close").start();
            }
        }
    }

    /** Centers the window on a secondary screen before showing it to avoid flashing on the primary display. */
    private static void placeOnSecondaryScreen(Stage stage) {
        // Each screen in a multi-monitor setup has its own virtual coordinate offset.
        Rectangle2D bounds = secondaryScreen().getVisualBounds();
        stage.setX(bounds.getMinX() + Math.max(0, (bounds.getWidth() - WIDTH) / 2));
        stage.setY(bounds.getMinY() + Math.max(0, (bounds.getHeight() - HEIGHT) / 2));
    }

    /** Returns the first non-primary screen, or the primary screen in a single-monitor setup. */
    private static Screen secondaryScreen() {
        for (Screen screen : Screen.getScreens()) {
            if (!screen.equals(Screen.getPrimary())) {
                return screen;
            }
        }
        return Screen.getPrimary();
    }
}
