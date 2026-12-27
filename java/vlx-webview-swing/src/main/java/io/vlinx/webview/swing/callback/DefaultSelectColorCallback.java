package io.vlinx.webview.swing.callback;

import io.vlinx.webview.browser.callback.SelectColorCallback;
import io.vlinx.webview.swing.BrowserView;
import io.vlinx.webview.ui.Color;

/**
 * Default presentation when a page requests selecting a color ({@code <input type=color>}): shows a Swing color
 * chooser initialized with the input's current color; confirming replies with {@code select(color)}, while canceling
 * or closing the window replies with {@code cancel()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.view.swing.callback.DefaultSelectColorCallback}.
 */
public final class DefaultSelectColorCallback extends DefaultCallback implements SelectColorCallback {

    public DefaultSelectColorCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        Color initial = params.defaultColor();
        java.awt.Color chosen = Dialogs.chooseColor(widget(), "Select Color",
                new java.awt.Color(initial.red(), initial.green(), initial.blue()));
        if (chosen == null) action.cancel();
        else action.select(Color.ofArgb(chosen.getRGB()));
    }
}
