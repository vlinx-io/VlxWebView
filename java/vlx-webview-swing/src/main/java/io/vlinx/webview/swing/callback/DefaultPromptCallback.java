package io.vlinx.webview.swing.callback;

import io.vlinx.webview.browser.callback.PromptCallback;
import io.vlinx.webview.swing.BrowserView;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;

/**
 * Default presentation for page {@code prompt()} dialogs: shows a dialog with a text input pre-filled with the
 * page's default text; choosing OK replies with {@code ok(enteredText)}, while choosing Cancel or closing the
 * window replies with {@code cancel()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.view.swing.callback.DefaultPromptCallback}.
 */
public final class DefaultPromptCallback extends DefaultCallback implements PromptCallback {

    public DefaultPromptCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        JTextField field = new JTextField(params.text(), 24);
        field.setName("vlx-webview-prompt-text");
        JPanel content = new JPanel(new java.awt.BorderLayout(0, 6));
        content.add(new JLabel(params.message()), java.awt.BorderLayout.NORTH);
        content.add(field, java.awt.BorderLayout.CENTER);
        int chosen = Dialogs.choose(widget(), params.title(), content,
                new String[]{params.okActionText(), params.cancelActionText()}, JOptionPane.QUESTION_MESSAGE);
        if (chosen == 0) action.ok(field.getText());
        else action.cancel();
    }
}
