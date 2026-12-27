package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.dom.Document;
import io.vlinx.webview.dom.Element;
import io.vlinx.webview.dom.event.Event;
import io.vlinx.webview.dom.event.EventType;
import io.vlinx.webview.frame.Frame;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Diagnostic probe verifying end-to-end DOM event registration, firing, and Java delivery. */
public final class DomEventProbe {

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-dom-probe");
        Files.createDirectories(dir);
        Path page = dir.resolve("probe.html");
        Files.writeString(page, "<!doctype html><meta charset=utf-8><title>Probe</title>"
                + "<button id=b style='position:fixed;left:10px;top:10px;width:200px;height:60px'>Click Me</button>"
                + "<script>window.jsSeen=0;document.getElementById('b')"
                + ".addEventListener('click',function(){window.jsSeen++;});</script>");

        CompletableFuture<Void> loaded = new CompletableFuture<>();
        try (Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url(page.toUri().toString())
                .size(800, 600)
                .inheritHostOutput(Boolean.getBoolean("vlxwebview.hostLog"))
                .listener(event -> {
                    if (event instanceof BrowserEvent.LoadFinished) {
                        loaded.complete(null);
                    }
                })
                .build())) {
            loaded.get(30, TimeUnit.SECONDS);
            Frame frame = browser.mainFrame().orElseThrow();
            Document document = frame.document().orElseThrow();
            Element button = document.findElementById("b").orElseThrow();

            BlockingQueue<Event> received = new LinkedBlockingQueue<>();
            button.addEventListener(EventType.CLICK, received::add, false);
            System.out.println("Listener registered, count: "
                    + button.eventListeners(EventType.CLICK, false).size());

            System.out.println("1. Trigger via DOM click()");
            button.click();
            System.out.println("   Page JS listener count: "
                    + browser.executeJavaScript("window.jsSeen").get(5, TimeUnit.SECONDS));
            System.out.println("   Java received: " + received.poll(3, TimeUnit.SECONDS));
            System.out.println("   Page DOM event error: " + browser.executeJavaScript(
                    "window.__vlxDomEventError || '(none)'").get(5, TimeUnit.SECONDS));

            System.out.println("   Event.prototype getters present: "
                    + browser.executeJavaScript(
                    "['type','eventPhase','bubbles','cancelable','isTrusted','target']"
                            + ".map(function(n){return n+'='+"
                            + "!!(Object.getOwnPropertyDescriptor(Event.prototype,n)||{}).get;})"
                            + ".join(' ')").get(5, TimeUnit.SECONDS));

            System.out.println("2. Trigger via synthetic mouse input");
            browser.sendMouseMove(100, 40, 0).get(5, TimeUnit.SECONDS);
            browser.sendMousePress(100, 40, io.vlinx.webview.MouseButton.LEFT, 1, 0)
                    .get(5, TimeUnit.SECONDS);
            browser.sendMouseRelease(100, 40, io.vlinx.webview.MouseButton.LEFT, 1, 0)
                    .get(5, TimeUnit.SECONDS);
            Thread.sleep(500);
            System.out.println("   Page JS listener cumulative count: "
                    + browser.executeJavaScript("window.jsSeen").get(5, TimeUnit.SECONDS));
            System.out.println("   Java received: " + received.poll(3, TimeUnit.SECONDS));

            System.out.println("3. Keyboard events");
            browser.executeJavaScript(
                    "var i=document.createElement('input');i.id='f';document.body.appendChild(i);"
                            + "window.keySeen=0;i.addEventListener('keydown',function(){window.keySeen++;});")
                    .get(5, TimeUnit.SECONDS);
            Element field = frame.document().orElseThrow().findElementById("f").orElseThrow();
            BlockingQueue<Event> keys = new LinkedBlockingQueue<>();
            field.addEventListener(EventType.KEY_DOWN, keys::add, false);
            browser.setFocus(true).get(5, TimeUnit.SECONDS);
            field.focus();
            System.out.println("   Focused element: " + frame.document().orElseThrow().focusedElement());
            browser.sendKey(io.vlinx.webview.KeyEventKind.RAW_KEY_DOWN, 0x41, 0, 0, 'a', 'a')
                    .get(5, TimeUnit.SECONDS);
            browser.sendKey(io.vlinx.webview.KeyEventKind.CHAR, 0x41, 0, 0, 'a', 'a')
                    .get(5, TimeUnit.SECONDS);
            browser.sendKey(io.vlinx.webview.KeyEventKind.KEY_UP, 0x41, 0, 0, 'a', 'a')
                    .get(5, TimeUnit.SECONDS);
            Thread.sleep(500);
            System.out.println("   Page keydown listener count: "
                    + browser.executeJavaScript("window.keySeen").get(5, TimeUnit.SECONDS));
            System.out.println("   Input value: \""
                    + browser.executeJavaScript("document.getElementById('f').value")
                    .get(5, TimeUnit.SECONDS) + "\"");
            System.out.println("   Java received: " + keys.poll(3, TimeUnit.SECONDS));
        }
    }

    private DomEventProbe() {
    }
}
