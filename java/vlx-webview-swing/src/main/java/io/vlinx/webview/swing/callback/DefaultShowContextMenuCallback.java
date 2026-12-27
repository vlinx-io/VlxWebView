package io.vlinx.webview.swing.callback;

import io.vlinx.webview.Browser;
import io.vlinx.webview.browser.callback.ShowContextMenuCallback;
import io.vlinx.webview.frame.EditorCommand;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.swing.BrowserView;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;

/**
 * Default presentation for context menus: displays a Swing popup menu at the clicked location. Offers dictionary
 * replacements for misspelled words; Cut, Copy, Paste, and Select All for editable areas; Copy when text is selected;
 * and Back, Forward, and Reload otherwise. Selecting an item executes its action, and dismissing the menu replies with
 * {@code close()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.view.swing.callback.DefaultShowContextMenuCallback}.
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
        SwingUtilities.invokeLater(() -> {
            JPopupMenu menu = new JPopupMenu();
            menu.setName("vlx-webview-context-menu");
            String misspelled = params.spellCheckMenu().misspelledWord();
            if (!misspelled.isEmpty()) {
                for (String suggestion : params.spellCheckMenu().dictionarySuggestions()) {
                    menu.add(item(suggestion, true, () -> browser.replaceMisspelledWord(suggestion)));
                }
                menu.addSeparator();
            }
            if (editable && frame != null) {
                menu.add(item("Cut", true, () -> frame.execute(EditorCommand.cut())));
                menu.add(item("Copy", true, () -> frame.execute(EditorCommand.copy())));
                menu.add(item("Paste", true, () -> frame.execute(EditorCommand.paste())));
                menu.add(item("Select All", true, () -> frame.execute(EditorCommand.selectAll())));
            } else if (!params.selectedText().isEmpty() && frame != null) {
                menu.add(item("Copy", true, () -> frame.execute(EditorCommand.copy())));
            } else {
                var navigation = browser.navigation();
                menu.add(item("Back", navigation.canGoBack(), navigation::goBack));
                menu.add(item("Forward", navigation.canGoForward(), navigation::goForward));
                menu.add(item("Reload", true, navigation::reload));
            }
            AtomicBoolean answered = new AtomicBoolean();
            menu.addPopupMenuListener(new PopupMenuListener() {
                @Override public void popupMenuWillBecomeVisible(PopupMenuEvent e) { }
                @Override public void popupMenuWillBecomeInvisible(PopupMenuEvent e) {
                    // The chosen command may already have invalidated this request (e.g. navigating back); do not reply if closed.
                    if (answered.compareAndSet(false, true) && !action.isClosed()) action.close();
                }
                @Override public void popupMenuCanceled(PopupMenuEvent e) { }
            });
            // Hide the menu upon selection (mouse clicks hide it automatically, but keyboard or programmatic triggers might not), replying with close on dismiss.
            for (java.awt.Component component : menu.getComponents()) {
                if (component instanceof JMenuItem item) item.addActionListener(event -> menu.setVisible(false));
            }
            menu.show(widget(), params.location().x(), params.location().y());
        });
    }

    /** Creates a menu item whose command runs on a background thread so it does not block the Swing EDT. */
    private static JMenuItem item(String text, boolean enabled, Runnable command) {
        JMenuItem item = new JMenuItem(text);
        item.setEnabled(enabled);
        item.addActionListener(event -> new Thread(command, "vlx-context-menu-command").start());
        return item;
    }
}
