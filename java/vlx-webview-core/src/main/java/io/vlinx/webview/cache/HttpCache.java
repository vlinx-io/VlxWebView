package io.vlinx.webview.cache;

import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.MessageType;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * HTTP cache service, obtained via {@code browser.httpCache()}. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.cache.HttpCache}.
 *
 * <p>Provides full cache clearing. JxBrowser also offers a time-range overload ({@code clear(TimeRange)}),
 * which is not provided because CEF's {@code ClearHttpCache} does not accept a time-range parameter.
 */
public final class HttpCache implements io.vlinx.webview.profile.ProfileService {

    /** The owning profile; see {@link io.vlinx.webview.profile.ProfileService}. */
    private volatile io.vlinx.webview.profile.Profile owningProfile;

    @Override
    public io.vlinx.webview.profile.Profile profile() {
        return owningProfile;
    }

    /** Sets the owning profile. <b>For internal use only.</b> */
    public void profile(io.vlinx.webview.profile.Profile profile) {
        this.owningProfile = profile;
    }


    private final HostChannel channel;

    public HttpCache(HostChannel channel) {
        this.channel = channel;
    }

    /**
     * Clears the HTTP cache. The returned future completes only after the cache has actually been cleared,
     * not merely when the request is dispatched.
     *
     * <p>Clears the on-disk HTTP cache without affecting cookies, {@code localStorage}, or other site storage.
     */
    public CompletableFuture<Void> clear() {
        return channel.send(MessageType.CACHE_CLEAR, new byte[0]).thenAccept(response -> {
            if (response.type() == MessageType.ERROR) {
                throw new CompletionException(
                        new IOException("Host error: " + response.reader().string()));
            }
        });
    }
}
