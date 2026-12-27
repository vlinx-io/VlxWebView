package io.vlinx.webview;

import io.vlinx.webview.protocol.BodyReader;
import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.ProtocolException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Raw status code decoding and real renderer termination regression; does not cover host crashes or all platform statuses. */
public final class RenderTerminationAcceptance {
    private static int checks;
    private static int failures;

    private static void check(String name, boolean value) {
        checks++;
        if (!value) failures++;
        System.out.println((value ? "PASS " : "FAIL ") + name);
    }

    private static BrowserEvent.RenderProcessChanged decode(int state, int raw, int error, String text) {
        return BrowserEvent.RenderProcessChanged.fromHostBody(new BodyReader(
                new BodyWriter().i32(state).i32(raw).i32(error).string(text).toBytes()));
    }

    private static void staticFrames() {
        var expected = List.of(BrowserEvent.TerminationStatus.ABNORMAL_TERMINATION,
                BrowserEvent.TerminationStatus.PROCESS_WAS_KILLED,
                BrowserEvent.TerminationStatus.PROCESS_CRASHED,
                BrowserEvent.TerminationStatus.OOM, BrowserEvent.TerminationStatus.LAUNCH_FAILED);
        for (int code = 0; code < expected.size(); code++) {
            var event = decode(3, code, -1073741819, "synthetic \u539f\u7801");
            check("CEF termination code " + code, event.state() == BrowserEvent.RenderProcessState.TERMINATED
                    && event.status() == expected.get(code) && event.rawStatusCode().orElse(-1) == code
                    && event.errorCode() == -1073741819 && "synthetic \u539f\u7801".equals(event.errorText()));
        }
        for (int code : new int[]{5, 42, -99}) {
            var event = decode(3, code, 73, "unmapped");
            check("unmapped raw termination code " + code,
                    event.status() == BrowserEvent.TerminationStatus.UNKNOWN
                            && event.rawStatusCode().orElse(0) == code && event.errorCode() == 73);
        }
        for (int state : new int[]{0, 1, 2}) {
            var event = decode(state, 0, 0, "");
            check("non-termination placeholder state " + state,
                    event.state() != BrowserEvent.RenderProcessState.TERMINATED
                            && event.status() == BrowserEvent.TerminationStatus.STILL_RUNNING
                            && event.rawStatusCode().isEmpty());
        }
        check("normal termination is not raw CEF zero",
                BrowserEvent.TerminationStatus.fromCode(0) != BrowserEvent.TerminationStatus.NORMAL_TERMINATION);
        var manual = new BrowserEvent.RenderProcessChanged(BrowserEvent.RenderProcessState.TERMINATED,
                BrowserEvent.TerminationStatus.PROCESS_WAS_KILLED, 9, "manual");
        check("legacy four-argument constructor retains absent raw code", manual.rawStatusCode().isEmpty());
        byte[] full = new BodyWriter().i32(3).i32(2).i32(-9).string("crashed").toBytes();
        for (int length : new int[]{8, full.length - 1}) {
            boolean rejected = false;
            try {
                BrowserEvent.RenderProcessChanged.fromHostBody(new BodyReader(java.util.Arrays.copyOf(full, length)));
            } catch (ProtocolException expectedError) {
                rejected = true;
            }
            check("truncated renderer body rejected at " + length, rejected);
        }
        boolean rejected = false;
        try { decode(99, 0, 0, ""); } catch (IllegalArgumentException expectedError) { rejected = true; }
        check("unknown process event kind rejected", rejected);
    }

    private static void until(BooleanSupplier condition, Duration timeout) throws Exception {
        long end = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(25);
        }
        throw new AssertionError("condition did not become true within " + timeout);
    }

    private static boolean pageReady(Browser browser, String token) {
        try {
            return token.equals(browser.executeJavaScript("document.title").get(2, TimeUnit.SECONDS));
        } catch (Exception unavailable) {
            return false;
        }
    }

    private static void nativeScene(Path host, Path work, String name, String faultUrl,
                                    BrowserEvent.TerminationStatus expected, int raw) throws Exception {
        Path page = work.resolve(name + ".html");
        String token = "render-" + name;
        Files.writeString(page, "<!doctype html><meta charset=utf-8><title>" + token + "</title><p>synthetic</p>");
        List<BrowserEvent> events = new CopyOnWriteArrayList<>();
        Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(host)
                .runtimeDirectory(work.resolve("runtime")).instanceId("renderer-" + name)
                .url(page.toUri().toString()).size(400, 300).listener(events::add).build());
        try {
            until(() -> pageReady(browser, token), Duration.ofSeconds(10));
            check(name + " page ready", true);
            check(name + " initial event is running with no termination raw code", events.stream()
                    .anyMatch(e -> e instanceof BrowserEvent.RenderProcessChanged p
                            && p.state() == BrowserEvent.RenderProcessState.STARTED
                            && p.status() == BrowserEvent.TerminationStatus.STILL_RUNNING && p.rawStatusCode().isEmpty()));
            events.clear();
            browser.navigate(faultUrl).exceptionally(error -> null);
            until(() -> events.stream().anyMatch(e -> e instanceof BrowserEvent.RenderProcessChanged p
                    && p.state() == BrowserEvent.RenderProcessState.TERMINATED), Duration.ofSeconds(10));
            var terminated = events.stream().filter(e -> e instanceof BrowserEvent.RenderProcessChanged p
                    && p.state() == BrowserEvent.RenderProcessState.TERMINATED)
                    .map(e -> (BrowserEvent.RenderProcessChanged) e).findFirst().orElseThrow();
            System.out.println("EVENT scene=" + name + " status=" + terminated.status()
                    + " rawCode=" + terminated.rawStatusCode().orElse(-1) + " errorCode=" + terminated.errorCode()
                    + " hostPid=" + browser.hostProcessId());
            check(name + " actual terminated classification", terminated.status() == expected);
            check(name + " actual raw CEF code", terminated.rawStatusCode().orElse(-1) == raw);
            check(name + " host remains alive", browser.isAlive()
                    && ProcessHandle.of(browser.hostProcessId()).map(ProcessHandle::isAlive).orElse(false));
            check(name + " renderer event did not become host termination", events.stream()
                    .noneMatch(e -> e instanceof BrowserEvent.HostTerminated));
            events.clear();
            browser.navigate(page.toUri().toString()).get(5, TimeUnit.SECONDS);
            until(() -> pageReady(browser, token), Duration.ofSeconds(10));
            check(name + " public page execution recovered", token.equals(browser.executeJavaScript("document.title")
                    .get(5, TimeUnit.SECONDS)));
            check(name + " recovered renderer running event", events.stream()
                    .anyMatch(e -> e instanceof BrowserEvent.RenderProcessChanged p
                            && p.state() == BrowserEvent.RenderProcessState.STARTED && p.rawStatusCode().isEmpty()));
        } finally {
            browser.close();
        }
        check(name + " owner closed", !browser.isAlive());
    }

    public static void main(String[] args) {
        try {
            staticFrames();
            if (args.length == 2) {
                Path host = Path.of(args[0]); Path work = Path.of(args[1]); Files.createDirectories(work);
                nativeScene(host, work, "kill", "chrome://kill", BrowserEvent.TerminationStatus.PROCESS_WAS_KILLED, 1);
                nativeScene(host, work, "crash", "chrome://crash", BrowserEvent.TerminationStatus.PROCESS_CRASHED, 2);
            } else if (args.length != 0) {
                throw new IllegalArgumentException("expected zero arguments or host and synthetic scope");
            }
        } catch (Throwable error) {
            failures++; error.printStackTrace();
        }
        System.out.println("CHECKS=" + checks + " FAILURES=" + failures);
        if (failures != 0) System.exit(1);
    }
}
