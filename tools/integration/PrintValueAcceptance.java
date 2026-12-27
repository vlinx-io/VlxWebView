package io.vlinx.webview.integration;

import io.vlinx.webview.print.*;
import io.vlinx.webview.protocol.*;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

/** Pure printing values and their existing PDF payload; no printer or CEF is started. */
public final class PrintValueAcceptance {
    private static int checks;
    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        checks++; System.out.println("PASS " + name);
    }
    private static boolean rejects(Runnable action) {
        try { action.run(); return false; }
        catch (IllegalArgumentException expected) { return true; }
    }
    private static boolean castFails(Runnable action) {
        try { action.run(); return false; }
        catch (ClassCastException expected) { return true; }
    }
    private static final class Capture implements HostChannel {
        int type; byte[] body;
        public CompletableFuture<Message> send(int type, byte[] body) {
            this.type = type; this.body = body;
            return CompletableFuture.completedFuture(Message.event(MessageType.OK, new byte[0]));
        }
    }
    private static BodyReader pdf(Capture capture, PageLayout settings) {
        new PdfPrintEngine(capture).print(Path.of("synthetic-print-value.pdf"), settings).join();
        check("existing PDF request kind", capture.type == MessageType.PRINT_PDF);
        BodyReader r = new BodyReader(capture.body);
        r.string(); r.u8(); r.u8(); r.f64(); r.f64(); r.f64(); r.u8();
        return r;
    }
    public static void main(String[] args) {
        check("public printing interfaces", PageMargins.class.isInterface()
                && PageMargins.CustomMargins.class.isInterface()
                && PageRange.class.isInterface() && Scaling.class.isInterface()
                && Scaling.CustomScaling.class.isInterface());
        check("default margins model", PageMargins.defaultMargins().kind() == PageMargins.Kind.DEFAULT);
        check("none margins model", PageMargins.none().kind() == PageMargins.Kind.NONE);
        var m = PageMargins.of(72, 144, 216, 288);
        check("left points", m.left() == 72);
        check("right points", m.right() == 144);
        check("top points", m.top() == 216);
        check("bottom points", m.bottom() == 288);
        check("zero points", PageMargins.of(0, 0, 0, 0).bottom() == 0);
        check("negative left", rejects(() -> PageMargins.of(-1, 0, 0, 0)));
        check("negative right", rejects(() -> PageMargins.of(0, -1, 0, 0)));
        check("negative top", rejects(() -> PageMargins.of(0, 0, -1, 0)));
        check("negative bottom", rejects(() -> PageMargins.of(0, 0, 0, -1)));
        var range = PageRange.of(1, 3);
        check("first page getter", range.from() == 1);
        check("last page getter", range.to() == 3);
        check("single page", PageRange.of(2, 2).from() == 2 && PageRange.of(2, 2).to() == 2);
        check("page zero rejected", rejects(() -> PageRange.of(0, 3)));
        check("negative page rejected", rejects(() -> PageRange.of(-1, 3)));
        check("reversed pages rejected", rejects(() -> PageRange.of(3, 2)));
        check("default scaling model", !(Scaling.defaultScaling() instanceof Scaling.CustomScaling));
        check("minimum scale", Scaling.custom(10).scaleFactor() == 10);
        check("normal scale", Scaling.custom(100).scaleFactor() == 100);
        check("maximum scale", Scaling.custom(200).scaleFactor() == 200);
        check("below minimum rejected", rejects(() -> Scaling.custom(9)));
        check("above maximum rejected", rejects(() -> Scaling.custom(201)));
        check("empty margins client casts", castFails(() -> new PageMargins.CustomMargins() {}.left()));
        check("empty range client casts", castFails(() -> new PageRange() {}.from()));
        check("empty scaling client casts", castFails(() -> new Scaling.CustomScaling() {}.scaleFactor()));
        Capture c = new Capture();
        BodyReader r = pdf(c, PageLayout.defaults().withMargins(m));
        check("custom points PDF mode and direction", r.i32() == 2
                && r.f64() == 3.0 && r.f64() == 2.0 && r.f64() == 4.0 && r.f64() == 1.0);
        r = pdf(c, PageLayout.defaults().withMargins(PageMargins.ofMillimeters(10.125)));
        check("millimeter extension preserves physical precision", r.i32() == 2
                && Math.abs(r.f64() - 10.125 / 25.4) < 1e-12);
        r = pdf(c, PageLayout.defaults().withMargins(PageMargins.none()));
        check("no margins PDF mode", r.i32() == 1 && r.f64() == 0 && r.f64() == 0
                && r.f64() == 0 && r.f64() == 0);
        PageMargins.CustomMargins client = new PageMargins.CustomMargins() {
            public int left() { return 18; } public int right() { return 36; }
            public int top() { return 54; } public int bottom() { return 72; }
        };
        r = pdf(c, PageLayout.defaults().withMargins(client));
        check("customer margins consumed through public getters", r.i32() == 2
                && r.f64() == .75 && r.f64() == .5 && r.f64() == 1 && r.f64() == .25);
        check("typed scaling to existing PDF multiplier",
                PageLayout.defaults().withScaling(Scaling.custom(125)).scale() == 1.25);
        check("typed range to existing range payload",
                PageLayout.defaults().withPageRange(range).pageRanges().equals("1-3"));
        System.out.println("CHECKS=" + checks + " FAILURES=0");
        System.out.println("RESULT PRINT_VALUES_PASS");
    }
}
