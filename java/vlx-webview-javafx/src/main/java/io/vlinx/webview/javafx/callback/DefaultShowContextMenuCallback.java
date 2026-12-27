package io.vlinx.webview.javafx.callback;

import io.vlinx.webview.Browser;
import io.vlinx.webview.browser.callback.ShowContextMenuCallback;
import io.vlinx.webview.frame.EditorCommand;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.javafx.BrowserView;
import java.util.concurrent.atomic.AtomicBoolean;
import javafx.application.Platform;
import javafx.geometry.Point2D;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;

/**
 * Default context menu presentation: pops up a JavaFX context menu at the clicked location.
 * Provides dictionary suggestions for misspelled words; Cut, Copy, Paste, and Select All for editable areas;
 * Copy when text is selected; and Back, Forward, and Reload otherwise.
 * Executes the chosen item and replies with {@code close()} when the menu hides.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.view.javafx.callback.DefaultShowContextMenuCallback}.
 */
public final class DefaultShowContextMenuCallback extends DefaultCallback implements ShowContextMenuCallback {

    public DefaultShowContextMenuCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        Browser browser = params.browser();
        Frame frame = params.frame().orElse(null);
        boolean editable = params.contentTypes().contains(io.vlinx.webview.menu.ContextMenuContentType.EDITABLE);
        // Query Back and Forward availability beforehand rather than blocking the JavaFX application thread.
        boolean canGoBack = browser.navigation().canGoBack();
        boolean canGoForward = browser.navigation().canGoForward();
        Platform.runLater(() -> {
            ContextMenu menu = new ContextMenu();
            menu.setId("vlx-webview-context-menu");
            String misspelled = params.spellCheckMenu().misspelledWord();
            if (!misspelled.isEmpty()) {
                for (String suggestion : params.spellCheckMenu().dictionarySuggestions()) {
                    menu.getItems().add(item(suggestion, true, () -> browser.replaceMisspelledWord(suggestion)));
                }
                menu.getItems().add(new SeparatorMenuItem());
            }
            if (editable && frame != null) {
                menu.getItems().add(item("Cut", true, () -> frame.execute(EditorCommand.cut())));
                menu.getItems().add(item("Copy", true, () -> frame.execute(EditorCommand.copy())));
                menu.getItems().add(item("Paste", true, () -> frame.execute(EditorCommand.paste())));
                menu.getItems().add(item("Select All", true, () -> frame.execute(EditorCommand.selectAll())));
            } else if (!params.selectedText().isEmpty() && frame != null) {
                menu.getItems().add(item("Copy", true, () -> frame.execute(EditorCommand.copy())));
            } else {
                var navigation = browser.navigation();
                menu.getItems().add(item("Back", canGoBack, navigation::goBack));
                menu.getItems().add(item("Forward", canGoForward, navigation::goForward));
                menu.getItems().add(item("Reload", true, navigation::reload));
            }
            AtomicBoolean answered = new AtomicBoolean();
            menu.setOnHidden(event -> {
                // The selected command may have already invalidated this request (e.g., navigating back); skip if closed.
                if (answered.compareAndSet(false, true) && !action.isClosed()) action.close();
            });
            // Hide the menu when an item is triggered (mouse clicks auto-hide, but keyboard/programmatic triggers may not) so onHidden replies close().
            for (MenuItem item : menu.getItems()) {
                item.addEventHandler(javafx.event.ActionEvent.ACTION, event -> menu.hide());
            }
            Point2D at = widget().localToScreen(params.location().x(), params.location().y());
            menu.show(widget(), at.getX(), at.getY());
        });
    }

    /** Creates a menu item that executes its command on a background thread without blocking the JavaFX thread. */
    private static MenuItem item(String text, boolean enabled, Runnable command) {
        MenuItem item = new MenuItem(text);
        item.setDisable(!enabled);
        item.setOnAction(event -> new Thread(command, "vlx-context-menu-command").start());
        return item;
    }
}
