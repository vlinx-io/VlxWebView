package io.vlinx.webview.navigation.callback;

import io.vlinx.webview.callback.SyncCallback;
import io.vlinx.webview.net.HttpStatus;
import java.util.Objects;
import java.util.Optional;

/**
 * Invoked when the server returns a 4xx/5xx status with an empty body for the main frame and the
 * engine is about to display its built-in "HTTP ERROR" page. Register via
 * {@code browser.navigation().set(ShowHttpErrorPageCallback.class, ...)}; corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.navigation.callback.ShowHttpErrorPageCallback}.
 *
 * <p>Runs on a dedicated callback thread. Returning {@link Response#show(String)} replaces the
 * error page content with the given HTML while preserving the failed load's URL and history entry;
 * throwing an exception or returning {@code null} is treated as {@link Response#showDefault()}.
 * When the server returns an error status with a non-empty response body, that body is displayed
 * normally without invoking this callback; connection failures and similar network errors are
 * handled by {@link ShowNetErrorPageCallback}.
 *
 * <p><b>Difference from JxBrowser:</b> The engine's built-in error page is shown initially and
 * replaced once this callback responds, which may cause a brief flash.
 */
public interface ShowHttpErrorPageCallback extends NavigationCallback, SyncCallback<ShowHttpErrorPageCallback.Params, ShowHttpErrorPageCallback.Response> {

    /** Parameters for the failed HTTP load. */
    interface Params {

        /** The URL that returned the HTTP error status. */
        String url();

        /** The HTTP status code returned by the server. */
        HttpStatus httpStatus();
    }

    /** Callback response indicating what to display. */
    final class Response {
        private static final Response DEFAULT = new Response(null);
        private final String html;

        private Response(String html) {
            this.html = html;
        }

        /**
         * Displays the given HTML content.
         *
         * @throws NullPointerException     if {@code html} is {@code null}
         * @throws IllegalArgumentException if {@code html} is empty
         */
        public static Response show(String html) {
            Objects.requireNonNull(html, "html");
            if (html.isEmpty()) throw new IllegalArgumentException("html must not be empty");
            return new Response(html);
        }

        /** Displays the engine's built-in error page. */
        public static Response showDefault() {
            return DEFAULT;
        }

        /** Returns the HTML to display, or empty if {@code showDefault()} was selected. */
        public Optional<String> html() {
            return Optional.ofNullable(html);
        }
    }
}
