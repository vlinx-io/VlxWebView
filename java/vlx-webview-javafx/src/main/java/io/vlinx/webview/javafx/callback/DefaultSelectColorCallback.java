package io.vlinx.webview.javafx.callback;

import io.vlinx.webview.browser.callback.SelectColorCallback;
import io.vlinx.webview.javafx.BrowserView;
import io.vlinx.webview.ui.Color;

/**
 * Default JavaFX presentation for page color selection ({@code <input type=color>}): displays a
 * JavaFX color picker dialog initialized with the input's current color; confirming replies with
 * {@code select(color)}, while cancelling or closing the dialog replies with {@code cancel()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.view.javafx.callback.DefaultSelectColorCallback}.
 */
public final class DefaultSelectColorCallback extends DefaultCallback implements SelectColorCallback {

    public DefaultSelectColorCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        Color initial = params.defaultColor();
        javafx.scene.paint.Color chosen = Dialogs.chooseColor(widget(), "Select Color",
                javafx.scene.paint.Color.color(initial.red(), initial.green(), initial.blue()));
        if (chosen == null) action.cancel();
        else action.select(Color.rgb((float) chosen.getRed(), (float) chosen.getGreen(), (float) chosen.getBlue()));
    }
}
