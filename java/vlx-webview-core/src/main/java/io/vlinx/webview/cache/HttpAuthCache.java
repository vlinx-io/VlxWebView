package io.vlinx.webview.cache;

import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.MessageType;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * HTTP authentication credentials cached by Chromium, obtained via {@code browser.httpAuthCache()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.cache.HttpAuthCache}.
 *
 * <p>Once a username and password have been supplied for a site, subsequent requests to the same site
 * automatically reuse the cached credentials without prompting again. Clearing this cache causes the next
 * request to invoke {@code browser.network().setAuthHandler(...)} again.
 */
public final class HttpAuthCache implements io.vlinx.webview.profile.ProfileService {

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


    /** Matches BrowserOp::kClearHttpAuth in host-side browser_ops.h. */
    private static final int OP_CLEAR_HTTP_AUTH = 3;

    private final HostChannel channel;
    private final java.util.function.BooleanSupplier mustNotBlock;

    public HttpAuthCache(HostChannel channel) {
        this(channel, () -> false);
    }

    /** @param mustNotBlock returns {@code true} when the current thread must not block waiting for the host (control channel reader thread or callback thread) */
    public HttpAuthCache(HostChannel channel, java.util.function.BooleanSupplier mustNotBlock) {
        this.channel = channel;
        this.mustNotBlock = mustNotBlock;
    }

    /**
     * Clears all cached authentication credentials and blocks until completion. Equivalent to JxBrowser's {@code HttpAuthCache.clear()}.
     *
     * @throws IllegalStateException if invoked on a thread that must not block, or if the host fails to respond
     */
    public void clear() {
        io.vlinx.webview.protocol.SyncWait.await(clearAsync(), mustNotBlock, "clearing HTTP auth cache");
    }

    /** Asynchronously clears all cached authentication credentials without blocking. */
    public CompletableFuture<Void> clearAsync() {
        byte[] body = new BodyWriter().i32(OP_CLEAR_HTTP_AUTH).string("").toBytes();
        return channel.send(MessageType.BROWSER_OP, body).thenAccept(response -> {
            if (response.type() == MessageType.ERROR) {
                throw new CompletionException(
                        new IOException("Host error: " + response.reader().string()));
            }
        });
    }
}
