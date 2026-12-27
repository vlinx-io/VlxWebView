package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.os.Display;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * Browser.display() / os.Display.scaleFactor(): the scale of the display the browser renders for, as pages see it in
 * devicePixelRatio; it follows when the view moves to a display with another scale (resize with a new scale).
 */
public final class DisplayScaleAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean waitFor(BooleanSupplier condition, long millis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }

    private static String dpr(Browser browser) {
        Object value = browser.mainFrame().orElseThrow().executeJavaScript("String(window.devicePixelRatio)");
        return String.valueOf(value);
    }

    public static void main(String[] args) throws Exception {
        Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(300, 200).deviceScaleFactor(1.0).build());
        try {
            browser.navigation().loadUrlAndWait("data:text/html,<p>display");
            Display display = browser.display();
            System.out.println("OBSERVED display " + display.scaleFactor() + " devicePixelRatio " + dpr(browser));
            check("on a 1x display: scaleFactor 1.0, the page's devicePixelRatio is 1", display.scaleFactor() == 1.0f && dpr(browser).equals("1"));

            browser.resize(300, 200, 2.0).get(10, TimeUnit.SECONDS);
            check("moved to a 2x display: scaleFactor 2.0 and the page sees devicePixelRatio 2",
                    browser.display().scaleFactor() == 2.0f && waitFor(() -> dpr(browser).equals("2"), 5000));
            check("the frames are rendered at that scale (600 physical pixels for 300 logical)", browser.frameBuffer().width() == 600);
            check("a Display object taken before the move keeps the value it was read with", display.scaleFactor() == 1.0f);
        } finally {
            browser.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
