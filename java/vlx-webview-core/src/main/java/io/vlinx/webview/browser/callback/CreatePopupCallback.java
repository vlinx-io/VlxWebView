package io.vlinx.webview.browser.callback;

import java.util.Objects;

/**
 * Invoked when a page requests a popup window ({@code window.open}, {@code target="_blank"}) to decide
 * whether to create or suppress it. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.browser.callback.CreatePopupCallback}. Register with
 * {@code browser.set(CreatePopupCallback.class, ...)}.
 *
 * <p>Applies only to browsers created within an {@link io.vlinx.webview.Engine}: the created popup is a
 * full browser instance in the same engine with a live {@code window.opener} reference, and is handed
 * off to {@link OpenPopupCallback} once created. Registering either this callback or
 * {@link OpenPopupCallback} enables this flow; when neither is registered, {@code BrowserOptions.popupPolicy}
 * governs popup handling.
 *
 * <p>The engine blocks while waiting for this response, so the callback must return promptly and
 * <b>must not call synchronous methods on this browser</b>; if no response arrives within 5 seconds,
 * the popup is suppressed. If the callback throws an exception or returns {@code null}, the popup is
 * suppressed.
 */
public interface CreatePopupCallback extends BrowserSyncCallback<CreatePopupCallback.Params, CreatePopupCallback.Response> {

    /** Parameters of the popup creation request. */
    interface Params {

        /** Target URL to open in the popup, or an empty string if {@code window.open()} omitted the URL. */
        String targetUrl();

        /** Target frame name (the second argument to {@code window.open}), or an empty string if omitted. */
        String targetName();
    }

    /** Popup creation decision. */
    final class Response {
        private static final Response CREATE = new Response(true);
        private static final Response SUPPRESS = new Response(false);

        private final boolean create;

        private Response(boolean create) {
            this.create = create;
        }

        /** Allows creating the popup browser. */
        public static Response create() {
            return CREATE;
        }

        /** Suppresses the popup; {@code window.open} returns {@code null} to the page. */
        public static Response suppress() {
            return SUPPRESS;
        }

        /** Returns {@code true} if the popup should be created. */
        public boolean isCreate() {
            return create;
        }

        @Override
        public String toString() {
            return create ? "create" : "suppress";
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Response response && response.create == create;
        }

        @Override
        public int hashCode() {
            return Objects.hashCode(create);
        }
    }
}
