package io.vlinx.webview.navigation.callback;

import io.vlinx.webview.callback.SyncCallback;

/**
 * Invoked before a navigation starts to decide whether to proceed or ignore it. Corresponds to
 * JxBrowser's {@code com.teamdev.jxbrowser.navigation.callback.StartNavigationCallback}.
 * Register via {@code browser.navigation().set(StartNavigationCallback.class, ...)}. Invoked for
 * main-frame and subframe navigations as well as redirects.
 *
 * <p>The engine blocks while waiting for this response, so the callback should return promptly;
 * <b>do not invoke synchronous methods on this browser from within the callback</b>. If no response
 * arrives within 5 seconds, or if the callback throws an exception or returns {@code null}, the
 * navigation proceeds normally. Ignored navigations do not emit {@code NavigationStarted}.
 */
public interface StartNavigationCallback extends NavigationCallback, SyncCallback<StartNavigationCallback.Params, StartNavigationCallback.Response> {

    /** Parameters for the navigation request. */
    interface Params {

        /** The target URL of the navigation. */
        String url();

        /** Returns {@code true} if this navigation is a redirect. */
        boolean isRedirect();

        /** Returns {@code true} if this navigation targets the main frame. */
        boolean isMainFrame();
    }

    /** Callback response deciding whether to start or ignore the navigation. */
    final class Response {
        private static final Response START = new Response(true);
        private static final Response IGNORE = new Response(false);

        private final boolean start;

        private Response(boolean start) {
            this.start = start;
        }

        /** Proceeds with the navigation normally. */
        public static Response start() {
            return START;
        }

        /** Ignores the navigation and keeps the current page unchanged. */
        public static Response ignore() {
            return IGNORE;
        }

        /** Returns {@code true} if the navigation should proceed. */
        public boolean isStart() {
            return start;
        }

        @Override
        public String toString() {
            return start ? "start" : "ignore";
        }
    }
}
