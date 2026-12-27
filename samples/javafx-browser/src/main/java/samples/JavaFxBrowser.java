package samples;

import io.vlinx.webview.Browser;
import io.vlinx.webview.Engine;
import io.vlinx.webview.EngineOptions;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.browser.event.TitleChanged;
import io.vlinx.webview.javafx.BrowserView;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.stage.Screen;
import javafx.stage.Stage;

/**
 * JavaFX sample: a browser window with an address bar. Follows the same lifecycle as the Swing
 * sample: create an engine, create a browser, embed it in a view, and close the engine on exit.
 *
 * <p>The JavaFX integration uses native OS file pickers ({@code FileChooser} and
 * {@code DirectoryChooser}) by default, so no extra file dialog callbacks are needed.
 */
public final class JavaFxBrowser extends Application {

    private final Path dataDir = Path.of(System.getProperty("user.home"), ".javafx-browser-sample");
    private Engine engine;
    private BrowserView view;

    @Override
    public void start(Stage stage) {
        String startUrl = getParameters().getRaw().isEmpty() ? "https://www.example.com/" : getParameters().getRaw().get(0);

        // Engine: extracts the platform browser host from the dependency JAR into the temp directory on first run, then reuses it
        engine = Engine.newInstance(EngineOptions.newBuilder(RenderingMode.OFF_SCREEN)
                .userDataDir(dataDir.resolve("profile"))
                .build());
        Browser browser = engine.newBrowser();
        // View: must be created on the JavaFX Application Thread (start() already runs on it)
        view = BrowserView.newInstance(browser);

        TextField address = new TextField(startUrl);
        Button go = new Button("Open");
        Button title = new Button("Read Title");
        Button dialogs = new Button("Dialog Test");
        go.setOnAction(e -> browser.navigation().loadUrl(address.getText().trim()));
        address.setOnAction(e -> browser.navigation().loadUrl(address.getText().trim()));
        dialogs.setOnAction(e -> browser.navigation().loadUrl(testPage().toUri().toString()));
        // Execute JavaScript in the page from Java; the callback runs off the JavaFX Application Thread
        title.setOnAction(e -> browser.mainFrame().ifPresent(frame ->
                frame.<String>executeJavaScript("document.title", pageTitle -> Platform.runLater(() -> {
                    Alert alert = new Alert(Alert.AlertType.INFORMATION, "Page title: " + pageTitle);
                    alert.initOwner(stage);
                    alert.setHeaderText(null);
                    alert.showAndWait();
                }))));
        // Browser event callbacks run off the JavaFX Application Thread; marshal UI updates via Platform.runLater
        browser.on(TitleChanged.class, event ->
                Platform.runLater(() -> stage.setTitle(event.title() + " - vlx-webview JavaFX Sample")));

        HBox toolbar = new HBox(6, address, go, title, dialogs);
        toolbar.setPadding(new Insets(6));
        HBox.setHgrow(address, Priority.ALWAYS);
        BorderPane root = new BorderPane(view);
        root.setTop(toolbar);

        stage.setTitle("vlx-webview JavaFX Sample");
        stage.setScene(new Scene(root, 1200, 800));
        placeOnSecondaryScreen(stage, 1200, 800);
        stage.show();
        browser.navigation().loadUrl(startUrl);
    }

    @Override
    public void stop() {
        // JavaFX invokes stop() after the window closes: close the view first, then close the engine (browsers + host process)
        if (view != null) view.close();
        if (engine != null) engine.close();
    }

    private Path testPage() {
        try (InputStream in = JavaFxBrowser.class.getResourceAsStream("dialogs.html")) {
            Path page = Files.createDirectories(dataDir).resolve("dialogs.html");
            Files.copy(in, page, StandardCopyOption.REPLACE_EXISTING);
            return page;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Centers the window on a secondary display if available, or on the primary display otherwise. */
    private static void placeOnSecondaryScreen(Stage stage, double width, double height) {
        Screen target = Screen.getScreens().stream()
                .filter(screen -> !screen.equals(Screen.getPrimary()))
                .findFirst().orElse(Screen.getPrimary());
        Rectangle2D bounds = target.getVisualBounds();
        stage.setX(bounds.getMinX() + (bounds.getWidth() - width) / 2);
        stage.setY(bounds.getMinY() + (bounds.getHeight() - height) / 2);
    }
}
