package io.vlinx.webview.js;

/** Handle to a live JavaScript {@code ArrayBuffer} inside a page. For a TypedArray, read its {@code .buffer} property first. */
public class JsArrayBuffer extends JsObject {

    JsArrayBuffer(JsTransport transport, long id, String typeName, String json) {
        super(transport, id, typeName, json);
    }

    public long length() {
        Object value = await(op(JsObjects.OP_GET_PROPERTY, "byteLength"));
        return value instanceof Number number ? number.longValue() : 0;
    }

    /** Copies the entire buffer contents to a Java byte array. */
    public byte[] bytes() {
        Object value = await(op(JsObjects.OP_ARRAY_BUFFER_BYTES, ""));
        return value instanceof byte[] bytes ? bytes : new byte[0];
    }
}
