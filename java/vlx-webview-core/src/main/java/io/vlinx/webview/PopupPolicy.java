package io.vlinx.webview;

/**
 * Policy controlling how the host handles new-window requests from pages (such as
 * {@code target="_blank"} links and {@code window.open}).
 *
 * <p>Regardless of the selected policy, every request emits a {@link BrowserEvent.OpenUrlRequested}
 * event carrying the target URL.
 */
public enum PopupPolicy {

    /**
     * Navigates the current browser instance to the target URL. This is the default policy so that
     * {@code target="_blank"} links remain responsive out of the box when no multi-tab handler is wired.
     */
    NAVIGATE_IN_PLACE(0),

    /**
     * Suppresses automatic navigation and only emits {@link BrowserEvent.OpenUrlRequested}, allowing
     * the application to handle the URL itself (for example by launching a new {@code Browser} tab).
     */
    BLOCK(1);

    private final int code;

    PopupPolicy(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }
}
