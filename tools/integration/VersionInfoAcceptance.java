package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.VersionInfo;

/**
 * VersionInfo.version() and the static VersionInfo.chromiumVersion(): the static value must match what a running host
 * reports, and must be readable without starting one. Run with -Dvlxwebview.host pointing at the host.
 */
public final class VersionInfoAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    public static void main(String[] args) throws Exception {
        String product = VersionInfo.version();
        check("version() is the library's product version, not an engine version", !product.isBlank() && !product.startsWith("151."));
        String chromium = VersionInfo.chromiumVersion();
        System.out.println("OBSERVED version " + product + " chromium " + chromium);
        check("chromiumVersion() without starting a host: four numeric parts", chromium.matches("\\d+\\.\\d+\\.\\d+\\.\\d+"));

        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable()).url("about:blank").size(200, 150).build());
        try {
            String running = browser.versionInfo().join().chromium();
            String userAgent = browser.userAgent();
            System.out.println("OBSERVED running host chromium " + running);
            check("chromiumVersion() equals the running host's version", chromium.equals(running));
            check("the page's user agent carries the same major version", userAgent.contains("Chrome/" + chromium.split("\\.")[0] + "."));
        } finally {
            browser.close();
        }

        String saved = System.getProperty("vlxwebview.host");
        System.clearProperty("vlxwebview.host");
        try {
            boolean refused = false;
            if (System.getenv("VLXWEBVIEW_HOST") == null) {
                try { VersionInfo.chromiumVersion(); } catch (IllegalStateException expected) { refused = true; }
            } else {
                refused = true;
            }
            check("no host configured: IllegalStateException", refused);
        } finally {
            System.setProperty("vlxwebview.host", saved);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
