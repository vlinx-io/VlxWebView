package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.Engine;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.Theme;

/**
 * Engine.setTheme / theme: the colour scheme pages see (prefers-color-scheme) for every browser of the engine, open ones
 * at once and ones opened later, of every profile, across navigations; SYSTEM goes back to what pages saw before.
 */
public final class EngineThemeAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    /** What the page's media queries say: "dark", "light" or "none". */
    private static String scheme(Browser browser) {
        Object value = browser.mainFrame().orElseThrow().executeJavaScript(
                "matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : matchMedia('(prefers-color-scheme: light)').matches ? 'light' : 'none'");
        return String.valueOf(value);
    }

    public static void main(String[] args) throws Exception {
        Engine engine = Engine.newInstance(RenderingMode.OFF_SCREEN);
        try {
            check("not set: SYSTEM", engine.theme() == Theme.SYSTEM);
            check("setTheme(null) -> NPE", throwsType(NullPointerException.class, () -> engine.setTheme(null)));
            Browser open = engine.newBrowser();
            open.navigation().loadUrlAndWait("data:text/html,<p>open");
            String system = scheme(open);
            System.out.println("OBSERVED system scheme '" + system + "'");

            engine.setTheme(Theme.DARK);
            check("DARK: reads back; the open browser's page sees dark at once", engine.theme() == Theme.DARK && scheme(open).equals("dark"));
            open.navigation().loadUrlAndWait("data:text/html,<p>next");
            Browser later = engine.newBrowser();
            later.navigation().loadUrlAndWait("data:text/html,<p>later");
            Browser otherProfile = engine.profiles().newProfile("work").newBrowser();
            otherProfile.navigation().loadUrlAndWait("data:text/html,<p>work");
            check("DARK holds across a navigation, for a browser opened later and for another profile's browser",
                    scheme(open).equals("dark") && scheme(later).equals("dark") && scheme(otherProfile).equals("dark"));

            engine.setTheme(Theme.LIGHT);
            check("LIGHT: every browser's page sees light", engine.theme() == Theme.LIGHT && scheme(open).equals("light")
                    && scheme(later).equals("light") && scheme(otherProfile).equals("light"));

            engine.setTheme(Theme.DARK);
            engine.setTheme(Theme.SYSTEM);
            check("SYSTEM (from DARK): back to what pages saw before", engine.theme() == Theme.SYSTEM && scheme(open).equals(system)
                    && scheme(later).equals(system));
        } finally {
            engine.close();
        }
        check("a closed engine refuses setTheme", throwsType(IllegalStateException.class, () -> engine.setTheme(Theme.DARK)));
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
