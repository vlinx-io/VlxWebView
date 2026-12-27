package io.vlinx.webview.navigation.callback;

import io.vlinx.webview.callback.SyncCallback;
import io.vlinx.webview.net.NetError;
import java.util.Objects;
import java.util.Optional;

/**
 * Invoked when a main-frame load fails due to a network error (e.g., connection refused or DNS
 * resolution failure) and the engine is about to display its built-in error page. Register via
 * {@code browser.navigation().set(ShowNetErrorPageCallback.class, ...)}; corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.navigation.callback.ShowNetErrorPageCallback}.
 *
 * <p>Runs on a dedicated callback thread. Returning {@link Response#show(String)} replaces the
 * error page content with the given HTML while preserving the failed load's URL and history entry;
 * throwing an exception or returning {@code null} is treated as {@link Response#showDefault()}.
 * Server 4xx/5xx responses with an empty body are handled by {@link ShowHttpErrorPageCallback}.
 *
 * <p><b>Difference from JxBrowser:</b> The engine's built-in error page is shown initially and
 * replaced once this callback responds, which may cause a brief flash.
 */
public interface ShowNetErrorPageCallback extends NavigationCallback, SyncCallback<ShowNetErrorPageCallback.Params, ShowNetErrorPageCallback.Response> {

    /** Parameters for the failed network load. */
    interface Params {

        /** The URL that failed to load. */
        String url();

        /** The network error that caused the failure. */
        NetError error();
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
