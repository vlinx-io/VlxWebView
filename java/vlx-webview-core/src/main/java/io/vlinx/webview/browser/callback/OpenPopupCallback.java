package io.vlinx.webview.browser.callback;

/**
 * Invoked after a popup browser has been created so the caller can display or track it (e.g. attach it
 * to a UI window). Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.browser.callback.OpenPopupCallback}. Register with
 * {@code browser.set(OpenPopupCallback.class, ...)}.
 *
 * <p>Applies only to browsers created within an {@link io.vlinx.webview.Engine}; see
 * {@link CreatePopupCallback}. The callback executes on a dedicated thread once the popup browser is
 * connected and ready for use, though its initial URL may still be loading.
 */
public interface OpenPopupCallback extends BrowserSyncCallback<OpenPopupCallback.Params, OpenPopupCallback.Response> {

    /** Parameters of the newly created popup browser. */
    interface Params {

        /** Newly created popup browser, sharing the same engine and profile as its opener. */
        io.vlinx.webview.Browser popupBrowser();

        /** Initial popup bounds requested by the page (in logical pixels), defaulting to the opener's size if unspecified. */
        io.vlinx.webview.ui.Rect initialBounds();

        /** Device scale factor of the popup, matching its opener browser. */
        double scaleFactor();
    }

    /** Callback response. */
    final class Response {
        private static final Response PROCEED = new Response();

        private Response() {
        }

        /** Proceeds and allows the popup browser to continue loading normally. */
        public static Response proceed() {
            return PROCEED;
        }

        @Override
        public String toString() {
            return "proceed";
        }
    }
}
