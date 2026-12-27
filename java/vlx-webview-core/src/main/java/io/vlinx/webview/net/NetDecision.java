package io.vlinx.webview.net;

/**
 * An interceptor's decision for an outgoing request: proceed as-is, proceed with overrides,
 * cancel, or respond locally.
 *
 * <p>Combines JxBrowser's {@code BeforeUrlRequestCallback.Response} (proceed, redirect, cancel)
 * and {@code InterceptUrlRequestCallback.Response.intercept} (respond locally) into a single
 * callback return type.
 */
public sealed interface NetDecision {

    /** Proceeds with the request unmodified. */
    static NetDecision proceed() {
        return Proceed.AS_IS;
    }

    /** Modifies the request (URL, headers, or upload data) and proceeds. */
    static NetDecision proceed(RequestOverride override) {
        return new Proceed(override);
    }

    /** Redirects the request to a new URL. Shorthand for {@code proceed(RequestOverride.toUrl(url))}. */
    static NetDecision redirect(String url) {
        return new Proceed(RequestOverride.toUrl(url));
    }

    /** Cancels the request. The resource fails to load in the page as if the network connection failed. */
    static NetDecision cancel() {
        return Cancel.INSTANCE;
    }

    /** Bypasses the network and fulfills the request with a synthetic Java response. */
    static NetDecision respond(InterceptedResponse response) {
        return new Respond(response);
    }

    /** @param override request modifications, or {@code null} to proceed as-is */
    record Proceed(RequestOverride override) implements NetDecision {
        static final Proceed AS_IS = new Proceed(null);
    }

    record Cancel() implements NetDecision {
        static final Cancel INSTANCE = new Cancel();
    }

    record Respond(InterceptedResponse response) implements NetDecision {
    }
}
