package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.EventModifiers;
import io.vlinx.webview.callback.HandlerRegistration;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.menu.ContextMenuRequest;
import io.vlinx.webview.menu.MenuChoice;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** CEF integration test using synthetic right-click input; does not cover toolkit menu display, OS input, or full content groups. */
public final class ContextMenuNativeAcceptance {
    private record Pending(ContextMenuRequest request, CompletableFuture<MenuChoice> choice) { }
    private static int checks;
    private static int failures;

    private static void check(String name, boolean success) {
        checks++;
        if (!success) failures++;
        System.out.println((success ? "PASS " : "FAIL ") + name);
    }

    private static void until(BooleanSupplier condition, String name) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(10);
        }
        throw new AssertionError(name);
    }

    private static Pending open(Browser browser, LinkedBlockingQueue<Pending> requests,
                                int x, int y) throws Exception {
        browser.setFocus(true).get(5, TimeUnit.SECONDS);
        browser.sendMouseMove(x, y, EventModifiers.NONE).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(x, y, MouseButton.RIGHT, 1,
                EventModifiers.RIGHT_BUTTON_DOWN).get(5, TimeUnit.SECONDS);
        browser.sendMouseRelease(x, y, MouseButton.RIGHT, 1,
                EventModifiers.NONE).get(5, TimeUnit.SECONDS);
        Pending result = requests.poll(10, TimeUnit.SECONDS);
        if (result == null) throw new AssertionError("host did not produce a context menu request");
        System.out.println("REQUEST id=" + result.request().menu().id()
                + " generation=" + result.request().targetGeneration()
                + " x=" + result.request().positionInWidget().x()
                + " y=" + result.request().positionInWidget().y());
        return result;
    }

    private static BrowserEvent.ContextMenuClosed closed(
            LinkedBlockingQueue<BrowserEvent.ContextMenuClosed> events, Pending pending) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < end) {
            BrowserEvent.ContextMenuClosed event = events.poll(100, TimeUnit.MILLISECONDS);
            if (event != null) {
                System.out.println("CLOSED id=" + event.menuId() + " generation="
                        + event.targetGeneration() + " reason=" + event.reason());
                if (event.menuId() == pending.request().menu().id()
                        && event.targetGeneration() == pending.request().targetGeneration()) return event;
            }
        }
        throw new AssertionError("host did not close the active menu request");
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("host path and dedicated working directory required");
        Path host = Path.of(args[0]);
        Path work = Path.of(args[1]);
        Files.createDirectories(work);
        Path first = work.resolve("first.html");
        Path second = work.resolve("second.html");
        Files.writeString(first, "<!doctype html><meta charset='utf-8'><title>Menu lifecycle</title>"
                + "<body style='margin:0;background:#eef'><div id='ready' style='width:640px;height:480px'>first</div>");
        Files.writeString(second, "<!doctype html><meta charset='utf-8'><title>Menu next</title>"
                + "<body style='margin:0;background:#ffe'><div id='ready' style='width:640px;height:480px'>second</div>");
        LinkedBlockingQueue<Pending> requests = new LinkedBlockingQueue<>();
        LinkedBlockingQueue<BrowserEvent.ContextMenuClosed> events = new LinkedBlockingQueue<>();
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = null;
        HandlerRegistration registration = null;
        try {
            browser = Browser.launch(BrowserOptions.builder().hostExecutable(host).instanceId("menu")
                    .runtimeDirectory(work.resolve("runtime")).url(first.toUri().toString())
                    .size(640, 480).deviceScaleFactor(1).listener(event -> {
                        if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null);
                        if (event instanceof BrowserEvent.ContextMenuClosed menuClosed) events.offer(menuClosed);
                    }).build());
            loaded.get(30, TimeUnit.SECONDS);
            check("page actually loaded", "first".equals(browser.executeJavaScript(
                    "document.getElementById('ready').textContent").get(5, TimeUnit.SECONDS)));
            registration = browser.contextMenu().registerDefaultHandler(new Object(), request -> {
                CompletableFuture<MenuChoice> choice = new CompletableFuture<>();
                requests.offer(new Pending(request, choice));
                return choice;
            });
            registration.ready().get(5, TimeUnit.SECONDS);
            Pending firstRequest = open(browser, requests, 61, 73);
            check("menu model comes from real CEF", !firstRequest.request().menu().items().isEmpty());
            check("menu has positive ID and target generation", firstRequest.request().menu().id() > 0
                    && firstRequest.request().targetGeneration() > 0);
            check("menu carries logical widget coordinates", firstRequest.request().positionInWidget().x() == 61
                    && firstRequest.request().positionInWidget().y() == 73);
            firstRequest.choice().complete(MenuChoice.cancel());
            check("cancelling real CEF menu emits close event", closed(events, firstRequest).reason()
                    == BrowserEvent.ContextMenuCloseReason.DISMISSED);
            check("choice cannot be completed twice", !firstRequest.choice().complete(MenuChoice.cancel()));

            browser.contextMenu().setHandlerTimeout(Duration.ofMillis(250)).get(5, TimeUnit.SECONDS);
            Pending timed = open(browser, requests, 82, 93);
            check("subsequent menu ID increments", timed.request().menu().id() > firstRequest.request().menu().id());
            check("host generation increments after config ACK", timed.request().targetGeneration() > firstRequest.request().targetGeneration());
            check("host timeout cancels menu", closed(events, timed).reason()
                    == BrowserEvent.ContextMenuCloseReason.TIMEOUT);
            until(timed.choice()::isCancelled, "timeout did not cancel Java async choice");
            check("timeout cancels Java async choice", timed.choice().isCancelled());
            check("late choice after timeout cannot revive old menu", !timed.choice().complete(MenuChoice.cancel()));

            browser.contextMenu().setHandlerTimeout(Duration.ofSeconds(10)).get(5, TimeUnit.SECONDS);
            Pending navigated = open(browser, requests, 101, 113);
            browser.navigateAndWait(second.toUri().toString(), Duration.ofSeconds(10)).get(15, TimeUnit.SECONDS);
            check("navigation revokes old menu", closed(events, navigated).reason()
                    == BrowserEvent.ContextMenuCloseReason.NAVIGATION);
            until(navigated.choice()::isCancelled, "navigation did not cancel Java async choice");
            check("navigation cancels previous Java async choice", navigated.choice().isCancelled());
            check("new page actually loaded", "second".equals(browser.executeJavaScript(
                    "document.getElementById('ready').textContent").get(5, TimeUnit.SECONDS)));
            Pending nextPage = open(browser, requests, 123, 135);
            check("target generation increments after navigation", nextPage.request().targetGeneration() > navigated.request().targetGeneration());
            check("coordinates belong to new request after navigation", nextPage.request().positionInWidget().x() == 123
                    && nextPage.request().positionInWidget().y() == 135);
            registration.close();
            until(nextPage.choice()::isCancelled, "unregistration did not cancel async choice");
            check("closing default registration cancels active choice", nextPage.choice().isCancelled());
            closed(events, nextPage);
            registration = browser.contextMenu().registerDefaultHandler(new Object(), request -> {
                CompletableFuture<MenuChoice> choice = new CompletableFuture<>();
                requests.offer(new Pending(request, choice));
                return choice;
            });
            registration.ready().get(5, TimeUnit.SECONDS);
            Pending closing = open(browser, requests, 142, 154);
            browser.close();
            until(closing.choice()::isCancelled, "Browser.close did not cancel async choice");
            check("Browser.close cancels active Java choice", closing.choice().isCancelled());
            check("late choice after close cannot complete again", !closing.choice().complete(MenuChoice.cancel()));
        } catch (Throwable error) {
            failures++;
            error.printStackTrace(System.out);
        } finally {
            if (registration != null) registration.close();
            if (browser != null) browser.close();
        }
        System.out.println("CHECKS " + checks + " FAILURES " + failures);
        if (failures != 0) System.exit(1);
    }
}
