package io.vlinx.webview.swing.callback;

import io.vlinx.webview.Browser;
import io.vlinx.webview.browser.callback.OpenPopupCallback;
import io.vlinx.webview.browser.event.BrowserClosed;
import io.vlinx.webview.browser.event.TitleChanged;
import io.vlinx.webview.swing.BrowserView;
import io.vlinx.webview.ui.Rect;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;

/**
 * Default presentation for page-opened popups: hosts the popup browser in a new Swing window. Corresponds to
 * JxBrowser's {@code com.teamdev.jxbrowser.view.swing.callback.DefaultOpenPopupCallback}.
 *
 * <p>Matches JxBrowser 9.5.0: the window contains only the popup browser's view; the content pane uses
 * {@code initialBounds} (defaulting to 800x600 when empty); the window title tracks the popup page title;
 * closing the window closes the popup browser, and closing the popup browser (e.g. via {@code window.close()})
 * disposes the window.
 *
 * <p>Positioning: under off-screen rendering, the "screen coordinates" supplied by the page are relative to the
 * opener browser's viewport, so they are offset by the opener view's on-screen location to place the popup beside
 * the opener on the same monitor. If no showing opener view is found, the coordinates are used directly as screen
 * coordinates.
 */
public final class DefaultOpenPopupCallback implements OpenPopupCallback {

    private static final Dimension DEFAULT_POPUP_SIZE = new Dimension(800, 600);

    public DefaultOpenPopupCallback() {
    }

    @Override
    public Response on(Params params) {
        Browser popup = params.popupBrowser();
        Rect bounds = params.initialBounds();
        SwingUtilities.invokeLater(() -> show(popup, bounds));
        return Response.proceed();
    }

    private static void show(Browser popup, Rect bounds) {
        if (!popup.isAlive()) return;
        BrowserView view = BrowserView.newInstance(popup);
        JFrame frame = new JFrame();
        frame.add(view, BorderLayout.CENTER);
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                SwingUtilities.invokeLater(popup::close);
            }
        });
        if (bounds.size().isEmpty()) {
            frame.setSize(DEFAULT_POPUP_SIZE);
        } else {
            frame.getContentPane().setPreferredSize(new Dimension(bounds.width(), bounds.height()));
        }
        frame.pack();
        frame.setLocation(screenPoint(popup.openerBrowser(), bounds.x(), bounds.y()));
        popup.on(TitleChanged.class, event -> SwingUtilities.invokeLater(() -> frame.setTitle(event.title())));
        // The popup page may already have set its title before subscription; initialize from the current title.
        frame.setTitle(popup.title());
        popup.on(BrowserClosed.class, event -> SwingUtilities.invokeLater(() -> {
            frame.setVisible(false);
            frame.dispose();
        }));
        frame.setVisible(true);
    }

    /** Converts page coordinates to screen coordinates by adding the opener view's on-screen origin. */
    private static Point screenPoint(Browser opener, int x, int y) {
        BrowserView openerView = opener == null ? null : BrowserView.of(opener).orElse(null);
        if (openerView != null && openerView.isShowing()) {
            Point origin = openerView.getLocationOnScreen();
            return new Point(origin.x + x, origin.y + y);
        }
        return new Point(x, y);
    }
}
