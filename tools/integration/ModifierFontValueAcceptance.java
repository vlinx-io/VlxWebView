package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.ui.FontName;
import io.vlinx.webview.ui.FontSizeInPixels;
import io.vlinx.webview.ui.KeyModifiers;
import io.vlinx.webview.ui.MouseModifiers;
import io.vlinx.webview.ui.Point;
import io.vlinx.webview.ui.event.MouseEntered;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * KeyModifiers, MouseModifiers, FontName and FontSizeInPixels value contracts, plus one real-page
 * check that every KeyModifiers flag (AltGraph included) reaches a page event when injected.
 */
public final class ModifierFontValueAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean iae(Runnable action) {
        try { action.run(); return false; }
        catch (IllegalArgumentException expected) { return true; }
    }

    private static void keyModifiers() {
        KeyModifiers none = KeyModifiers.newBuilder().build();
        check("key default all up", !none.isAltDown() && !none.isAltGraphDown() && !none.isShiftDown()
                && !none.isControlDown() && !none.isMetaDown());
        KeyModifiers.Builder builder = KeyModifiers.newBuilder();
        check("altDown returns builder", builder.altDown(true) == builder);
        check("altGraphDown returns builder", builder.altGraphDown(true) == builder);
        check("shiftDown returns builder", builder.shiftDown(true) == builder);
        check("controlDown returns builder", builder.controlDown(true) == builder);
        check("metaDown returns builder", builder.metaDown(true) == builder);
        KeyModifiers all = builder.build();
        check("all flags set", all.isAltDown() && all.isAltGraphDown() && all.isShiftDown()
                && all.isControlDown() && all.isMetaDown());
        // Each flag independently, so a getter cannot read another field.
        String[] names = {"alt", "altGraph", "shift", "control", "meta"};
        for (int i = 0; i < 5; i++) {
            KeyModifiers one = KeyModifiers.newBuilder().altDown(i == 0).altGraphDown(i == 1)
                    .shiftDown(i == 2).controlDown(i == 3).metaDown(i == 4).build();
            boolean[] got = {one.isAltDown(), one.isAltGraphDown(), one.isShiftDown(),
                    one.isControlDown(), one.isMetaDown()};
            boolean only = true;
            for (int j = 0; j < 5; j++) only &= got[j] == (i == j);
            check("only " + names[i] + " set", only);
        }
        builder.altDown(false).metaDown(false);
        KeyModifiers next = builder.build();
        check("build is a snapshot", all.isAltDown() && all.isMetaDown() && !next.isAltDown() && !next.isMetaDown());
        check("builder can clear flags", next.isAltGraphDown() && next.isShiftDown() && next.isControlDown());
        check("independent builders", !KeyModifiers.newBuilder().build().isShiftDown());
    }

    private static void mouseModifiers() {
        MouseModifiers none = MouseModifiers.newBuilder().build();
        check("mouse default all up", !none.isPrimaryButtonDown() && !none.isMiddleButtonDown()
                && !none.isSecondaryButtonDown());
        MouseModifiers.Builder builder = MouseModifiers.newBuilder();
        check("primaryButtonDown returns builder", builder.primaryButtonDown(true) == builder);
        check("middleButtonDown returns builder", builder.middleButtonDown(true) == builder);
        check("secondaryButtonDown returns builder", builder.secondaryButtonDown(true) == builder);
        MouseModifiers all = builder.build();
        check("all buttons down", all.isPrimaryButtonDown() && all.isMiddleButtonDown() && all.isSecondaryButtonDown());
        String[] names = {"primary", "middle", "secondary"};
        for (int i = 0; i < 3; i++) {
            MouseModifiers one = MouseModifiers.newBuilder().primaryButtonDown(i == 0)
                    .middleButtonDown(i == 1).secondaryButtonDown(i == 2).build();
            check("only " + names[i] + " down", one.isPrimaryButtonDown() == (i == 0)
                    && one.isMiddleButtonDown() == (i == 1) && one.isSecondaryButtonDown() == (i == 2));
        }
        builder.middleButtonDown(false);
        MouseModifiers next = builder.build();
        check("mouse build is a snapshot", all.isMiddleButtonDown() && !next.isMiddleButtonDown()
                && next.isPrimaryButtonDown() && next.isSecondaryButtonDown());
        check("independent mouse builders", !MouseModifiers.newBuilder().build().isPrimaryButtonDown());
    }

    private static void fonts() {
        for (String blank : new String[] {"", " ", "\t\n"}) {
            check("FontName rejects blank length " + blank.length(), iae(() -> FontName.of(blank)));
        }
        check("FontName keeps value", FontName.of("Courier New").value().equals("Courier New"));
        check("FontName keeps non-ASCII value", FontName.of("\u5b8b\u4f53").value().equals("\u5b8b\u4f53"));
        check("FontName keeps surrounding spaces verbatim", FontName.of(" Arial ").value().equals(" Arial "));
        check("FontSizeInPixels rejects negative", iae(() -> FontSizeInPixels.of(-1)));
        check("FontSizeInPixels rejects MIN_VALUE", iae(() -> FontSizeInPixels.of(Integer.MIN_VALUE)));
        check("FontSizeInPixels allows zero", FontSizeInPixels.of(0).value() == 0);
        check("FontSizeInPixels keeps value", FontSizeInPixels.of(17).value() == 17);
        check("FontSizeInPixels keeps MAX_VALUE", FontSizeInPixels.of(Integer.MAX_VALUE).value() == Integer.MAX_VALUE);
        check("FontSizeInPixels is a FontSize", FontSizeInPixels.of(1) instanceof io.vlinx.webview.ui.FontSize);
    }

    private static void realPage() throws Exception {
        Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) throw new IllegalStateException("set -Dvlxwebview.host=<path>");
        Path work = Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-modifier-value");
        Files.createDirectories(work);
        Path page = work.resolve("page.html");
        Files.writeString(page, """
                <!doctype html><body style="margin:0;width:400px;height:300px">
                <script>
                  window.seen = [];
                  document.addEventListener('mouseover', e => seen.push([e.altKey, e.getModifierState('AltGraph'),
                      e.shiftKey, e.ctrlKey, e.metaKey].join(',')));
                </script></body>
                """);
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(host)
                .url(page.toUri().toString()).size(400, 300)
                .listener(event -> { if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null); })
                .build());
        try {
            loaded.get(30, TimeUnit.SECONDS);
            Frame frame = browser.mainFrame().orElseThrow();
            String[] names = {"alt", "altGraph", "shift", "control", "meta"};
            for (int i = 0; i < 5; i++) {
                frame.executeJavaScriptAsync("seen.length = 0").get(5, TimeUnit.SECONDS);
                // Leave first so the next enter is a fresh mouseover.
                browser.sendMouseLeave(399, 299, 0).get(5, TimeUnit.SECONDS);
                KeyModifiers one = KeyModifiers.newBuilder().altDown(i == 0).altGraphDown(i == 1)
                        .shiftDown(i == 2).controlDown(i == 3).metaDown(i == 4).build();
                browser.dispatch(MouseEntered.newBuilder(Point.of(50 + i, 50)).keyModifiers(one).build())
                        .get(5, TimeUnit.SECONDS);
                String expected = String.join(",", String.valueOf(i == 0), String.valueOf(i == 1),
                        String.valueOf(i == 2), String.valueOf(i == 3), String.valueOf(i == 4));
                String got = "";
                for (int t = 0; t < 30 && got.isEmpty(); t++) {
                    Thread.sleep(100);
                    got = String.valueOf(frame.executeJavaScriptAsync("seen.length ? seen[seen.length - 1] : ''")
                            .get(5, TimeUnit.SECONDS));
                }
                System.out.println("OBSERVED " + names[i] + " -> page alt,altGraph,shift,ctrl,meta=" + got);
                check("page sees only " + names[i], expected.equals(got));
            }
        } finally {
            browser.close();
        }
    }

    public static void main(String[] args) throws Exception {
        keyModifiers();
        mouseModifiers();
        fonts();
        if (args.length == 0 || !args[0].equals("--pure")) realPage();
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
