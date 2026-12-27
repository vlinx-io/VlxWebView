package io.vlinx.webview.swt.callback;

import io.vlinx.webview.Browser;
import io.vlinx.webview.browser.callback.OpenPopupCallback;
import io.vlinx.webview.browser.event.BrowserClosed;
import io.vlinx.webview.browser.event.TitleChanged;
import io.vlinx.webview.swt.BrowserView;
import io.vlinx.webview.ui.Rect;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

/**
 * Default SWT presenter for popup windows opened by a page: hosts the popup browser in a new SWT
 * {@link Shell}. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.view.swt.callback.DefaultOpenPopupCallback}, constructed with the
 * opener view.
 *
 * <p>Creates a {@code DIALOG_TRIM} shell containing only the popup {@link BrowserView}, sized to
 * {@code initialBounds} (defaulting to 800x600 when empty), tracking the popup document title,
 * and binding shell disposal and popup browser closure in both directions. Position is converted
 * relative to the opener view (in off-screen rendering, page screen coordinates correspond to
 * opener view coordinates).
 */
public final class DefaultOpenPopupCallback extends DefaultCallback implements OpenPopupCallback {

    private static final Point DEFAULT_POPUP_SIZE = new Point(800, 600);

    public DefaultOpenPopupCallback(BrowserView view) {
        super(view);
    }

    @Override
    public Response on(Params params) {
        Browser popup = params.popupBrowser();
        Rect bounds = params.initialBounds();
        BrowserView opener = widget();
        if (!opener.isDisposed()) {
            opener.getDisplay().asyncExec(() -> show(opener, popup, bounds));
        }
        return Response.proceed();
    }

    private static void show(BrowserView opener, Browser popup, Rect bounds) {
        if (opener.isDisposed() || !popup.isAlive()) return;
        Display display = opener.getDisplay();
        Shell shell = new Shell(display, SWT.DIALOG_TRIM);
        shell.setLayout(new FillLayout());
        BrowserView view = BrowserView.newInstance(shell, popup);
        Point size = bounds.size().isEmpty() ? DEFAULT_POPUP_SIZE : new Point(bounds.width(), bounds.height());
        view.setSize(size.x, size.y);
        org.eclipse.swt.graphics.Rectangle outer = shell.computeTrim(0, 0, size.x, size.y);
        shell.setSize(outer.width, outer.height);
        Point origin = opener.toDisplay(bounds.x(), bounds.y());
        shell.setLocation(origin);
        shell.addDisposeListener(event -> popup.close());
        popup.on(TitleChanged.class, event -> display.asyncExec(() -> {
            if (!shell.isDisposed()) shell.setText(event.title());
        }));
        // Seed with the current title in case the popup set its title before our TitleChanged subscription.
        shell.setText(popup.title());
        popup.on(BrowserClosed.class, event -> display.asyncExec(() -> {
            if (!shell.isDisposed()) shell.dispose();
        }));
        shell.open();
    }
}
