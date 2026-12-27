package io.vlinx.webview;

/**
 * Options controlling how a browser is closed. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.browser.CloseOptions}.
 *
 * <pre>{@code
 * browser.close(CloseOptions.builder().fireBeforeUnload().build());
 * }</pre>
 *
 * @param fireBeforeUnload whether to dispatch the page's {@code beforeunload} event before closing.
 *                         When enabled, the page may intercept the close via {@code browser.jsDialogs()};
 *                         if no dialog callback is installed, closing proceeds unconditionally
 */
public record CloseOptions(boolean fireBeforeUnload) {

    public static Builder builder() {
        return new Builder();
    }

    /** Alias for {@link #builder()}, matching JxBrowser's factory method. */
    public static Builder newBuilder() {
        return new Builder();
    }

    /** Returns whether {@code beforeunload} should be fired before closing. Alias for {@link #fireBeforeUnload()}. */
    public boolean shouldFireBeforeUnload() {
        return fireBeforeUnload;
    }

    public static final class Builder {

        private boolean fireBeforeUnload;

        /** Fires the page's {@code beforeunload} handler before closing. */
        public Builder fireBeforeUnload() {
            this.fireBeforeUnload = true;
            return this;
        }

        public CloseOptions build() {
            return new CloseOptions(fireBeforeUnload);
        }
    }
}
