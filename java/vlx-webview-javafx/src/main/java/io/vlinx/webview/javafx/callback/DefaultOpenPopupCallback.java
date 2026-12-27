package io.vlinx.webview.javafx.callback;

import io.vlinx.webview.Browser;
import io.vlinx.webview.browser.callback.OpenPopupCallback;
import io.vlinx.webview.browser.event.BrowserClosed;
import io.vlinx.webview.browser.event.TitleChanged;
import io.vlinx.webview.javafx.BrowserView;
import io.vlinx.webview.ui.Rect;
import javafx.application.Platform;
import javafx.geometry.Point2D;
import javafx.scene.Scene;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;

/**
 * Default JavaFX presentation for popups opened by a page: hosts the popup browser in a new
 * JavaFX {@link Stage}. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.view.javafx.callback.DefaultOpenPopupCallback}.
 *
 * <p>Matches JxBrowser 9.5.0 behavior: the stage contains only the popup browser's {@link BrowserView};
 * the scene uses {@code initialBounds} (defaulting to 800x600 when empty); the window title tracks
 * the popup page's title; closing the window closes the popup browser, and closing the popup browser
 * closes the window.
 *
 * <p>Positioning: in off-screen rendering mode, the page-reported screen coordinates are relative
 * to the opener browser's viewport, so they are offset by the opener view's screen origin to open
 * on the same monitor next to the opener view (or used as raw screen coordinates if no opener view
 * is found).
 */
public final class DefaultOpenPopupCallback implements OpenPopupCallback {

    private static final int DEFAULT_WIDTH = 800;
    private static final int DEFAULT_HEIGHT = 600;

    public DefaultOpenPopupCallback() {
    }

    @Override
    public Response on(Params params) {
        Browser popup = params.popupBrowser();
        Rect bounds = params.initialBounds();
        Platform.runLater(() -> show(popup, bounds));
        return Response.proceed();
    }

    private static void show(Browser popup, Rect bounds) {
        if (!popup.isAlive()) return;
        BrowserView view = BrowserView.newInstance(popup);
        StackPane root = new StackPane(view);
        boolean empty = bounds.size().isEmpty();
        Scene scene = new Scene(root, empty ? DEFAULT_WIDTH : bounds.width(), empty ? DEFAULT_HEIGHT : bounds.height());
        Stage stage = new Stage();
        stage.setScene(scene);
        Point2D origin = screenPoint(popup.openerBrowser(), bounds.x(), bounds.y());
        stage.setX(origin.getX());
        stage.setY(origin.getY());
        stage.setOnCloseRequest(event -> popup.close());
        popup.on(TitleChanged.class, event -> Platform.runLater(() -> stage.setTitle(event.title())));
        // The popup page may already have set its title before our listener was registered; initialize from the current title.
        stage.setTitle(popup.title());
        popup.on(BrowserClosed.class, event -> Platform.runLater(stage::close));
        stage.show();
    }

    /** Converts opener-relative coordinates to screen coordinates by adding the opener view's screen origin. */
    private static Point2D screenPoint(Browser opener, int x, int y) {
        BrowserView openerView = opener == null ? null : BrowserView.of(opener).orElse(null);
        Point2D origin = openerView == null || openerView.getScene() == null ? null : openerView.localToScreen(0, 0);
        return origin == null ? new Point2D(x, y) : new Point2D(origin.getX() + x, origin.getY() + y);
    }
}
