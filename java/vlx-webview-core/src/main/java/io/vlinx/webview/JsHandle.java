package io.vlinx.webview;

/**
 * Handle to a JavaScript object retained in the renderer process.
 *
 * <p>Objects and arrays are not copied across processes by value; Java receives a handle ID plus
 * a JSON snapshot, and {@link #id()} identifies the live reference for subsequent property access,
 * method invocation, or release.
 *
 * <p><b>Handles must be released.</b> Until {@link Browser#releaseJsHandle} is called, the renderer
 * process pins the underlying object and everything reachable from it. Navigating to a new page
 * recreates the V8 context and automatically discards handles belonging to the previous context,
 * bounding any leak to the lifetime of the current page.
 *
 * @param id       handle ID used when releasing or operating on the object
 * @param typeName JavaScript type name: one of {@code Object}, {@code Array}, {@code Function}, {@code Date}, or {@code Promise}
 * @param json     {@code JSON.stringify} snapshot, or empty string for cyclic objects, functions, and other non-serializable values
 */
public record JsHandle(long id, String typeName, String json) {

    @Override
    public String toString() {
        return json.isEmpty() ? typeName + "#" + id : typeName + "#" + id + " " + json;
    }
}
