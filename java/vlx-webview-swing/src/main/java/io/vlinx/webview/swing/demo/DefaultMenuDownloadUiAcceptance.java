package io.vlinx.webview.swing.demo;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.download.Download;
import io.vlinx.webview.download.DownloadDecision;
import io.vlinx.webview.download.DownloadEvent;
import io.vlinx.webview.swing.BrowserPanel;
import io.vlinx.webview.swing.BrowserView;
import java.awt.FileDialog;
import java.awt.Window;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JFrame;
import javax.swing.JPopupMenu;
import javax.swing.MenuElement;
import javax.swing.MenuSelectionManager;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

/** Real native menu/download requests and only this view's owned default UI. */
public final class DefaultMenuDownloadUiAcceptance {
    private static JFrame window;
    private static BrowserView view;
    private static int checks, failures;
    private static final byte[] payload = "C owned download payload\n".getBytes(StandardCharsets.UTF_8);

    public static void main(String[] args) throws Exception {
        Browser browser = null;
        HttpServer server = null;
        AtomicReference<CompletableFuture<BrowserEvent.ContextMenuClosed>> menuClosed =
                new AtomicReference<>(new CompletableFuture<>());
        try {
            edt(() -> {
                window = new JFrame("C R2 owned menu/download defaults");
                JPanel placeholder = new JPanel(); placeholder.setFocusable(true);
                window.setContentPane(placeholder); window.setSize(360, 240);
                window.setLocation(70, 70); window.setVisible(true); placeholder.requestFocusInWindow(); return null;
            });
            Path home = Path.of(System.getProperty("user.home"));
            Path page = home.resolve("default-menu-download.html");
            Files.writeString(page, "<!doctype html><meta charset='utf-8'><p style='margin:20px'>C owned context</p>");
            CompletableFuture<Void> initialLoad = new CompletableFuture<>();
            CompletableFuture<Void> blankLoad = new CompletableFuture<>();
            AtomicReference<CompletableFuture<Void>> menuRequested = new AtomicReference<>(new CompletableFuture<>());
            browser = Browser.launch(BrowserOptions.builder().url(page.toUri().toString()).size(360, 210)
                    .listener(event -> {
                        if (event instanceof BrowserEvent.LoadFinished loaded) {
                            System.out.println("DEFAULT_UI LoadFinished url=" + loaded.url());
                            if (loaded.url().equals(page.toUri().toString())) initialLoad.complete(null);
                            if (loaded.url().equals("about:blank")) blankLoad.complete(null);
                        } else if (event instanceof BrowserEvent.ContextMenuRequested) {
                            menuRequested.get().complete(null);
                        } else if (event instanceof BrowserEvent.ContextMenuClosed closed) {
                            System.out.println("DEFAULT_UI MenuClosed id=" + closed.menuId()
                                    + " generation=" + closed.targetGeneration() + " reason=" + closed.reason());
                            menuClosed.get().complete(closed);
                        }
                    }).build());
            initialLoad.get(20, TimeUnit.SECONDS);
            attach(browser);

            contextClick(browser); menuRequested.get().get(10, TimeUnit.SECONDS);
            JPopupMenu first = popup();
            check("real native request produces a nonempty default menu owned by this view",
                    edt(() -> first.isShowing() && first.getComponentCount() > 0));
            edt(() -> { first.setVisible(false); return null; });
            BrowserEvent.ContextMenuClosed canceled = menuClosed.get().get(10, TimeUnit.SECONDS);
            check("default cancellation hides the menu and receives a real native terminal event",
                    canceled.menuId() > 0 && canceled.targetGeneration() > 0
                            && canceled.reason() == BrowserEvent.ContextMenuCloseReason.DISMISSED && hidden(first));

            menuClosed.set(new CompletableFuture<>()); menuRequested.set(new CompletableFuture<>());
            contextClick(browser); menuRequested.get().get(10, TimeUnit.SECONDS);
            JPopupMenu navigated = popup();
            browser.navigate("about:blank").get(10, TimeUnit.SECONDS);
            blankLoad.get(20, TimeUnit.SECONDS);
            BrowserEvent.ContextMenuClosed navigation = menuClosed.get().get(10, TimeUnit.SECONDS);
            check("actual navigation revokes the old default menu",
                    navigation.menuId() > canceled.menuId()
                            && navigation.reason() == BrowserEvent.ContextMenuCloseReason.NAVIGATION && hidden(navigated));

            menuClosed.set(new CompletableFuture<>()); menuRequested.set(new CompletableFuture<>());
            contextClick(browser); menuRequested.get().get(10, TimeUnit.SECONDS);
            JPopupMenu detached = popup();
            edt(() -> { view.close(); return null; });
            BrowserEvent.ContextMenuClosed revoked = menuClosed.get().get(10, TimeUnit.SECONDS);
            check("view close withdraws its displayed menu while preserving the Browser",
                    revoked.menuId() > navigation.menuId() && hidden(detached) && browser.isAlive());

            attach(browser);
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/payload", exchange -> {
                exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
                exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=c-owned-payload.bin");
                exchange.sendResponseHeaders(200, payload.length);
                try (var body = exchange.getResponseBody()) { body.write(payload); }
            });
            server.start();
            String downloadUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/payload";
            browser.downloadUrlAsync(downloadUrl + "?default=1").get(10, TimeUnit.SECONDS);
            FileDialog oldChooser = chooser();
            check("real download produces this view's owned chooser with the actual suggested filename",
                    edt(() -> oldChooser.isShowing() && "c-owned-payload.bin".equals(oldChooser.getFile())));
            edt(() -> { view.close(); return null; });
            boolean disposed = hidden(oldChooser);
            Path late = home.resolve("must-not-save-late.bin");
            edt(() -> { oldChooser.setDirectory(home.toString()); oldChooser.setFile(late.getFileName().toString());
                oldChooser.setVisible(false); return null; });
            check("view close disposes the chooser and the late old target cannot become an accepted download",
                    disposed && browser.isAlive() && browser.downloads().list().isEmpty() && !Files.exists(late));

            attach(browser);
            Path saved = home.resolve("explicit-payload.bin");
            AtomicReference<Download> accepted = new AtomicReference<>();
            CompletableFuture<Download> completed = new CompletableFuture<>();
            browser.downloads().addObserver(event -> {
                System.out.println("DEFAULT_UI DownloadEvent=" + event.getClass().getSimpleName()
                        + " id=" + event.download().id() + " state=" + event.download().state());
                if (event instanceof DownloadEvent.Finished finished && finished.download() == accepted.get())
                    completed.complete(finished.download());
            });
            browser.downloads().setAsyncHandler(download -> {
                accepted.set(download); return CompletableFuture.completedFuture(DownloadDecision.saveTo(saved));
            }).get(10, TimeUnit.SECONDS);
            browser.downloadUrlAsync(downloadUrl + "?explicit=2").get(10, TimeUnit.SECONDS);
            Download finished = completed.get(20, TimeUnit.SECONDS);
            check("explicit application priority completes a real download with exact bytes and no default chooser",
                    saved.equals(finished.fullPath()) && Arrays.equals(payload, Files.readAllBytes(saved))
                            && edt(() -> findChooser() == null) && !Files.exists(late));

            browser.downloads().setAsyncHandler(null).get(10, TimeUnit.SECONDS);
            browser.downloadUrlAsync(downloadUrl + "?restored=3").get(10, TimeUnit.SECONDS);
            FileDialog closing = chooser();
            browser.close();
            boolean closed = hidden(closing);
            edt(() -> { closing.setDirectory(home.toString()); closing.setFile("must-not-save-close.bin");
                closing.setVisible(false); return null; });
            check("restored default chooser is disposed on Browser close and late target creates no file",
                    closed && !browser.isAlive() && !Files.exists(home.resolve("must-not-save-close.bin")));
        } catch (Throwable error) {
            if (failures == 0) failures++;
            error.printStackTrace();
        } finally {
            edt(() -> { if (view != null) view.close(); if (window != null) window.dispose(); return null; });
            if (browser != null) browser.close();
            if (server != null) server.stop(0);
        }
        System.out.println("CHECKS=" + checks + " FAILURES=" + failures);
        System.exit(checks == 8 && failures == 0 ? 0 : 1);
    }

    private static void attach(Browser browser) throws Exception {
        BrowserPanel panel = edt(() -> {
            view = BrowserView.newInstance(browser); window.setContentPane(view); window.validate();
            view.requestFocusInWindow();
            return (BrowserPanel) view.getComponent(0);
        });
        panel.defaultHandlersReady().get(10, TimeUnit.SECONDS);
    }

    private static void contextClick(Browser browser) throws Exception {
        browser.sendMouseMove(40, 40, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(40, 40, MouseButton.RIGHT, 1, 0).get(5, TimeUnit.SECONDS);
        browser.sendMouseRelease(40, 40, MouseButton.RIGHT, 1, 0).get(5, TimeUnit.SECONDS);
    }

    private static JPopupMenu findPopup() {
        for (MenuElement element : MenuSelectionManager.defaultManager().getSelectedPath()) {
            if (element instanceof JPopupMenu popup && popup.isShowing()
                    && popup.getInvoker() != null && SwingUtilities.isDescendingFrom(popup.getInvoker(), view)) return popup;
        }
        return null;
    }

    private static FileDialog findChooser() {
        for (Window owned : window.getOwnedWindows())
            if (owned instanceof FileDialog chooser && chooser.isShowing()) return chooser;
        return null;
    }

    private static JPopupMenu popup() throws Exception { return waitFor(DefaultMenuDownloadUiAcceptance::findPopup); }
    private static FileDialog chooser() throws Exception { return waitFor(DefaultMenuDownloadUiAcceptance::findChooser); }

    private static <T> T waitFor(Callable<T> query) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        do { T result = edt(query); if (result != null) return result; Thread.sleep(25); }
        while (System.nanoTime() < until);
        throw new IllegalStateException("This test's owned default UI did not appear");
    }

    private static boolean hidden(Object component) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        do {
            boolean gone = edt(() -> component instanceof Window owned
                    ? !owned.isShowing() && !owned.isDisplayable() : !((JPopupMenu) component).isVisible());
            if (gone) return true; Thread.sleep(25);
        } while (System.nanoTime() < until);
        return false;
    }

    private static <T> T edt(Callable<T> call) throws Exception {
        if (SwingUtilities.isEventDispatchThread()) return call.call();
        AtomicReference<T> value = new AtomicReference<>(); AtomicReference<Throwable> error = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> { try { value.set(call.call()); } catch (Throwable caught) { error.set(caught); } });
        if (error.get() != null) throw new IllegalStateException(error.get()); return value.get();
    }

    private static void check(String name, boolean ok) {
        checks++; System.out.println((ok ? "[PASS] " : "[FAIL] ") + name); if (!ok) failures++;
    }
}
