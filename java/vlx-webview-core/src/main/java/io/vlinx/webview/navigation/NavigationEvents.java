package io.vlinx.webview.navigation;

import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.navigation.event.FrameDocumentLoadFinished;
import io.vlinx.webview.navigation.event.FrameLoadFailed;
import io.vlinx.webview.navigation.event.FrameLoadFinished;
import io.vlinx.webview.navigation.event.LoadFinished;
import io.vlinx.webview.navigation.event.LoadProgressChanged;
import io.vlinx.webview.navigation.event.LoadStarted;
import io.vlinx.webview.navigation.event.NavigationEvent;
import io.vlinx.webview.navigation.event.NavigationFinished;
import io.vlinx.webview.navigation.event.NavigationRedirected;
import io.vlinx.webview.navigation.event.NavigationStarted;
import io.vlinx.webview.navigation.event.NavigationStopped;
import io.vlinx.webview.net.NetError;

/** Maps {@link BrowserEvent} variants to JxBrowser-shaped typed navigation events; server redirects map to {@link NavigationRedirected}. */
final class NavigationEvents {

    private NavigationEvents() {
    }

    static NavigationEvent of(Navigation navigation, BrowserEvent event) {
        if (event instanceof BrowserEvent.LoadStarted) return new Started(navigation);
        if (event instanceof BrowserEvent.LoadFinished) return new Finished(navigation);
        if (event instanceof BrowserEvent.NavigationStopped) return new Stopped(navigation);
        if (event instanceof BrowserEvent.LoadProgressChanged e) return new Progress(navigation, e.progress());
        if (event instanceof BrowserEvent.FrameLoadFinished e) return new FrameFinished(navigation, e.frame(), e.url());
        if (event instanceof BrowserEvent.FrameDocumentLoadFinished e) return new DocumentFinished(navigation, e.frame());
        if (event instanceof BrowserEvent.FrameLoadFailed e) {
            return new FrameFailed(navigation, e.frame(), e.url(), NetError.fromCode(e.errorCode()));
        }
        if (event instanceof BrowserEvent.NavigationStarted e) {
            return e.serverRedirect() ? new Redirected(navigation, e.url())
                    : new NavStarted(navigation, e.url(), e.sameDocument(), e.inMainFrame());
        }
        if (event instanceof BrowserEvent.NavigationFinished e) {
            NetError error = NetError.fromCode(e.errorCode());
            // Match Chromium: only navigations that committed an engine error page count as error pages; uncommitted ones (aborted or superseded) do not
            return new NavFinished(navigation, e.frame(), e.url(), e.sameDocument(), e.fragmentNavigation(), e.inMainFrame(),
                    e.serverRedirect(), e.committed(), e.committed() && error != NetError.OK, error);
        }
        return null;
    }

    private record Started(Navigation navigation) implements LoadStarted { }

    private record Finished(Navigation navigation) implements LoadFinished { }

    private record Stopped(Navigation navigation) implements NavigationStopped { }

    private record Progress(Navigation navigation, double progress) implements LoadProgressChanged { }

    private record FrameFinished(Navigation navigation, Frame frame, String url) implements FrameLoadFinished { }

    private record DocumentFinished(Navigation navigation, Frame frame) implements FrameDocumentLoadFinished { }

    private record FrameFailed(Navigation navigation, Frame frame, String url, NetError error) implements FrameLoadFailed { }

    private record Redirected(Navigation navigation, String destinationUrl) implements NavigationRedirected { }

    private record NavStarted(Navigation navigation, String url, boolean isSameDocument, boolean isInMainFrame)
            implements NavigationStarted { }

    private record NavFinished(Navigation navigation, Frame frame, String url, boolean isSameDocument, boolean isFragmentNavigation,
                               boolean isInMainFrame, boolean isServerRedirect, boolean hasCommitted, boolean isErrorPage,
                               NetError error) implements NavigationFinished { }
}
