package io.vlinx.webview;

import java.util.List;

/**
 * A Java function callable from web pages. Once registered via {@link Browser#bindFunction},
 * page scripts can invoke {@code window.vlx.<name>(args...)} and receive a Promise.
 *
 * <p>Arguments follow the same type mapping as {@link Browser#executeJavaScript}: numbers arrive as
 * {@code Integer} or {@code Double}, strings as {@code String}, booleans as {@code Boolean},
 * {@code null} and {@code undefined} as {@code null}, and objects or arrays as {@link JsHandle}
 * (carrying JSON snapshots without holding live renderer handles).
 *
 * <p>Supported return values are {@code null}, {@code Boolean}, numbers, {@code String}, and
 * {@link java.util.concurrent.CompletionStage}. Returning an incomplete {@code CompletionStage}
 * keeps the page-side Promise pending until the stage completes. Throwing an exception rejects
 * the page-side Promise with the exception's {@code toString()}.
 *
 * <p><b>Do not block here.</b> Invocations run on the Browser event thread, which also dispatches
 * load events and completes other requests. Offload slow work to a separate executor and return
 * a {@code CompletableFuture}.
 */
@FunctionalInterface
public interface JsFunction {

    Object call(List<Object> arguments) throws Exception;
}
