package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ObjectClosedException;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.UnsupportedRenderingModeException;
import io.vlinx.webview.browser.event.BrowserClosed;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Browser.renderingMode, RenderingMode, UnsupportedRenderingModeException.currentRenderingMode and the typed BrowserClosed
 * event, after close() and after the host process is killed (a child of this JVM).
 */
public final class BrowserClosedAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static Browser launch() throws Exception {
        return Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable()).url("about:blank").size(300, 200).build());
    }

    private static boolean waitFor(java.util.function.BooleanSupplier condition, int millis) throws InterruptedException {
        for (int i = 0; i < millis / 50 && !condition.getAsBoolean(); i++) Thread.sleep(50);
        return condition.getAsBoolean();
    }

    public static void main(String[] args) throws Exception {
        check("RenderingMode has the 9.5.0 values in order", java.util.Arrays.toString(RenderingMode.values()).equals("[HARDWARE_ACCELERATED, OFF_SCREEN]"));
        UnsupportedRenderingModeException unsupported = new UnsupportedRenderingModeException(RenderingMode.OFF_SCREEN);
        check("UnsupportedRenderingModeException.currentRenderingMode; an IllegalStateException", unsupported.currentRenderingMode()
                == RenderingMode.OFF_SCREEN && unsupported instanceof IllegalStateException);
        boolean npe;
        try { new UnsupportedRenderingModeException(null); npe = false; } catch (NullPointerException expected) { npe = true; }
        check("UnsupportedRenderingModeException(null) -> NPE", npe);

        Browser browser = launch();
        List<BrowserClosed> closed = new CopyOnWriteArrayList<>();
        List<Boolean> aliveWhenClosed = new CopyOnWriteArrayList<>();
        browser.on(BrowserClosed.class, event -> { closed.add(event); aliveWhenClosed.add(event.browser().isAlive()); });
        check("renderingMode() is OFF_SCREEN", browser.renderingMode() == RenderingMode.OFF_SCREEN);
        check("Browser is a Closeable; isClosed() false while open", browser instanceof io.vlinx.webview.Closeable && !browser.isClosed());
        browser.close();
        System.out.println("OBSERVED after close: " + closed.size() + " event(s), alive in handler " + aliveWhenClosed);
        check("close(): one BrowserClosed for this browser, which is no longer alive", closed.size() == 1
                && closed.get(0).browser() == browser && aliveWhenClosed.equals(List.of(false)));
        check("isClosed() true after close()", browser.isClosed());
        browser.close();
        check("closing again does not fire it again", closed.size() == 1);
        boolean refused;
        try { browser.renderingMode(); refused = false; } catch (ObjectClosedException expected) { refused = true; }
        check("renderingMode() after close -> ObjectClosedException", refused);

        java.util.Set<Long> before = ProcessHandle.current().children().map(ProcessHandle::pid).collect(java.util.stream.Collectors.toSet());
        Browser second = launch();
        List<BrowserClosed> secondClosed = new CopyOnWriteArrayList<>();
        second.on(BrowserClosed.class, secondClosed::add);
        ProcessHandle host = ProcessHandle.current().children().filter(p -> !before.contains(p.pid()))
                .filter(p -> p.info().command().orElse("").replace('\\', '/').matches(".*/vlxhost(\\.exe)?")).findFirst().orElseThrow();
        System.out.println("OBSERVED second host pid " + host.pid() + " " + host.info().command().orElse("?"));
        host.destroyForcibly();
        host.onExit().get(10, TimeUnit.SECONDS);
        check("host killed: one BrowserClosed for that browser", waitFor(() -> secondClosed.size() == 1, 10000)
                && secondClosed.get(0).browser() == second);
        check("host killed: isClosed() true without close()", second.isClosed());
        second.close();
        Thread.sleep(300);
        check("close() after the host died does not fire it again", secondClosed.size() == 1);
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
