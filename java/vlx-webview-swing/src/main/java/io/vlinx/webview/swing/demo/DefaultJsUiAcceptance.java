package io.vlinx.webview.swing.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.dialog.JsDialogResponse;
import io.vlinx.webview.swing.BrowserPanel;
import io.vlinx.webview.swing.BrowserView;
import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JFrame;
import javax.swing.JDialog;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

/** Actual page requests and owned default dialogs; programmatic options are not OS input. */
public final class DefaultJsUiAcceptance {
    private static JFrame frame;
    private static BrowserView view;
    private static int checks, failures;

    public static void main(String[] args) throws Exception {
        Browser browser = null;
        try {
            edt(() -> {
                frame = new JFrame("C R2 owned default dialogs");
                frame.setContentPane(new JPanel()); frame.setSize(360, 240);
                frame.setLocation(70, 70); frame.setVisible(true); return null;
            });
            Path page = Path.of(System.getProperty("user.home"), "default-js.html");
            Files.writeString(page, "<!doctype html><meta charset='utf-8'><p>C R2 defaults</p>");
            AtomicReference<CompletableFuture<Void>> load = new AtomicReference<>(new CompletableFuture<>());
            browser = Browser.launch(BrowserOptions.builder().url(page.toUri().toString()).size(360, 210)
                    .listener(e -> { if (e instanceof BrowserEvent.LoadFinished) load.get().complete(null); }).build());
            load.get().get(20, TimeUnit.SECONDS);
            Browser actual = browser;
            attach(actual);
            CompletableFuture<Object> confirm = browser.executeJavaScript("confirm('C R2 accept')");
            Shown first = shown();
            check("real confirm is displayed by this view's owned default dialog", edt(() ->
                    first.dialog().isShowing() && "C R2 accept".equals(first.pane().getMessage())));
            answer(first, true, null);
            check("default confirm selection returns true to the real page", Boolean.TRUE.equals(confirm.get(10, TimeUnit.SECONDS)));

            CompletableFuture<Object> prompt = browser.executeJavaScript("prompt('C R2 prompt','seed')");
            Shown input = shown();
            check("default prompt preserves the actual request's initial text", edt(() ->
                    input.pane().getWantsInput() && "seed".equals(input.pane().getInitialSelectionValue())));
            answer(input, true, "chosen");
            check("default prompt returns the selected text to the real page", "chosen".equals(prompt.get(10, TimeUnit.SECONDS)));

            browser.jsDialogs().setAsyncHandler(request -> CompletableFuture.completedFuture(JsDialogResponse.ok())).get(10, TimeUnit.SECONDS);
            check("explicit application handler takes priority over default UI", Boolean.TRUE.equals(
                    browser.executeJavaScript("confirm('C R2 explicit')").get(10, TimeUnit.SECONDS)) && edt(() -> findShown() == null));
            browser.jsDialogs().setAsyncHandler(null).get(10, TimeUnit.SECONDS);
            CompletableFuture<Object> canceled = browser.executeJavaScript("confirm('C R2 restored')");
            answer(shown(), false, null);
            check("removing explicit handler restores default cancellation", Boolean.FALSE.equals(canceled.get(10, TimeUnit.SECONDS)));

            CompletableFuture<Object> detached = browser.executeJavaScript("confirm('C R2 detach')");
            Shown old = shown();
            edt(() -> { view.close(); return null; });
            check("view close disposes its dialog and cancels only its request", hidden(old.dialog())
                    && Boolean.FALSE.equals(detached.get(10, TimeUnit.SECONDS)) && browser.isAlive());
            attach(browser);
            CompletableFuture<Object> alert = browser.executeJavaScript("alert('C R2 rebuilt');true");
            answer(shown(), true, null);
            check("rebuilt public view supplies defaults for a new real request", Boolean.TRUE.equals(alert.get(10, TimeUnit.SECONDS)));

            CompletableFuture<Object> obsolete = browser.executeJavaScript("confirm('C R2 navigate')");
            Shown navigated = shown(); load.set(new CompletableFuture<>());
            browser.navigate("about:blank").get(10, TimeUnit.SECONDS); load.get().get(20, TimeUnit.SECONDS);
            boolean dismissed = hidden(navigated.dialog());
            // Only this old, already dismissed pane is touched. It cannot stand in for a new request.
            answer(navigated, true, null);
            check("navigation dismisses the old dialog and a late choice cannot approve it",
                    dismissed && noApproval(obsolete));

            CompletableFuture<Object> closed = browser.executeJavaScript("confirm('C R2 close')");
            Shown closing = shown(); browser.close();
            boolean closedWindow = hidden(closing.dialog()); answer(closing, true, null);
            check("Browser close dismisses its default UI and rejects a late choice", closedWindow && noApproval(closed));
        } catch (Throwable error) { if (failures == 0) failures++; error.printStackTrace(); }
        finally {
            edt(() -> { if (view != null) view.close(); if (frame != null) frame.dispose(); return null; });
            if (browser != null) browser.close();
        }
        System.out.println("CHECKS=" + checks + " FAILURES=" + failures);
        System.exit(checks == 10 && failures == 0 ? 0 : 1);
    }

    private static void attach(Browser browser) throws Exception {
        BrowserPanel panel = edt(() -> {
            view = BrowserView.newInstance(browser); frame.setContentPane(view); frame.validate();
            return (BrowserPanel) view.getComponent(0);
        });
        panel.defaultHandlersReady().get(10, TimeUnit.SECONDS);
    }
    private record Shown(JDialog dialog, JOptionPane pane) { }
    private static Shown findShown() {
        for (Window owned : frame.getOwnedWindows()) {
            if (owned instanceof JDialog dialog && dialog.isShowing()) {
                JOptionPane pane = findPane(dialog); if (pane != null) return new Shown(dialog, pane);
            }
        }
        return null;
    }
    private static JOptionPane findPane(Container container) {
        for (Component child : container.getComponents()) {
            if (child instanceof JOptionPane pane) return pane;
            if (child instanceof Container nested) { JOptionPane result = findPane(nested); if (result != null) return result; }
        }
        return null;
    }
    private static Shown shown() throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        do { Shown result = edt(DefaultJsUiAcceptance::findShown); if (result != null) return result; Thread.sleep(25); }
        while (System.nanoTime() < until);
        throw new IllegalStateException("This test's default dialog did not become visible");
    }
    private static void answer(Shown shown, boolean accept, String text) throws Exception {
        edt(() -> {
            if (text != null) shown.pane().setInputValue(text);
            Object[] options = shown.pane().getOptions();
            shown.pane().setValue(accept ? options[0] : options[options.length - 1]); return null;
        });
    }
    private static boolean hidden(Window window) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        do { if (edt(() -> !window.isShowing() && !window.isDisplayable())) return true; Thread.sleep(25); }
        while (System.nanoTime() < until); return false;
    }
    private static boolean noApproval(CompletableFuture<Object> future) throws Exception {
        try {
            Object value = future.get(10, TimeUnit.SECONDS);
            System.out.println("OBSOLETE_SCRIPT value=" + value);
            return Boolean.FALSE.equals(value);
        } catch (java.util.concurrent.CancellationException invalidated) {
            System.out.println("OBSOLETE_SCRIPT canceled=true"); return true;
        } catch (java.util.concurrent.ExecutionException error) {
            Throwable cause = error.getCause();
            System.out.println("OBSOLETE_SCRIPT error=" + cause);
            if (cause instanceof io.vlinx.webview.ObjectClosedException) return true;
            throw error;
        }
    }
    private static <T> T edt(Callable<T> call) throws Exception {
        if (SwingUtilities.isEventDispatchThread()) return call.call();
        AtomicReference<T> value = new AtomicReference<>(); AtomicReference<Throwable> error = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> { try { value.set(call.call()); } catch (Throwable t) { error.set(t); } });
        if (error.get() != null) throw new IllegalStateException(error.get()); return value.get();
    }
    private static void check(String name, boolean ok) {
        checks++; System.out.println((ok ? "[PASS] " : "[FAIL] ") + name); if (!ok) failures++;
    }
}
