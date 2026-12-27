package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.fullscreen.FullScreen;
import io.vlinx.webview.fullscreen.event.FullScreenEntered;
import io.vlinx.webview.fullscreen.event.FullScreenEvent;
import io.vlinx.webview.fullscreen.event.FullScreenExited;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * FullScreen.browser / exit and the FullScreenEntered / FullScreenExited events on a real page: a click (a real user gesture)
 * calls requestFullscreen(); exit() leaves it; the page's own exitFullscreen() is reported too.
 */
public final class FullScreenAcceptance {
    private static int checks;
    private static Browser browser;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static String js(String script) {
        Object value = browser.mainFrame().orElseThrow().executeJavaScript(script);
        return String.valueOf(value);
    }

    private static boolean waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 100 && !condition.getAsBoolean(); i++) Thread.sleep(50);
        return condition.getAsBoolean();
    }

    private static void clickButton() throws Exception {
        String[] at = js("(function(){var r=document.getElementById('go').getBoundingClientRect();"
                + "return Math.round(r.left+r.width/2)+','+Math.round(r.top+r.height/2);})()").split(",");
        int x = Integer.parseInt(at[0]), y = Integer.parseInt(at[1]);
        browser.sendMouseMove(x, y, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(x, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        Thread.sleep(50);
        browser.sendMouseRelease(x, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
    }

    public static void main(String[] args) throws Exception {
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(500, 300).build());
        try {
            FullScreen fullScreen = browser.fullScreen();
            check("FullScreen.browser() is this browser", fullScreen.browser() == browser);
            List<FullScreenEvent> events = new CopyOnWriteArrayList<>();
            fullScreen.on(FullScreenEntered.class, events::add);
            fullScreen.on(FullScreenExited.class, events::add);
            browser.navigation().loadUrlAndWait("data:text/html,<button id=go style='width:200px;height:60px' "
                    + "onclick='document.documentElement.requestFullscreen()'>full</button>");
            browser.focus();

            fullScreen.exit();
            Thread.sleep(300);
            check("exit() while not full screen: no event", events.isEmpty() && !fullScreen.isFullScreen());

            clickButton();
            check("a click that calls requestFullscreen(): FullScreenEntered", waitFor(() -> events.size() == 1)
                    && events.get(0) instanceof FullScreenEntered && events.get(0).fullScreen() == fullScreen);
            check("the page and the service agree it is full screen", fullScreen.isFullScreen()
                    && waitFor(() -> js("String(document.fullscreenElement !== null)").equals("true")));

            fullScreen.exit();
            check("exit(): FullScreenExited", waitFor(() -> events.size() == 2) && events.get(1) instanceof FullScreenExited
                    && events.get(1).fullScreen() == fullScreen);
            check("after exit(): the page is no longer full screen", !fullScreen.isFullScreen()
                    && waitFor(() -> js("String(document.fullscreenElement === null)").equals("true")));

            clickButton();
            check("full screen again", waitFor(() -> events.size() == 3) && events.get(2) instanceof FullScreenEntered);
            js("document.exitFullscreen(); 0");
            check("the page leaving full screen by itself is reported as FullScreenExited",
                    waitFor(() -> events.size() == 4) && events.get(3) instanceof FullScreenExited);
        } finally {
            browser.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
