package io.vlinx.webview.scheme;

/**
 * Handler for custom URL schemes, serving responses when pages request URLs such as {@code app://...}.
 *
 * <p>Corresponds to JxBrowser's {@code InterceptUrlRequestCallback}. Common use cases include
 * serving bundled UI assets (HTML, scripts, images) from a JAR or exposing an internal endpoint
 * accessible only to embedded pages.
 *
 * <h2>Declare Scheme Names Before Launch</h2>
 *
 * <p><b>Scheme names must be declared before launching the browser</b> via
 * {@code BrowserOptions.Builder.customScheme(...)}. This is a hard CEF requirement: custom schemes
 * must be registered prior to engine initialization and cannot be added at runtime. Handlers
 * themselves may be swapped at any time, but registering a handler for an undeclared scheme has no
 * effect.
 *
 * <h2>Threading Model</h2>
 *
 * <p>Invoked on the browser instance's event thread (like {@code JsFunction}). <b>Avoid blocking or
 * long-running work inside this handler</b> because the event thread also dispatches browser events
 * and completes request futures. Preload large assets or use a separate executor if heavy I/O is
 * needed.
 *
 * <p>Returning {@code null} declines the request and results in a 404 response to the page.
 * Throwing an exception also produces a 404 response and logs the error to {@code stderr}.
 */
@FunctionalInterface
public interface SchemeHandler {

    SchemeResponse handle(SchemeRequest request);
}
