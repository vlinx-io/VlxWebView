package io.vlinx.webview.js;

import java.util.Optional;

/**
 * Represents a JavaScript {@code Symbol} in a page. It is backed by an object handle and can be
 * passed as a property key to methods such as {@link JsObject#property(JsSymbol)}.
 *
 * <p><b>Primitive Symbols cannot cross CEF's V8 value wrapper directly</b> (which only models
 * {@code undefined}, {@code null}, booleans, numbers, dates, strings, and objects), so a Symbol
 * must be returned in boxed object form: {@code Object(sym)} in the page.
 * {@link JsObject#ownPropertySymbols()} boxes symbols automatically; when retrieving a Symbol via
 * {@code executeJavaScript}, wrap it as {@code Object(window.mySymbol)} (returning an unboxed
 * primitive Symbol produces a descriptive {@link io.vlinx.webview.JsException}). JavaScript
 * automatically unboxes wrapper objects when used as property keys.
 */
public class JsSymbol extends JsObject {

    JsSymbol(JsTransport transport, long id, String typeName, String json) {
        super(transport, id, typeName, json);
    }

    /** Returns the description string passed to {@code Symbol('xxx')}, or empty if created without a description. */
    public Optional<String> description() {
        Object value = await(op(JsObjects.OP_APPLY, "(function (s) { return s.description; })"));
        return value instanceof String text ? Optional.of(text) : Optional.empty();
    }
}
