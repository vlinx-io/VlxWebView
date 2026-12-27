package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.Engine;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.download.Download;
import io.vlinx.webview.download.DownloadDecision;
import io.vlinx.webview.download.DownloadEvent;
import io.vlinx.webview.download.DownloadState;
import io.vlinx.webview.profile.Profile;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Profile.downloads() / Engine.downloads() in an engine: list() has the downloads of every browser opened on the profile
 * in this engine run, also of a browser already closed, and none of other profiles. Argument: a scratch directory for
 * the downloaded files.
 */
public final class EngineDownloadsAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    /** Download url in this browser into directory and wait for it to finish. */
    private static void download(Browser browser, String url, Path directory) throws Exception {
        CompletableFuture<Void> finished = new CompletableFuture<>();
        browser.downloads().addObserver(event -> {
            if (event instanceof DownloadEvent.Finished) finished.complete(null);
        });
        browser.downloads().setHandler(d -> DownloadDecision.saveTo(directory.resolve(d.target().suggestedFileName())))
                .get(5, TimeUnit.SECONDS);
        browser.downloadUrlAsync(url).get(5, TimeUnit.SECONDS);
        finished.get(20, TimeUnit.SECONDS);
    }

    private static List<String> urls(List<Download> downloads) {
        return downloads.stream().map(d -> d.target().url()).toList();
    }

    public static void main(String[] args) throws Exception {
        Path directory = Files.createDirectories(Path.of(args[0]).resolve("downloads"));
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String name = exchange.getRequestURI().getPath().substring(1);
            byte[] bytes = ("content of " + name).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/octet-stream");
            exchange.getResponseHeaders().add("Content-Disposition", "attachment; filename=\"" + name + "\"");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        Engine engine = Engine.newInstance(RenderingMode.OFF_SCREEN);
        try {
            Profile work = engine.profiles().newProfile("work");
            check("before anything: the profile's and the engine's lists are empty; Engine.downloads() is the default profile's",
                    work.downloads().list().isEmpty() && engine.downloads().list().isEmpty()
                            && engine.downloads() == engine.profiles().defaultProfile().downloads());

            Browser first = work.newBrowser();
            download(first, base + "a.bin", directory);
            first.close();
            Browser second = work.newBrowser();
            download(second, base + "b.bin", directory);
            List<Download> listed = work.downloads().list();
            System.out.println("OBSERVED profile list " + urls(listed) + " states " + listed.stream().map(Download::state).toList());
            check("the profile's list has both downloads, also the one of the browser already closed, in order",
                    urls(listed).equals(List.of(base + "a.bin", base + "b.bin"))
                            && listed.stream().allMatch(d -> d.state() == DownloadState.COMPLETE));
            check("each browser's own list has only its download", urls(second.downloads().list()).equals(List.of(base + "b.bin")));
            check("the files are on disk", Files.readString(directory.resolve("a.bin")).equals("content of a.bin")
                    && Files.readString(directory.resolve("b.bin")).equals("content of b.bin"));

            Browser outsider = engine.newBrowser();
            download(outsider, base + "c.bin", directory);
            check("another profile's downloads are not in it", urls(work.downloads().list()).equals(List.of(base + "a.bin", base + "b.bin"))
                    && urls(engine.downloads().list()).equals(List.of(base + "c.bin")));
        } finally {
            engine.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
