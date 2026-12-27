package io.vlinx.webview.javafx.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ObjectClosedException;
import io.vlinx.webview.dialog.JsDialogResponse;
import io.vlinx.webview.javafx.BrowserView;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.DialogPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import javafx.stage.Window;

/** Actual page/default dialogs with public actions on this test's own controls, not OS input. */
public final class DefaultJsUiAcceptance {
    private static Stage stage;
    private static BrowserView view;
    private static int checks, failures;

    public static void main(String[] args) throws Exception {
        Browser browser = null;
        CompletableFuture<Void> started = new CompletableFuture<>();
        Platform.startup(() -> { Platform.setImplicitExit(false); started.complete(null); });
        started.get(10, TimeUnit.SECONDS);
        try {
            fx(() -> {
                stage = new Stage(); stage.setTitle("Owned FX defaults");
                stage.setScene(new Scene(new StackPane(), 360, 240)); stage.show(); return null;
            });
            Path page = Path.of(System.getProperty("user.home"), "default-js-fx.html");
            Files.writeString(page, "<!doctype html><meta charset='utf-8'><p>FX defaults</p>");
            AtomicReference<CompletableFuture<Void>> load = new AtomicReference<>(new CompletableFuture<>());
            browser = Browser.launch(BrowserOptions.builder().url(page.toUri().toString()).size(360, 210)
                    .listener(e -> { if (e instanceof BrowserEvent.LoadFinished) load.get().complete(null); }).build());
            load.get().get(20, TimeUnit.SECONDS);
            attach(browser);
            CompletableFuture<Object> confirm = browser.executeJavaScript("confirm('FX accept')");
            Shown first = shown();
            check("real confirm belongs to this Stage and retains the request message", fx(() ->
                    first.window().isShowing() && "FX accept".equals(first.pane().getContentText())));
            answer(first, true, null);
            check("default confirm button returns true to the real page", Boolean.TRUE.equals(confirm.get(10, TimeUnit.SECONDS)));

            CompletableFuture<Object> prompt = browser.executeJavaScript("prompt('FX prompt','seed')");
            Shown input = shown();
            check("default prompt retains its actual initial text", fx(() -> {
                TextField editor = (TextField) input.pane().lookup(".text-field");
                return editor != null && "seed".equals(editor.getText());
            }));
            answer(input, true, "chosen");
            check("default prompt returns selected text to the real page", "chosen".equals(prompt.get(10, TimeUnit.SECONDS)));

            browser.jsDialogs().setAsyncHandler(request -> CompletableFuture.completedFuture(JsDialogResponse.ok())).get(10, TimeUnit.SECONDS);
            check("explicit handler takes priority over default UI", Boolean.TRUE.equals(
                    browser.executeJavaScript("confirm('FX explicit')").get(10, TimeUnit.SECONDS))
                    && fx(() -> findShown() == null));
            browser.jsDialogs().setAsyncHandler(null).get(10, TimeUnit.SECONDS);
            CompletableFuture<Object> canceled = browser.executeJavaScript("confirm('FX restored')");
            answer(shown(), false, null);
            check("removing explicit handler restores default cancellation", Boolean.FALSE.equals(canceled.get(10, TimeUnit.SECONDS)));

            CompletableFuture<Object> detached = browser.executeJavaScript("confirm('FX detach')");
            Shown old = shown(); fx(() -> { view.close(); return null; });
            check("view close hides its dialog and cancels only its request", hidden(old.window())
                    && Boolean.FALSE.equals(detached.get(10, TimeUnit.SECONDS)) && browser.isAlive());
            attach(browser);
            CompletableFuture<Object> alert = browser.executeJavaScript("alert('FX rebuilt');true");
            answer(shown(), true, null);
            check("rebuilt view supplies defaults for a new real request", Boolean.TRUE.equals(alert.get(10, TimeUnit.SECONDS)));

            CompletableFuture<Object> obsolete = browser.executeJavaScript("confirm('FX navigate')");
            Shown navigated = shown(); load.set(new CompletableFuture<>());
            browser.navigate("about:blank").get(10, TimeUnit.SECONDS); load.get().get(20, TimeUnit.SECONDS);
            boolean dismissed = hidden(navigated.window()); answer(navigated, true, null);
            check("navigation hides the old dialog and a late choice cannot approve it", dismissed && noApproval(obsolete));

            CompletableFuture<Object> closed = browser.executeJavaScript("confirm('FX close')");
            Shown closing = shown(); browser.close();
            boolean closedWindow = hidden(closing.window()); answer(closing, true, null);
            check("Browser close hides its default UI and rejects late choice", closedWindow && noApproval(closed));
        } catch (Throwable error) {
            if (failures == 0) failures++;
            error.printStackTrace();
        } finally {
            fx(() -> { if (view != null) view.close(); if (stage != null) stage.close(); return null; });
            if (browser != null) browser.close();
            Platform.exit();
        }
        System.out.println("CHECKS=" + checks + " FAILURES=" + failures);
        System.exit(checks == 10 && failures == 0 ? 0 : 1);
    }

    private static void attach(Browser browser) throws Exception {
        BrowserView attached = fx(() -> {
            view = BrowserView.newInstance(browser); stage.getScene().setRoot(view); return view;
        });
        attached.defaultHandlersReady().get(10, TimeUnit.SECONDS);
    }

    private record Shown(Stage window, DialogPane pane) { }

    private static Shown findShown() {
        for (Window owned : Window.getWindows()) {
            if (owned instanceof Stage candidate && candidate.getOwner() == stage && candidate.isShowing()
                    && candidate.getScene() != null && candidate.getScene().getRoot() instanceof DialogPane pane) {
                return new Shown(candidate, pane);
            }
        }
        return null;
    }

    private static Shown shown() throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        do {
            Shown result = fx(DefaultJsUiAcceptance::findShown);
            if (result != null) return result;
            Thread.sleep(25);
        } while (System.nanoTime() < until);
        throw new IllegalStateException("This Stage's default dialog did not become visible");
    }

    private static void answer(Shown shown, boolean accept, String text) throws Exception {
        fx(() -> {
            if (text != null) {
                TextField editor = (TextField) shown.pane().lookup(".text-field");
                if (editor == null) throw new IllegalStateException("Prompt editor absent");
                editor.setText(text);
            }
            var type = shown.pane().getButtonTypes().stream().filter(button -> accept
                    ? button.getButtonData().isDefaultButton() : button.getButtonData().isCancelButton())
                    .findFirst().orElseThrow();
            ((Button) shown.pane().lookupButton(type)).fire(); return null;
        });
    }

    private static boolean hidden(Window window) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        do { if (fx(() -> !window.isShowing())) return true; Thread.sleep(25); }
        while (System.nanoTime() < until);
        return false;
    }

    private static boolean noApproval(CompletableFuture<Object> future) throws Exception {
        try {
            Object value = future.get(10, TimeUnit.SECONDS);
            System.out.println("OBSOLETE_SCRIPT value=" + value); return Boolean.FALSE.equals(value);
        } catch (java.util.concurrent.CancellationException invalidated) {
            System.out.println("OBSOLETE_SCRIPT canceled=true"); return true;
        } catch (java.util.concurrent.ExecutionException error) {
            Throwable cause = error.getCause(); System.out.println("OBSOLETE_SCRIPT error=" + cause);
            if (cause instanceof ObjectClosedException) return true;
            throw error;
        }
    }

    private static <T> T fx(Callable<T> work) throws Exception {
        if (Platform.isFxApplicationThread()) return work.call();
        CompletableFuture<T> result = new CompletableFuture<>();
        Platform.runLater(() -> { try { result.complete(work.call()); } catch (Throwable error) { result.completeExceptionally(error); } });
        return result.get(10, TimeUnit.SECONDS);
    }

    private static void check(String name, boolean ok) {
        checks++; System.out.println((ok ? "[PASS] " : "[FAIL] ") + name); if (!ok) failures++;
    }
}
