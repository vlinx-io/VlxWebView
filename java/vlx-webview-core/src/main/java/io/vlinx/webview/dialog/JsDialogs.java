package io.vlinx.webview.dialog;

import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.Message;
import io.vlinx.webview.protocol.MessageType;

import java.io.IOException;
import io.vlinx.webview.callback.AsyncHandlers;
import io.vlinx.webview.callback.HandlerRegistration;
import java.time.Duration;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Entry point for handling JavaScript dialogs, obtained via {@code browser.jsDialogs()}.
 * Corresponds to JxBrowser's {@code AlertCallback}, {@code ConfirmCallback},
 * {@code PromptCallback}, and {@code BeforeUnloadCallback}.
 *
 * <pre>{@code
 * browser.jsDialogs().setHandler(request -> switch (request.type()) {
 *     case ALERT -> JsDialogResponse.ok();
 *     case CONFIRM -> JsDialogResponse.ok();
 *     case PROMPT -> JsDialogResponse.ok("Alice");
 *     case BEFORE_UNLOAD -> JsDialogResponse.leave();
 * }).join();
 * }</pre>
 *
 * <h2>Default Behavior Without a Handler</h2>
 *
 * <p>In off-screen rendering mode there is no native browser window to present built-in dialogs.
 * When <b>no handler is installed</b>, {@code alert} returns immediately without blocking,
 * {@code confirm} evaluates to {@code false}, {@code prompt} evaluates to {@code null}, and pages
 * with {@code beforeunload} listeners allow navigation without prompting. Installing a handler
 * delegates dialog decisions to the application (either showing a toolkit UI dialog or returning
 * a programmatic response).
 *
 * <h2>Synchronous Renderer Blocking</h2>
 *
 * <p>JavaScript dialogs such as {@code alert} block script execution in the renderer until answered.
 * Handlers should complete promptly and must never block on another operation that depends on the
 * same browser instance's event loop.
 */
public final class JsDialogs implements AutoCloseable {

    private final HostChannel channel;
    private volatile JsDialogHandler handler;
    private final AsyncHandlers<JsDialogRequest, JsDialogResponse> handlers;

    public JsDialogs(HostChannel channel) {
        this.channel = channel;
        this.handlers = new AsyncHandlers<>(enabled -> channel.send(MessageType.JS_DIALOG_CONFIG,
                new BodyWriter().u8(enabled ? 1 : 0).toBytes()).thenAccept(response -> {
                    if (response.type() == MessageType.ERROR) throw new CompletionException(
                            new IOException("Failed to configure host dialog callback: " + response.reader().string()));
                }), JsDialogResponse.cancel(), request -> request.type() == JsDialogType.BEFORE_UNLOAD
                        ? JsDialogResponse.leave() : JsDialogResponse.cancel());
    }

    /**
     * Installs a synchronous handler invoked whenever the page triggers a JavaScript dialog.
     *
     * <p>Replaces any previously installed handler; passing {@code null} removes the handler and
     * restores non-blocking default dismissal.
     */
    public CompletableFuture<Void> setHandler(JsDialogHandler handler) {
        this.handler = handler;
        return handlers.setHandler(handler == null ? null : request ->
                CompletableFuture.completedFuture(handler.onDialog(request)));
    }

    /** Installs an asynchronous handler; the callback must schedule UI interaction without blocking the Browser event thread. */
    public CompletableFuture<Void> setAsyncHandler(Function<JsDialogRequest, ? extends CompletionStage<JsDialogResponse>> handler) {
        this.handler = null;
        return handlers.setHandler(handler);
    }

    /** Registers a UI-toolkit default handler; explicit application handlers take precedence, and closing the registration cancels pending requests and restores the prior default. */
    public HandlerRegistration registerDefaultHandler(Object owner,
            Function<JsDialogRequest, ? extends CompletionStage<JsDialogResponse>> handler) {
        return handlers.register(owner, handler);
    }

    /**
     * Installs a per-type callback router (used internally by JxBrowser-style callbacks such as
     * {@code AlertCallback} on {@code Browser}): explicit callbacks take precedence, while types
     * returning {@code null} fall back to the UI component's default handler.
     */
    public CompletableFuture<Void> setCallbackRouter(
            Function<JsDialogRequest, Function<JsDialogRequest, ? extends CompletionStage<JsDialogResponse>>> router,
            boolean active) {
        return handlers.setRouter(router, active);
    }

    public void setHandlerTimeout(Duration timeout) { handlers.setTimeout(timeout); }
    public void invalidateRequest(long id) { handlers.invalidate(id); }
    @Override public void close() { handlers.close(); }

    public JsDialogHandler handler() {
        return handler;
    }

    /** Dispatches an incoming dialog event from the native host (internal entry point called by {@code Browser}). */
    public void onEvent(Message message) {
        var reader = message.reader();
        JsDialogRequest request = new JsDialogRequest(reader.i64(),
                JsDialogType.fromCode(reader.i32()), reader.string(), reader.string(),
                reader.string(), reader.u8() != 0);

        handlers.dispatch(request.id(), request, response -> {
        byte[] body = new BodyWriter()
                .i64(request.id())
                .i32(response.code())
                .string(response.text())
                .toBytes();
        channel.send(MessageType.JS_DIALOG_RESULT, body).exceptionally(e -> {
            System.err.println("[vlx-webview] Failed to deliver dialog response: " + e);
            return null;
        });
        });
    }
}
