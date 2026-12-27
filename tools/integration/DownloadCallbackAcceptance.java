package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.browser.callback.StartDownloadCallback;
import io.vlinx.webview.download.Download;
import io.vlinx.webview.download.DownloadState;
import io.vlinx.webview.download.event.DownloadCanceled;
import io.vlinx.webview.download.event.DownloadEvent;
import io.vlinx.webview.download.event.DownloadFinished;
import io.vlinx.webview.download.event.DownloadInterrupted;
import io.vlinx.webview.download.event.DownloadPaused;
import io.vlinx.webview.download.event.DownloadUpdated;
import io.vlinx.webview.navigation.Navigation;
import io.vlinx.webview.net.MimeType;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** StartDownloadCallback, Download control and the typed download events against a local HTTP server. */
public final class DownloadCallbackAcceptance {
    private static int checks;
    private static Browser browser;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    private static boolean waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 400; i++) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }

    public static void main(String[] args) throws Exception {
        check("MimeType.of blank IAE", throwsType(IllegalArgumentException.class, () -> MimeType.of(" ")));
        check("MimeType.of(value).value()", MimeType.of("text/plain").value().equals("text/plain"));

        Path work = Files.createDirectories(Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-download-callback"));
        // what a previous run left behind, sub-directories included (the read-only one has a file in it on Windows)
        try (var old = Files.walk(work)) {
            for (Path p : old.sorted(java.util.Comparator.reverseOrder()).toList()) {
                if (!p.equals(work)) { p.toFile().setWritable(true, false); Files.deleteIfExists(p); }
            }
        }
        byte[] small = "small download body".getBytes(StandardCharsets.UTF_8);
        byte[] big = new byte[2 * 1024 * 1024];
        Arrays.fill(big, (byte) 'x');

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            try (exchange) {
                switch (path) {
                    case "/page" -> {
                        byte[] body = "<!doctype html><body>page</body>".getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().add("Content-Type", "text/html");
                        exchange.sendResponseHeaders(200, body.length);
                        exchange.getResponseBody().write(body);
                    }
                    case "/small" -> {
                        exchange.getResponseHeaders().add("Content-Type", "application/octet-stream");
                        exchange.getResponseHeaders().add("Content-Disposition", "attachment; filename=\"data.bin\"");
                        exchange.sendResponseHeaders(200, small.length);
                        exchange.getResponseBody().write(small);
                    }
                    case "/slow", "/nolength" -> {
                        exchange.getResponseHeaders().add("Content-Type", "text/plain");
                        exchange.getResponseHeaders().add("Content-Disposition", "attachment; filename=\"" + path.substring(1) + ".txt\"");
                        exchange.sendResponseHeaders(200, path.equals("/nolength") ? 0 : big.length);
                        OutputStream out = exchange.getResponseBody();
                        for (int offset = 0; offset < big.length; offset += 32 * 1024) {
                            out.write(big, offset, Math.min(32 * 1024, big.length - offset));
                            out.flush();
                            Thread.sleep(path.equals("/slow") ? 60 : 10);
                        }
                    }
                    default -> exchange.sendResponseHeaders(404, -1);
                }
            } catch (Exception ignored) {
                // client went away
            }
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();

        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        Navigation nav = browser.navigation();
        try {
            nav.loadUrlAndWait(base + "/page");

            // Download a small file to a chosen path.
            List<StartDownloadCallback.Params> seen = new CopyOnWriteArrayList<>();
            List<DownloadEvent> events = new CopyOnWriteArrayList<>();
            List<StartDownloadCallback.Action> actions = new CopyOnWriteArrayList<>();
            Path smallFile = work.resolve("chosen.bin");
            check("set returns null when nothing was registered", browser.set(StartDownloadCallback.class, (p, tell) -> {
                seen.add(p);
                actions.add(tell);
                p.download().on(DownloadEvent.class, events::add);
                tell.download(smallFile);
            }) == null);
            nav.loadUrl(base + "/small");
            check("callback asked", waitFor(() -> !seen.isEmpty()));
            Download small1 = seen.get(0).download();
            check("download finishes into the chosen path", waitFor(() -> events.stream().anyMatch(e -> e instanceof DownloadFinished))
                    && Arrays.equals(Files.readAllBytes(smallFile), small));
            System.out.println("OBSERVED target " + small1.target() + " frame=" + seen.get(0).frame().isPresent());
            check("DownloadTarget.url", small1.target().url().equals(base + "/small"));
            check("DownloadTarget.suggestedFileName from Content-Disposition", small1.target().suggestedFileName().equals("data.bin"));
            check("DownloadTarget.mimeType", small1.target().mimeType().value().equals("application/octet-stream"));
            check("Params.frame is the main frame for a same-origin download",
                    seen.get(0).frame().orElse(null) != null && seen.get(0).frame().get().equals(browser.mainFrame().orElseThrow()));
            check("Download.state COMPLETE after finishing", small1.state() == DownloadState.COMPLETE);
            check("DownloadFinished.download is the download", events.stream().filter(e -> e instanceof DownloadFinished)
                    .allMatch(e -> e.download() == small1));
            check("Downloads.list contains it", browser.downloads().list().contains(small1));
            boolean secondAnswerRejected;
            try { actions.get(0).cancel(); secondAnswerRejected = false; } catch (IllegalStateException e) { secondAnswerRejected = true; }
            check("an Action answers only once (isClosed, then IllegalStateException)", actions.get(0).isClosed() && secondAnswerRejected);

            // Slow download: updates, pause, resume, cancel.
            seen.clear();
            events.clear();
            nav.loadUrlAndWait(base + "/page");
            nav.loadUrl(base + "/slow");
            check("slow download asked", waitFor(() -> !seen.isEmpty()));
            Download slow = seen.get(0).download();
            check("DownloadUpdated arrives with bytes", waitFor(() -> events.stream()
                    .anyMatch(e -> e instanceof DownloadUpdated u && u.receivedBytes() > 0)));
            DownloadUpdated update = (DownloadUpdated) events.stream()
                    .filter(e -> e instanceof DownloadUpdated u && u.receivedBytes() > 0).findFirst().orElseThrow();
            System.out.println("OBSERVED update received=" + update.receivedBytes() + " total=" + update.totalBytes()
                    + " speed=" + update.currentSpeed() + " progress=" + update.progress().map(p -> p.value()).orElse(null));
            check("DownloadUpdated.download", update.download() == slow);
            check("DownloadUpdated.totalBytes", update.totalBytes() == big.length);
            check("DownloadUpdated.receivedBytes within total", update.receivedBytes() > 0 && update.receivedBytes() <= big.length);
            check("DownloadUpdated.progress is a fraction matching the bytes", update.progress().isPresent()
                    && Math.abs(update.progress().get().value() - (float) update.receivedBytes() / big.length) < 0.02f);
            check("DownloadUpdated.currentSpeed is not negative", update.currentSpeed() >= 0);

            slow.pause();
            check("pause -> isPaused and DownloadPaused", slow.isPaused()
                    && waitFor(() -> events.stream().anyMatch(e -> e instanceof DownloadPaused p && p.download() == slow)));
            slow.pause();
            check("pause again has no effect", slow.isPaused());
            long pausedAt = slow.receivedBytes();
            Thread.sleep(1500);
            System.out.println("OBSERVED paused at " + pausedAt + " after 1.5 s " + slow.receivedBytes());
            slow.resume();
            check("resume -> not paused and bytes keep coming", !slow.isPaused()
                    && waitFor(() -> slow.receivedBytes() > pausedAt + 64 * 1024));
            slow.cancel();
            check("cancel -> CANCELLED and DownloadCanceled", waitFor(() -> slow.state() == DownloadState.CANCELLED)
                    && waitFor(() -> events.stream().anyMatch(e -> e instanceof DownloadCanceled c && c.download() == slow)));
            slow.cancel();
            check("cancel again has no effect", slow.state() == DownloadState.CANCELLED);

            // Interrupted: the target can't be written (a network cut is auto-resumed by Chromium instead). On macOS and
            // Linux the target directory is read-only. On Windows the read-only attribute doesn't stop new files, and a
            // target Chromium can't use at all makes it fall back to the user's Downloads folder; so the directory gets
            // an ACL entry denying the current user to add files, removed again right after.
            boolean windows = System.getProperty("os.name").startsWith("Windows");
            Path readOnly = Files.createDirectories(work.resolve("readonly"));
            java.nio.file.attribute.AclEntry deny = null;
            java.nio.file.attribute.AclFileAttributeView acl = null;
            if (windows) {
                acl = Files.getFileAttributeView(readOnly, java.nio.file.attribute.AclFileAttributeView.class);
                deny = java.nio.file.attribute.AclEntry.newBuilder().setType(java.nio.file.attribute.AclEntryType.DENY)
                        .setPrincipal(readOnly.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName(System.getProperty("user.name")))
                        .setPermissions(java.nio.file.attribute.AclEntryPermission.ADD_FILE, java.nio.file.attribute.AclEntryPermission.WRITE_DATA,
                                java.nio.file.attribute.AclEntryPermission.ADD_SUBDIRECTORY, java.nio.file.attribute.AclEntryPermission.APPEND_DATA)
                        .build();
                java.util.List<java.nio.file.attribute.AclEntry> entries = new java.util.ArrayList<>(acl.getAcl());
                entries.add(0, deny);
                acl.setAcl(entries);
            } else {
                readOnly.toFile().setWritable(false, false);
            }
            seen.clear();
            events.clear();
            browser.set(StartDownloadCallback.class, (p, tell) -> {
                seen.add(p);
                p.download().on(DownloadEvent.class, events::add);
                tell.download(readOnly.resolve("denied.bin"));
            });
            nav.loadUrlAndWait(base + "/page");
            nav.loadUrl(base + "/small");
            boolean gotInterrupted = waitFor(() -> events.stream().anyMatch(e -> e instanceof DownloadInterrupted));
            if (windows) {
                java.util.List<java.nio.file.attribute.AclEntry> entries = new java.util.ArrayList<>(acl.getAcl());
                entries.remove(deny);
                acl.setAcl(entries);
            } else {
                readOnly.toFile().setWritable(true, false);
            }
            System.out.println("OBSERVED readonly asked=" + seen.size() + " events=" + events.stream().map(e -> e.getClass().getSimpleName()).toList()
                    + (seen.isEmpty() ? "" : " state=" + seen.get(0).download().state() + " reason=" + seen.get(0).download().interruptReason()));
            check("write failure -> DownloadInterrupted", gotInterrupted);
            DownloadInterrupted interrupted = (DownloadInterrupted) events.stream().filter(e -> e instanceof DownloadInterrupted).findFirst().orElseThrow();
            check("DownloadInterrupted.reason is a file error", interrupted.reason().name().startsWith("FILE_"));
            check("DownloadInterrupted.download", interrupted.download() == seen.get(0).download()
                    && interrupted.download().state() == DownloadState.INTERRUPTED);
            browser.set(StartDownloadCallback.class, (p, tell) -> {
                seen.add(p);
                p.download().on(DownloadEvent.class, events::add);
                tell.download(work.resolve(p.download().target().suggestedFileName()));
            });

            // Unknown length: progress is empty.
            seen.clear();
            events.clear();
            nav.loadUrlAndWait(base + "/page");
            nav.loadUrl(base + "/nolength");
            check("no-length download finishes", waitFor(() -> events.stream().anyMatch(e -> e instanceof DownloadFinished)));
            check("DownloadUpdated.progress empty when the total is unknown", events.stream()
                    .filter(e -> e instanceof DownloadUpdated u && u.receivedBytes() > 0 && u.receivedBytes() < big.length)
                    .allMatch(e -> ((DownloadUpdated) e).progress().isEmpty()));

            // cancel(), throwing callback, answering later.
            browser.set(StartDownloadCallback.class, (p, tell) -> { seen.add(p); tell.cancel(); });
            seen.clear();
            int before = browser.downloads().list().size();
            nav.loadUrlAndWait(base + "/page");
            nav.loadUrl(base + "/small");
            check("Action.cancel -> download does not start", waitFor(() -> !seen.isEmpty()));
            Thread.sleep(800);
            check("cancelled download not listed", browser.downloads().list().size() == before);
            AtomicReference<Boolean> thrown = new AtomicReference<>(false);
            browser.set(StartDownloadCallback.class, (p, tell) -> { thrown.set(true); throw new IllegalStateException("boom"); });
            nav.loadUrlAndWait(base + "/page");
            nav.loadUrl(base + "/small");
            check("callback throwing -> cancel", waitFor(thrown::get));
            Thread.sleep(800);
            check("thrown -> not listed", browser.downloads().list().size() == before);
            Path later = work.resolve("later.bin");
            browser.set(StartDownloadCallback.class, (p, tell) -> new Thread(() -> {
                try { Thread.sleep(500); } catch (InterruptedException ignored) { }
                tell.download(later);
            }).start());
            nav.loadUrlAndWait(base + "/page");
            nav.loadUrl(base + "/small");
            check("answering later from another thread works", waitFor(() -> Files.exists(later) && later.toFile().length() == small.length));
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
