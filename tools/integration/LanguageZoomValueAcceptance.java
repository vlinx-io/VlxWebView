package io.vlinx.webview.integration;

import io.vlinx.webview.spellcheck.Language;
import io.vlinx.webview.zoom.ZoomLevel;

/** Pure value contracts only; no dictionary, downloads, OS configuration or page zoom. */
public final class LanguageZoomValueAcceptance {
    private static int checks;
    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name); checks++;
    }
    private static boolean invalid(Runnable action) {
        try { action.run(); return false; } catch (IllegalArgumentException expected) { return true; }
    }
    public static void main(String[] args) {
        for (String blank : new String[] {"", " ", "\t\n"}) {
            check("blank code rejected " + checks, invalid(() -> Language.of(blank, "US")));
            check("blank region rejected " + checks, invalid(() -> Language.of("en", blank)));
        }
        check("valid language preserves normalization", Language.of("EN", "us").tag().equals("en-US"));
        check("positive zero factory allowed", Double.doubleToRawLongBits(ZoomLevel.of(+0.0).value()) == 0);
        check("NaN factory allowed", Double.isNaN(ZoomLevel.of(Double.NaN).value()));
        check("positive infinity factory allowed", ZoomLevel.of(Double.POSITIVE_INFINITY).value() == Double.POSITIVE_INFINITY);
        check("negative zero rejected", invalid(() -> ZoomLevel.of(-0.0)));
        check("negative finite rejected", invalid(() -> ZoomLevel.of(-1.0)));
        check("negative infinity rejected", invalid(() -> ZoomLevel.of(Double.NEGATIVE_INFINITY)));
        check("exact constant reused", ZoomLevel.of(1.0) == ZoomLevel.P_100);
        check("near constant reused", ZoomLevel.of(1.0005) == ZoomLevel.P_100);
        check("outside tolerance retains value", ZoomLevel.of(1.0015).value() == 1.0015);
        System.out.println("RESULT " + checks + "/0");
    }
}
