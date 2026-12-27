package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.Engine;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.download.DownloadDecision;
import io.vlinx.webview.plugin.PluginSettings;
import io.vlinx.webview.profile.Profile;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Profile.plugins().settings() in an engine: the built-in PDF viewer is on by default (a PDF opens in the page, no
 * download); turned off on the profile with no browser open, a PDF in that profile's browsers becomes a download while
 * the default profile still shows it; turned on again, it shows again. isPdfViewerEnabled reads the profile preference.
 */
public final class EnginePluginSettingsAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static final String PDF = "%PDF-1.4\n1 0 obj<</Type/Catalog/Pages 2 0 R>>endobj\n2 0 obj<</Type/Pages/Kids[3 0 R]/Count 1>>endobj\n"
            + "3 0 obj<</Type/Page/Parent 2 0 R/MediaBox[0 0 200 200]>>endobj\ntrailer<</Root 1 0 R>>\n%%EOF\n";

    /** Open the PDF in a fresh browser of the profile: "viewer" if the page shows it, "download" if it became a download. */
    private static String open(Profile profile, String url) throws Exception {
        Browser browser = profile.newBrowser();
        try {
            List<String> downloads = new CopyOnWriteArrayList<>();
            browser.downloads().setHandler(d -> { downloads.add(d.target().url()); return DownloadDecision.cancel(); }).get(5, TimeUnit.SECONDS);
            try {
                browser.navigation().loadUrlAndWait(url);
            } catch (RuntimeException navigationEnded) {
                // a download ends the navigation without a page
            }
            Thread.sleep(800);
            Object type = browser.mainFrame().orElseThrow().executeJavaScript("String(document.contentType)");
            String contentType = String.valueOf(type);
            System.out.println("OBSERVED " + profile.name() + ": contentType " + contentType + ", downloads " + downloads);
            if (!downloads.isEmpty()) return "download";
            return contentType.equals("application/pdf") ? "viewer" : "other:" + contentType;
        } finally {
            browser.close();
        }
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] bytes = PDF.getBytes(StandardCharsets.ISO_8859_1);
            exchange.getResponseHeaders().add("Content-Type", "application/pdf");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String pdf = "http://127.0.0.1:" + server.getAddress().getPort() + "/doc.pdf";
        Engine engine = Engine.newInstance(RenderingMode.OFF_SCREEN);
        try {
            Profile work = engine.profiles().newProfile("work");
            Profile defaults = engine.profiles().defaultProfile();
            PluginSettings settings = work.plugins().settings();
            check("on by default; the same service each time; Engine.plugins() is the default profile's",
                    settings.isPdfViewerEnabled() && work.plugins() == work.plugins() && engine.plugins() == defaults.plugins());
            check("on: a PDF opens in the page", open(work, pdf).equals("viewer"));

            settings.disablePdfViewer();
            check("disabled on the profile with no browser open; it reads back from the profile preference",
                    work.browsers().isEmpty() && !settings.isPdfViewerEnabled() && defaults.plugins().settings().isPdfViewerEnabled());
            check("off: a PDF in the profile's browser becomes a download", open(work, pdf).equals("download"));
            check("the default profile still shows it", open(defaults, pdf + "?default").equals("viewer"));

            settings.enablePdfViewer();
            check("enabled again: it reads back and the PDF opens in the page again", settings.isPdfViewerEnabled()
                    && open(work, pdf + "?again").equals("viewer"));
        } finally {
            engine.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
