package io.vlinx.webview.net;

/**
 * Callback invoked before each matching request is sent to decide how to handle it.
 *
 * <p>Corresponds to JxBrowser's {@code BeforeUrlRequestCallback}.
 *
 * <h2>Asynchronous Suspension</h2>
 *
 * <p>Unlike DOM events--where blocking the renderer main thread would deadlock {@code preventDefault}
 * replies--CEF network resource callbacks natively support asynchronous continuation. The host parks
 * the request without blocking any native thread, allowing Java to take as long as needed to decide.
 *
 * <p>Performing slow work inside this callback will not stall the host process, though it <b>will
 * hold up the individual request</b> until a decision is returned.
 *
 * <h2>Threading</h2>
 *
 * <p>By default, runs on the browser instance's event thread alongside other event listeners.
 * Because that thread also dispatches events and completes request futures, offload blocking or
 * CPU-heavy work to a dedicated executor using
 * {@link Network#intercept(NetInterceptor, java.util.concurrent.Executor, String...)}.
 *
 * <p>Throwing an exception falls back to {@link NetDecision#proceed()} and logs a line to {@code System.err}.
 */
@FunctionalInterface
public interface NetInterceptor {

    NetDecision decide(NetRequest request);
}
