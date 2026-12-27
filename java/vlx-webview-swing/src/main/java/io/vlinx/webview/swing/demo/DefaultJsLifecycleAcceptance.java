package io.vlinx.webview.swing.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ObjectClosedException;
import io.vlinx.webview.dom.Document;
import io.vlinx.webview.frame.Frame;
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
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

/** The original navigation/close assertions, with separate observable lifecycle phases. */
public final class DefaultJsLifecycleAcceptance {
    private static JFrame window;
    private static BrowserView view;
    private static final Trace trace = new Trace();
    private static int checks, failures;

    public static void main(String[] args) throws Exception {
        Browser browser = null;
        Document oldDocument = null;
        Shown navigated = null;
        CompletableFuture<Object> obsolete = null;
        try {
            edt(() -> {
                window = new JFrame("C R2 owned JS lifecycle");
                window.setContentPane(new JPanel()); window.setSize(360, 240);
                window.setLocation(70, 70); window.setVisible(true); return null;
            });
            Path page = Path.of(System.getProperty("user.home"), "default-js-lifecycle.html");
            Files.writeString(page, "<!doctype html><meta charset='utf-8'><p>C R2 lifecycle</p>");
            trace.initialUrl = page.toUri().toString();
            trace.phase = "launch";
            browser = Browser.launch(BrowserOptions.builder().url(trace.initialUrl).size(360, 210)
                    .listener(trace::event).build());
            trace.owner = browser;
            await("initial-load", trace.initialLoad, 20);
            Browser actual = browser;
            BrowserPanel panel = edt(() -> {
                view = BrowserView.newInstance(actual); window.setContentPane(view); window.validate();
                return (BrowserPanel) view.getComponent(0);
            });
            await("defaults-ready", panel.defaultHandlersReady(), 10);

            // Capture before the blocking page dialog. isClosed() later reads only local validity.
            oldDocument = browser.mainFrame().orElseThrow().document().orElseThrow();
            trace.document("before-dialog", oldDocument);
            trace.line("native-request/reset/terminal and document-generation are not publicly observed");
            trace.phase = "navigation-dialog";
            obsolete = browser.executeJavaScript("confirm('C R2 navigate')");
            observe("old-script", obsolete);
            navigated = shown();
            state("before-navigate", browser, oldDocument, obsolete, navigated);

            trace.phase = "navigation-ack";
            CompletableFuture<?> ack = browser.navigate("about:blank");
            observe("navigate-ack", ack);
            await("navigate-ack", ack, 10);
            state("after-ack", browser, oldDocument, obsolete, navigated);
            await("target-load", trace.targetLoad, 20);
            state("after-load", browser, oldDocument, obsolete, navigated);
            boolean dismissed = hidden(navigated.dialog());
            // Touch only the old pane, after observing that it was dismissed.
            answer(navigated);
            check("navigation dismisses the old dialog and a late choice cannot approve it",
                    dismissed && noApproval(obsolete));

            trace.phase = "close-dialog";
            CompletableFuture<Object> closed = browser.executeJavaScript("confirm('C R2 close')");
            observe("close-script", closed);
            Shown closing = shown();
            trace.phase = "browser-close";
            browser.close();
            state("after-close", browser, oldDocument, closed, closing);
            boolean closedWindow = hidden(closing.dialog()); answer(closing);
            check("Browser close dismisses its default UI and rejects a late choice", closedWindow && noApproval(closed));
        } catch (Throwable error) {
            if (failures == 0) failures++;
            trace.line("failure=" + error.getClass().getName());
            state("failure-before-cleanup", browser, oldDocument, obsolete, navigated);
            error.printStackTrace();
        } finally {
            trace.phase = "fixture-cleanup";
            edt(() -> { if (view != null) view.close(); if (window != null) window.dispose(); return null; });
            if (browser != null) browser.close();
        }
        System.out.println("CHECKS=" + checks + " FAILURES=" + failures);
        System.exit(checks == 2 && failures == 0 ? 0 : 1);
    }

    private static void observe(String label, CompletableFuture<?> future) {
        future.whenComplete((value, error) -> trace.line(label + " completion="
                + (error == null ? "returned" : error.getClass().getName())
                + " value=" + (value instanceof Boolean ? value : "not-logged")
                + " canceled=" + future.isCancelled()));
    }

    private static void await(String label, CompletableFuture<?> future, int seconds) throws Exception {
        trace.phase = label;
        trace.line("wait-begin timeoutSeconds=" + seconds);
        try {
            future.get(seconds, TimeUnit.SECONDS);
            trace.line("wait-returned");
        } catch (Exception error) {
            trace.line("wait-failed type=" + error.getClass().getName());
            throw error;
        }
    }

    private static void state(String label, Browser browser, Document document,
            CompletableFuture<?> script, Shown shown) throws Exception {
        trace.line(label + " browserAlive=" + (browser == null ? "unobserved" : browser.isAlive())
                + " oldDocumentClosed=" + (document == null ? "unobserved" : document.isClosed())
                + " scriptDone=" + (script == null ? "unobserved" : script.isDone())
                + " scriptCanceled=" + (script == null ? "unobserved" : script.isCancelled())
                + " scriptExceptional=" + (script == null ? "unobserved" : script.isCompletedExceptionally())
                + " dialog=" + (shown == null ? "unobserved" : edt(() ->
                        "showing:" + shown.dialog().isShowing() + ",displayable:" + shown.dialog().isDisplayable())));
    }

    private static final class Trace {
        private final long start = System.nanoTime();
        private long sequence;
        private volatile String phase = "setup";
        private volatile Browser owner;
        private String initialUrl;
        private final CompletableFuture<Void> initialLoad = new CompletableFuture<>();
        private final CompletableFuture<Void> targetLoad = new CompletableFuture<>();

        synchronized void line(String details) {
            System.out.println("JS_LIFECYCLE sequence=" + (++sequence) + " elapsedNanos="
                    + (System.nanoTime() - start) + " phase=" + phase + " " + details);
        }

        void document(String label, Document document) {
            line(label + " documentClosed=" + document.isClosed() + " " + frame(document.frame())
                    + " publicDocumentGeneration=unobserved");
        }

        private String frame(Frame frame) {
            return "frameId='" + frame.frameId() + "' mainAlias=" + frame.isMainFrame()
                    + " browserOwnerMatches=" + (owner == null ? "unobserved" : frame.browser() == owner);
        }

        void event(BrowserEvent event) {
            if (event instanceof BrowserEvent.LoadStarted value) {
                line("LoadStarted url=" + value.url());
            } else if (event instanceof BrowserEvent.LoadFinished value) {
                line("LoadFinished url=" + value.url() + " status=" + value.httpStatus());
                if (value.url().equals(initialUrl)) initialLoad.complete(null);
                if (value.url().equals("about:blank")) targetLoad.complete(null);
            } else if (event instanceof BrowserEvent.LoadFailed value) {
                line("LoadFailed url=" + value.url() + " code=" + value.errorCode());
            } else if (event instanceof BrowserEvent.FrameLoadStarted value) {
                line("FrameLoadStarted url=" + value.url() + " " + frame(value.frame()));
            } else if (event instanceof BrowserEvent.FrameLoadFinished value) {
                line("FrameLoadFinished url=" + value.url() + " " + frame(value.frame()));
            } else if (event instanceof BrowserEvent.FrameDocumentLoadFinished value) {
                line("FrameDocumentLoadFinished url=" + value.url() + " " + frame(value.frame()));
            } else if (event instanceof BrowserEvent.FrameLoadFailed value) {
                line("FrameLoadFailed url=" + value.url() + " code=" + value.errorCode() + " " + frame(value.frame()));
            } else if (event instanceof BrowserEvent.NavigationStarted value) {
                line("NavigationStarted url=" + value.url() + " sameDocument=" + value.sameDocument()
                        + " inMainFrame=" + value.inMainFrame() + " " + frame(value.frame()));
            } else if (event instanceof BrowserEvent.NavigationFinished value) {
                line("NavigationFinished url=" + value.url() + " sameDocument=" + value.sameDocument()
                        + " committed=" + value.committed() + " " + frame(value.frame()));
            } else if (event instanceof BrowserEvent.LoadingStateChanged value) {
                line("LoadingStateChanged loading=" + value.loading());
            }
        }
    }

    private record Shown(JDialog dialog, JOptionPane pane) { }

    private static Shown findShown() {
        for (Window owned : window.getOwnedWindows()) {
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
        do { Shown result = edt(DefaultJsLifecycleAcceptance::findShown); if (result != null) return result; Thread.sleep(25); }
        while (System.nanoTime() < until);
        throw new IllegalStateException("This test's default dialog did not become visible");
    }

    private static void answer(Shown shown) throws Exception {
        edt(() -> { shown.pane().setValue(shown.pane().getOptions()[0]); return null; });
    }

    private static boolean hidden(Window dialog) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        do { if (edt(() -> !dialog.isShowing() && !dialog.isDisplayable())) return true; Thread.sleep(25); }
        while (System.nanoTime() < until); return false;
    }

    private static boolean noApproval(CompletableFuture<Object> future) throws Exception {
        try {
            Object value = future.get(10, TimeUnit.SECONDS);
            trace.line("old-script value=" + value); return Boolean.FALSE.equals(value);
        } catch (java.util.concurrent.CancellationException invalidated) {
            trace.line("old-script canceled=true"); return true;
        } catch (java.util.concurrent.ExecutionException error) {
            Throwable cause = error.getCause(); trace.line("old-script error=" + cause.getClass().getName());
            if (cause instanceof ObjectClosedException) return true;
            throw error;
        }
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
