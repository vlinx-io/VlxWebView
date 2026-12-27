package io.vlinx.webview.js;

/**
 * A Java callback exposed as a callable JavaScript function inside a page.
 *
 * <p>When passed into a page (via {@code JsObject.putProperty}, function arguments, or other JS
 * bridge calls), JavaScript receives a callable function object. Calling that function in JS
 * synchronously invokes {@link #invoke}, marshals the return value back to JavaScript using standard
 * type conversions, and propagates any thrown Java exception as a synchronous JavaScript exception.
 *
 * <p>Callbacks run on the browser's event thread while the render process is blocked waiting for
 * the return value: avoid long-running work and do not synchronously evaluate scripts on the same
 * page from inside this callback.
 */
@FunctionalInterface
public interface JsFunctionCallback {

    /**
     * Invoked when JavaScript calls this function.
     *
     * @param args arguments passed from JavaScript, converted to Java values via standard type mapping
     * @return value to return to JavaScript
     */
    Object invoke(Object... args);
}
