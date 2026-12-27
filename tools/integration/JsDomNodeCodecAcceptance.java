package io.vlinx.webview;

import io.vlinx.webview.dom.Dom;
import io.vlinx.webview.dom.DomTransport;
import io.vlinx.webview.dom.Node;
import io.vlinx.webview.protocol.BodyReader;
import io.vlinx.webview.protocol.BodyWriter;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;

/** Codec and owner rejection checks; no renderer or product runtime. */
public final class JsDomNodeCodecAcceptance {
    private static int checks;
    private static void check(String label, boolean condition) {
        if (!condition) throw new AssertionError(label);
        checks++;
        System.out.println("PASS " + label);
    }
    private static void rejects(String label, Class<? extends RuntimeException> type, Runnable action) {
        try { action.run(); }
        catch (RuntimeException failure) {
            if (!type.isInstance(failure)) throw failure;
            check(label, true); return;
        }
        throw new AssertionError(label);
    }
    private static Dom dom() {
        return new Dom(new DomTransport() {
            public byte[] call(byte[] bytes) { throw new AssertionError("No DOM calls expected"); }
            public void release(byte[] bytes) { }
            public <T> CompletableFuture<T> async(Callable<T> task) { throw new AssertionError(); }
        });
    }
    private static BodyReader reader(long handle, int type, long context) {
        return new BodyReader(new BodyWriter().u8(10).i64(handle).i32(type)
                .string("#document-fragment").i64(context).toBytes());
    }
    public static void main(String[] args) {
        Dom owner = dom();
        Node node = (Node) JsValues.read(reader(7, 11, 9), JsHandle::new, owner::materializeJavaScriptNode);
        check("node fields decoded", node.type().code() == 11 && node.nodeName().equals("#document-fragment"));
        check("identity reused", node == JsValues.read(reader(7, 11, 9), JsHandle::new, owner::materializeJavaScriptNode));
        BodyWriter writer = new BodyWriter();
        JsValues.write(writer, node, ignored -> 0, owner::writeJavaScriptNode);
        check("node codec round trip", node == JsValues.read(new BodyReader(writer.toBytes()), JsHandle::new, owner::materializeJavaScriptNode));
        rejects("missing owner read", IllegalStateException.class, () -> JsValues.read(reader(7, 11, 9)));
        rejects("missing owner write", IllegalArgumentException.class, () -> JsValues.write(new BodyWriter(), node));
        rejects("zero handle", IllegalStateException.class, () -> JsValues.read(reader(0, 11, 9), JsHandle::new, owner::materializeJavaScriptNode));
        rejects("zero context", IllegalStateException.class, () -> JsValues.read(reader(7, 11, 0), JsHandle::new, owner::materializeJavaScriptNode));
        rejects("invalid node type", IllegalStateException.class, () -> JsValues.read(reader(7, 13, 9), JsHandle::new, owner::materializeJavaScriptNode));
        Dom other = dom();
        rejects("foreign Browser owner", IllegalArgumentException.class, () -> JsValues.write(new BodyWriter(), node, ignored -> 0, other::writeJavaScriptNode));
        node.close();
        rejects("explicit close before serialization", ObjectClosedException.class, () -> JsValues.write(new BodyWriter(), node, ignored -> 0, owner::writeJavaScriptNode));
        owner.onContextGone(9);
        rejects("revoked context cannot revive", ObjectClosedException.class, () -> JsValues.read(reader(8, 11, 9), JsHandle::new, owner::materializeJavaScriptNode));
        owner.onContextGone(99);
        rejects("revoke before first result", ObjectClosedException.class, () -> JsValues.read(reader(10, 11, 99), JsHandle::new, owner::materializeJavaScriptNode));
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
