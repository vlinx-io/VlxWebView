package io.vlinx.webview.js;

/**
 * Performs JSON parsing and serialization inside a frame's JavaScript context, obtained via
 * {@code frame.json()}. Unlike the pure-Java {@link io.vlinx.webview.Json} utility, {@link #parse}
 * returns live in-page objects ({@link JsObject}) and {@link #stringify} serializes an in-page
 * {@link JsObject}.
 */
public interface Json {

    /**
     * Evaluates {@code JSON.parse} in the page. Objects and arrays are returned as
     * {@link JsObject} / {@link JsArray}, and primitives are returned directly.
     */
    <T> T parse(String json);

    /** Evaluates {@code JSON.stringify} on an object in the page. */
    String stringify(JsObject object);
}
