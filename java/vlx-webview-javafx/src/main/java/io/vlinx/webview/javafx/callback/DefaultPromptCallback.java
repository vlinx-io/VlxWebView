package io.vlinx.webview.javafx.callback;

import io.vlinx.webview.browser.callback.PromptCallback;
import io.vlinx.webview.javafx.BrowserView;
import java.util.List;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.VBox;

/**
 * Default JavaFX presentation for page {@code prompt()} dialogs: displays a text input initialized
 * with the page's default text; choosing OK calls {@code ok(enteredText)}, while choosing Cancel or
 * closing the dialog calls {@code cancel()}. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.view.javafx.callback.DefaultPromptCallback}.
 */
public final class DefaultPromptCallback extends DefaultCallback implements PromptCallback {

    public DefaultPromptCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        // Controls not yet attached to a Scene may be instantiated off-thread before Dialogs.choose marshals onto the JavaFX thread.
        TextField field = new TextField(params.text());
        field.setId("vlx-webview-prompt-text");
        VBox content = new VBox(6, new Label(params.message()), field);
        int chosen = Dialogs.choose(widget(), params.title(), params.message(), content,
                List.of(params.okActionText(), params.cancelActionText()));
        if (chosen == 0) action.ok(field.getText());
        else action.cancel();
    }
}
