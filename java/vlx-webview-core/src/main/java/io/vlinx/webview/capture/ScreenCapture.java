package io.vlinx.webview.capture;

import io.vlinx.webview.protocol.BodyReader;
import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.Message;
import io.vlinx.webview.protocol.MessageType;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Entry point for screen and window capture, obtained via {@code browser.screenCapture()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.capture} package and
 * {@code browser.captureSessions()}.
 *
 * <pre>{@code
 * ScreenCapture capture = browser.screenCapture();
 * capture.setHandler(request -> {
 *     CaptureSource screen = request.sources().screens().get(0);
 *     return CaptureDecision.selectSource(screen, AudioCaptureMode.IGNORE);
 * }).join();
 * capture.addObserver(event -> System.out.println(event));
 * }</pre>
 *
 * <h2>OS Screen Recording Permission</h2>
 *
 * <p>On macOS, screen capture requires Screen Recording permission. When permission is missing, the
 * engine still executes the request flow but fails to start the video stream, rejecting the page's
 * promise with {@code NotReadableError: Could not start video source}. Check permission status via
 * {@link #screenRecordingPermitted()} to distinguish missing OS authorization from engine errors:
 *
 * <pre>{@code
 * if (!capture.screenRecordingPermitted().join()) {
 *     // Grant permission in System Settings -> Privacy & Security -> Screen Recording
 * }
 * }</pre>
 *
 * <p>{@link #requestScreenRecordingPermission()} triggers the macOS system prompt only on the first
 * request for the application; subsequent calls return the current authorization status immediately,
 * and granting permission in System Settings requires restarting the application to take effect.
 *
 * <h2>Implementation Notes and Limitations</h2>
 *
 * <p>Because CEF exposes only an allow/deny media access hook without source selection, source
 * selection is mediated by wrapping {@code navigator.mediaDevices.getDisplayMedia} in each page to
 * query the configured {@link CaptureHandler} and delegate to {@code getUserMedia} with Chromium's
 * desktop capture constraints ({@code chromeMediaSource: 'desktop'} and {@code chromeMediaSourceId}),
 * following the same approach as Electron's {@code desktopCapturer}.
 *
 * <p>This brings three architectural limitations:
 *
 * <ul>
 *   <li><b>{@code getDisplayMedia} wrapping is observable by page scripts.</b> It becomes an own
 *       property on {@code navigator.mediaDevices} with a non-native {@code toString()}. Calling
 *       {@code MediaDevices.prototype.getDisplayMedia.call(...)} directly bypasses the wrapper and
 *       falls back to the engine's default behavior.</li>
 *   <li><b>Capturing a browser tab/instance directly via {@code DesktopMediaID} is unavailable;</b>
 *       see {@link CaptureSources#browsers()}.</li>
 *   <li><b>Chromium's built-in source picker dialog is unavailable in OSR mode;</b> see
 *       {@link CaptureDecision}.</li>
 * </ul>
 */
public final class ScreenCapture {

    private final HostChannel channel;
    private final Map<Long, CaptureSession> sessions = new ConcurrentHashMap<>();
    private final List<Consumer<CaptureEvent>> observers = new CopyOnWriteArrayList<>();
    private volatile CaptureHandler handler;

    private volatile java.util.function.Function<String, io.vlinx.webview.frame.Frame> frameResolver;

    /** Sets the resolver that maps an origin URL to a {@code Frame}. For internal use by {@code Browser}. */
    public void frameResolver(java.util.function.Function<String, io.vlinx.webview.frame.Frame> resolver) {
        this.frameResolver = resolver;
    }

    public ScreenCapture(HostChannel channel) {
        this.channel = channel;
    }

    /**
     * Installs or replaces the handler consulted whenever a page requests screen capture.
     *
     * <p>Passing {@code null} removes the current handler, reverting to the engine default
     * (capturing the entire primary screen).
     */
    public CompletableFuture<Void> setHandler(CaptureHandler handler) {
        this.handler = handler;
        byte[] body = new BodyWriter().u8(handler != null ? 1 : 0).toBytes();
        return channel.send(MessageType.CAPTURE_CONFIG, body).thenApply(this::requireOk);
    }

    public CaptureHandler handler() {
        return handler;
    }

    /** Enumerates the capture sources currently available on the machine. */
    public CompletableFuture<CaptureSources> sources() {
        return channel.send(MessageType.CAPTURE_SOURCES, new byte[0]).thenApply(response -> {
            requireOk(response);
            return readSources(response.reader());
        });
    }

    /** Queries whether OS Screen Recording permission is currently granted without prompting. */
    public CompletableFuture<Boolean> screenRecordingPermitted() {
        return permission(false);
    }

    /**
     * Requests OS Screen Recording permission.
     *
     * <p>macOS displays the system prompt only on the first request for a given application; if
     * previously denied, this returns the current status without prompting again. After enabling
     * permission in System Settings, the application must be restarted for it to take effect.
     */
    public CompletableFuture<Boolean> requestScreenRecordingPermission() {
        return permission(true);
    }

    /**
     * Returns all currently active capture sessions for this browser instance.
     * Corresponds to JxBrowser's {@code browser.captureSessions()}.
     */
    public List<CaptureSession> list() {
        return sessions.values().stream().filter(CaptureSession::isActive).toList();
    }

    /** Registers an observer notified on the instance's event thread when capture sessions start or stop. */
    public void addObserver(Consumer<CaptureEvent> observer) {
        observers.add(observer);
    }

    public void removeObserver(Consumer<CaptureEvent> observer) {
        observers.remove(observer);
    }

    /** Dispatches capture events pushed from the native host. Invoked internally by {@code Browser}. */
    public void onEvent(Message message) {
        switch (message.type()) {
            case MessageType.CAPTURE_REQUEST -> onRequest(message);
            case MessageType.CAPTURE_STARTED -> onStarted(message);
            case MessageType.CAPTURE_STOPPED -> onStopped(message);
            default -> {
                // Ignore unrelated event types.
            }
        }
    }

    private void onRequest(Message message) {
        BodyReader reader = message.reader();
        long callId = reader.i64();
        String url = reader.string();
        boolean audioRequested = reader.u8() != 0;
        CaptureSources sources = readSources(reader);
        io.vlinx.webview.frame.Frame frame = frameResolver == null ? null : frameResolver.apply(url);

        CaptureHandler current = handler;
        CaptureDecision decision = CaptureDecision.cancel();
        if (current != null) {
            try {
                CaptureDecision given =
                        current.onStart(new CaptureRequest(url, audioRequested, sources, frame));
                if (given != null) {
                    decision = given;
                }
            } catch (RuntimeException e) {
                // Treat handler exceptions as cancellation so the page's pending Promise settles cleanly.
                System.err.println("[vlx-webview] Screen capture handler threw an exception; treating as cancel: " + e);
            }
        }
        byte[] body = new BodyWriter()
                .i64(callId)
                .i32(decision.action())
                .string(decision.sourceId())
                .u8(decision.audio() ? 1 : 0)
                .toBytes();
        // Fire-and-forget on the event thread to avoid blocking subsequent events.
        channel.send(MessageType.CAPTURE_DECISION, body);
    }

    private void onStarted(Message message) {
        BodyReader reader = message.reader();
        long id = reader.i64();
        String sourceId = reader.string();
        String sourceName = reader.string();
        CaptureSourceType type = CaptureSourceType.of(reader.i32());
        boolean audio = reader.u8() != 0;
        CaptureSession session = new CaptureSession(channel, id,
                new CaptureSource(type, sourceId, sourceName, "", 0, 0), audio);
        sessions.put(id, session);
        fire(new CaptureEvent.Started(session));
    }

    private void onStopped(Message message) {
        BodyReader reader = message.reader();
        long id = reader.i64();
        String reason = reader.string();
        CaptureSession session = sessions.remove(id);
        if (session == null) {
            // Capture failed before a Started event was emitted; synthesize a placeholder session
            // so observers still receive the failure reason.
            session = new CaptureSession(channel, id,
                    new CaptureSource(CaptureSourceType.SCREEN, "", "", "", 0, 0), false);
        }
        session.markStopped();
        fire(new CaptureEvent.Stopped(session, reason));
    }

    private void fire(CaptureEvent event) {
        for (Consumer<CaptureEvent> observer : observers) {
            try {
                observer.accept(event);
            } catch (RuntimeException e) {
                System.err.println("[vlx-webview] Screen capture event observer threw an exception: " + e);
            }
        }
    }

    private CompletableFuture<Boolean> permission(boolean request) {
        byte[] body = new BodyWriter().u8(request ? 1 : 0).toBytes();
        return channel.send(MessageType.CAPTURE_PERMISSION, body).thenApply(response -> {
            requireOk(response);
            return response.reader().u8() != 0;
        });
    }

    private static CaptureSources readSources(BodyReader reader) {
        boolean permitted = reader.u8() != 0;
        int count = reader.i32();
        List<CaptureSource> sources = new ArrayList<>(Math.max(0, count));
        for (int i = 0; i < count; i++) {
            sources.add(new CaptureSource(CaptureSourceType.of(reader.i32()), reader.string(),
                    reader.string(), reader.string(), reader.i32(), reader.i32()));
        }
        return new CaptureSources(sources, permitted);
    }

    private <T> T requireOk(Message response) {
        if (response.type() == MessageType.ERROR) {
            throw new CompletionException(
                    new IOException("Host error: " + response.reader().string()));
        }
        return null;
    }
}
