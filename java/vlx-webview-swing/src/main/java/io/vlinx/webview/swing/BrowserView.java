package io.vlinx.webview.swing;

import io.vlinx.webview.Browser;
import java.awt.BorderLayout;
import java.awt.im.InputMethodRequests;
import java.util.Objects;
import javax.swing.JComponent;

/**
 * Displays a Browser in a Swing component. Create and use it on the event
 * dispatch thread. Closing the view releases its resources; the caller owns
 * the Browser's lifetime.
 */
public final class BrowserView extends JComponent implements AutoCloseable {
    private final BrowserPanel panel;

    private BrowserView(Browser browser) {
        setLayout(new BorderLayout());
        panel = new BrowserPanel(Objects.requireNonNull(browser));
        add(panel, BorderLayout.CENTER);
        // The rendering child owns real keyboard/IME focus.
        setFocusable(false);
        panel.start();
    }

    public static BrowserView newInstance(Browser browser) {
        BrowserView view = new BrowserView(browser);
        VIEWS.put(browser, new java.lang.ref.WeakReference<>(view));
        return view;
    }

    /** Most recently created view per Browser, held via weak references so unused views and browsers can be garbage-collected. */
    private static final java.util.Map<Browser, java.lang.ref.WeakReference<BrowserView>> VIEWS =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /**
     * Returns the most recently created live view for the given Browser, or empty if none exists.
     * Used by the default popup handler to locate the opener view on screen.
     */
    public static java.util.Optional<BrowserView> of(Browser browser) {
        java.lang.ref.WeakReference<BrowserView> ref = VIEWS.get(browser);
        return java.util.Optional.ofNullable(ref == null ? null : ref.get());
    }

    public Browser getBrowser() { return panel.getBrowser(); }

    public DragAndDrop dragAndDrop() { return panel.dragAndDrop(); }

    @Override
    public void requestFocus() { panel.requestFocus(); }

    @Override
    public boolean requestFocus(boolean temporary) { return panel.requestFocus(temporary); }

    @Override
    public boolean requestFocusInWindow() { return panel.requestFocusInWindow(); }

    @Override
    public void setVisible(boolean visible) {
        super.setVisible(visible);
        if (panel != null) {
            panel.setVisible(visible);
            // Notify the engine as well: pause rendering while hidden and expose visibilityState="hidden" to the page.
            Browser browser = panel.getBrowser();
            if (browser.isAlive()) {
                browser.setHidden(!visible).exceptionally(error -> null);
            }
        }
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        if (panel != null) panel.setEnabled(enabled);
    }

    @Override
    public InputMethodRequests getInputMethodRequests() {
        return panel == null ? null : panel.getInputMethodRequests();
    }

    /** Releases timers, default registrations, images and the file drop target. */
    @Override
    public void close() { panel.close(); }
}
