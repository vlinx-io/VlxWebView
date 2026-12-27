package io.vlinx.webview.browser.callback;

import java.util.Objects;

/**
 * Invoked when a new document is created in each frame to optionally inject a custom CSS stylesheet.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.browser.callback.InjectCssCallback}.
 * Register with {@code browser.set(InjectCssCallback.class, ...)}.
 *
 * <p>Injected rules apply only to properties left undefined by the page without overriding unlayered
 * author styles (the injected CSS is placed inside a cascade layer so normal page rules take
 * precedence). <b>Difference from JxBrowser:</b> if the page itself uses CSS cascade layers
 * ({@code @layer}), layer ordering may allow injected rules to override styles declared inside the
 * page's own layers.
 *
 * <p>The engine blocks while waiting for this response, so the callback must return promptly and
 * <b>must not call synchronous methods on this browser</b>; if no response arrives within 5 seconds,
 * no stylesheet is injected. If the callback throws an exception or returns {@code null}, no
 * stylesheet is injected.
 */
public interface InjectCssCallback extends BrowserSyncCallback<InjectCssCallback.Params, InjectCssCallback.Response> {

    /** Parameters of the CSS injection request. */
    interface Params {

        /** Frame in which the new document was created. */
        io.vlinx.webview.frame.Frame frame();
    }

    /** CSS injection response. */
    final class Response {
        private static final Response PROCEED = new Response("");

        private final String css;

        private Response(String css) {
            this.css = css;
        }

        /**
         * Injects the given CSS stylesheet into the document.
         *
         * @throws NullPointerException     if {@code css} is {@code null}
         * @throws IllegalArgumentException if {@code css} is empty or blank
         */
        public static Response inject(String css) {
            Objects.requireNonNull(css, "css");
            if (css.isBlank()) throw new IllegalArgumentException("CSS to inject must not be blank");
            return new Response(css);
        }

        /** Proceeds without injecting any CSS. */
        public static Response proceed() {
            return PROCEED;
        }

        /** Returns the CSS text to inject, or an empty string when not injecting. */
        public String css() {
            return css;
        }

        @Override
        public String toString() {
            return css.isEmpty() ? "proceed" : "inject(" + css.length() + " chars)";
        }
    }
}
