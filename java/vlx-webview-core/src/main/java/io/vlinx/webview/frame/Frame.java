package io.vlinx.webview.frame;

import io.vlinx.webview.dom.Document;
import io.vlinx.webview.dom.Dom;
import io.vlinx.webview.dom.PointInspection;
import io.vlinx.webview.ui.Point;
import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.Message;
import io.vlinx.webview.protocol.MessageType;
import io.vlinx.webview.protocol.Results;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Function;

/**
 * A frame within a web page, obtained from {@code browser.mainFrame()} or {@code browser.frames()}.
 *
 * <pre>{@code
 * Frame frame = browser.mainFrame().orElseThrow();
 * String html = frame.html();
 * String selected = frame.selectionAsText();
 * frame.localStorage().putItem("token", "abc");
 * }</pre>
 *
 * <h2>Child Frames</h2>
 *
 * <p>{@link #children()} lists direct child frames and {@link #parent()} navigates upward.
 * Child frames support querying name, URL, HTML source, plain text, loading by URL, editor commands,
 * script evaluation with return values, DOM documents, selection queries, and origin-scoped web storage.
 * Creation and disposal of frames can be observed via {@code BrowserEvent.FrameChanged} or typed frame events.
 */
public final class Frame {

    private final Dom dom;
    private final HostChannel channel;
    private final Function<String, CompletableFuture<Object>> eval;
    /** Host-side frame identifier; empty string denotes the main frame. */
    private final String frameId;
    private volatile Object browser;

    /** Constructed by {@link Dom}; callers should not instantiate directly. */
    public Frame(Dom dom, HostChannel channel, Function<String, CompletableFuture<Object>> eval) {
        this(dom, channel, eval, "", null);
    }

    private Frame(Dom dom, HostChannel channel, Function<String, CompletableFuture<Object>> eval,
                  String frameId, Object browser) {
        this.dom = dom;
        this.channel = channel;
        this.eval = eval;
        this.frameId = frameId;
        this.browser = browser;
    }

    /** Associates this frame with its owning Browser. <b>Internal use only</b>, called after Browser construction. */
    public void attachBrowser(Object browser) {
        this.browser = browser;
    }

    /** Returns the {@link io.vlinx.webview.Browser} that owns this frame. */
    public io.vlinx.webview.Browser browser() {
        return (io.vlinx.webview.Browser) browser;
    }

    /** Returns whether this is the main frame without querying the host. */
    public boolean isMainFrame() {
        return frameId.isEmpty();
    }

    /** Host-side frame identifier (empty string for the main frame), useful for diagnostics. */
    public String frameId() {
        return frameId;
    }

    /** Returns the parent frame synchronously, or empty if this is the main frame. */
    public Optional<Frame> parent() {
        return awaitSync(parentAsync(), "parent frame");
    }

    /** Returns the direct child frames synchronously. */
    public List<Frame> children() {
        return awaitSync(childrenAsync(), "child frames");
    }

    public CompletableFuture<Optional<Frame>> parentAsync() {
        return request(FrameOp.PARENT, "").thenApply(response -> {
            List<Map<String, String>> records = Results.records(response);
            return records.isEmpty() ? Optional.empty() : Optional.of(childOf(records.get(0)));
        });
    }

    /**
     * Asynchronously lists direct child frames in engine order. Cross-origin iframes are included
     * because the frame tree is maintained in the browser process outside same-origin restrictions.
     */
    public CompletableFuture<List<Frame>> childrenAsync() {
        return request(FrameOp.CHILDREN, "").thenApply(response -> {
            List<Frame> frames = new java.util.ArrayList<>();
            for (Map<String, String> record : Results.records(response)) {
                frames.add(childOf(record));
            }
            return List.copyOf(frames);
        });
    }

    /** Creates a {@link Frame} instance from a host frame record. <b>Internal use only.</b> */
    public Frame frameOf(Map<String, String> record) {
        return childOf(record);
    }

    private Frame childOf(Map<String, String> record) {
        String id = record.getOrDefault("id", "");
        if ("1".equals(record.get("main"))) {
            return dom.mainFrame();
        }
        Function<String, CompletableFuture<Object>> childEval = browser instanceof io.vlinx.webview.Browser owner
                ? code -> owner.executeJavaScriptInFrame(id, code) : null;
        return new Frame(dom, channel, childEval, id, browser);
    }

    /**
     * Executes an editing command on the currently focused editable region and selection.
     *
     * @return {@code true} if {@code execCommand} succeeded (or if routed through the native frame interface
     *         or Blink editing dispatch), {@code false} if no editable region is focused or the command is inapplicable
     * @throws UnsupportedOperationException if {@link EditorCommand.Name#isSupported()} is {@code false}
     */
    public boolean execute(EditorCommand command) {
        return awaitCommand(executeAsync(command));
    }

    /** Asynchronous counterpart of {@link #execute(EditorCommand)}. */
    public CompletableFuture<Boolean> executeAsync(EditorCommand command) {
        EditorCommand.Name name = command.name();
        switch (name.route()) {
            case FRAME -> {
                String frameCommand = switch (name) {
                    case COPY -> "copy";
                    case CUT -> "cut";
                    case PASTE -> "paste";
                    case DELETE -> "delete";
                    case SELECT_ALL -> "selectAll";
                    case UNDO -> "undo";
                    case REDO -> "redo";
                    default -> throw new IllegalStateException(name.toString());
                };
                return ok(FrameOp.EDIT_COMMAND, frameCommand).thenApply(v -> true);
            }
            case EXEC_COMMAND -> {
                String script = "document.execCommand(" + quote(name.domCommand()) + ", false, "
                        + quote(command.value()) + ")";
                return js(script).thenApply(Boolean.TRUE::equals);
            }
            case EDITING -> {
                // Dispatch Blink editing commands to the focused frame via CDP Input.dispatchKeyEvent commands.
                if (!(browser instanceof io.vlinx.webview.Browser owner)) {
                    throw new UnsupportedOperationException("This Frame is not attached to a Browser and cannot execute editor commands");
                }
                String params = "{\"type\":\"rawKeyDown\",\"commands\":[" + quote(name.editingCommand()) + "]}";
                return owner.devToolsCall("Input.dispatchKeyEvent", params)
                        .thenCompose(ignored -> owner.devToolsCall("Input.dispatchKeyEvent", "{\"type\":\"keyUp\"}"))
                        .thenApply(ignored -> true);
            }
            default -> throw new UnsupportedOperationException("Editor command " + name + " has no execution route");
        }
    }

    /**
     * Checks whether the specified editor command is currently enabled. Document formatting commands
     * query {@code document.queryCommandEnabled}; copy, cut, and paste are evaluated from selection and
     * editable focus state (since scripts cannot query clipboard command readiness directly); select-all
     * is always {@code true}; undo, redo, and delete query the engine; Blink editing commands return {@code true}.
     */
    public boolean isCommandEnabled(EditorCommand.Name name) {
        return awaitCommand(isCommandEnabledAsync(name));
    }

    /** Asynchronous counterpart of {@link #isCommandEnabled(EditorCommand.Name)}. */
    public CompletableFuture<Boolean> isCommandEnabledAsync(EditorCommand.Name name) {
        return switch (name.route()) {
            case FRAME -> switch (name) {
                case SELECT_ALL -> CompletableFuture.completedFuture(true);
                case COPY, CUT, PASTE -> js(CLIPBOARD_STATE.replace("$KIND", quote(name.name()))).thenApply(Boolean.TRUE::equals);
                case UNDO -> js("document.queryCommandEnabled('undo')").thenApply(Boolean.TRUE::equals);
                case REDO -> js("document.queryCommandEnabled('redo')").thenApply(Boolean.TRUE::equals);
                case DELETE -> js("document.queryCommandEnabled('delete')").thenApply(Boolean.TRUE::equals);
                default -> CompletableFuture.completedFuture(true);
            };
            case EDITING -> CompletableFuture.completedFuture(true);
            case EXEC_COMMAND -> js("document.queryCommandEnabled(" + quote(name.domCommand()) + ")")
                    .thenApply(Boolean.TRUE::equals);
            default -> CompletableFuture.completedFuture(false);
        };
    }

    /**
     * Returns a JSON helper bound to this frame's JavaScript context. Parsed objects remain live
     * JavaScript objects within this frame's context and become invalid after navigation.
     */
    public io.vlinx.webview.js.Json json() {
        return new io.vlinx.webview.js.Json() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> T parse(String text) {
                java.util.Objects.requireNonNull(text, "json");
                if (text.isBlank()) throw new IllegalArgumentException("JSON text must not be empty or blank");
                if (browser instanceof io.vlinx.webview.Browser owner) {
                    return (T) owner.executeJavaScriptInFrameInline(frameId, "JSON.parse(" + quote(text) + ")");
                }
                try {
                    return (T) js("JSON.parse(" + quote(text) + ")").get(30, java.util.concurrent.TimeUnit.SECONDS);
                } catch (java.util.concurrent.ExecutionException e) {
                    Throwable cause = e.getCause() == null ? e : e.getCause();
                    if (cause instanceof RuntimeException runtime) {
                        throw runtime;
                    }
                    throw new io.vlinx.webview.JsException(cause.getMessage());
                } catch (java.util.concurrent.TimeoutException | InterruptedException e) {
                    throw new io.vlinx.webview.JsException("Timed out or interrupted while waiting for page response");
                }
            }

            @Override
            public String stringify(io.vlinx.webview.js.JsObject object) {
                Object text = object.apply("(function (o) { return JSON.stringify(o); })");
                return text instanceof String value ? value : "";
            }
        };
    }

    /** Inspects the DOM node at the given viewport point synchronously. Available on the main frame only. */
    public PointInspection inspect(Point point) {
        return inspect(point.x(), point.y());
    }

    public PointInspection inspect(int x, int y) {
        requireMain("inspect");
        return dom.inspect(x, y);
    }

    /**
     * Queries the actual OS process ID of this frame's render process in the host OS namespace.
     * Never infers a PID from DOM handle salts, and resolves the real OS PID separately from CEF's
     * internal {@code child_id} on Linux. Throws if process identity cannot be confirmed after navigation or disposal.
     */
    public RenderProcess renderProcess() {
        io.vlinx.webview.Browser owner = browser();
        if (owner == null) throw new UnsupportedOperationException("This Frame is not associated with a Browser");
        Message response = owner.frameOperationInline(FrameOp.RENDER_PROCESS.ordinal(), frameId, "");
        List<Map<String, String>> records = Results.records(response);
        if (records.size() != 1) throw new IllegalStateException("Host did not return render process identity");
        int pid = Integer.parseInt(records.get(0).getOrDefault("pid", "0"));
        if (pid <= 0) throw new IllegalStateException("Host did not confirm actual render process PID");
        return new RenderProcess(pid);
    }

    private static String quote(String text) {
        return io.vlinx.webview.Json.stringify(text);
    }

    private void requireMain(String what) {
        if (!frameId.isEmpty()) {
            throw new UnsupportedOperationException(what + " is only available on the main frame; use FrameElement.contentDocument() for child frame documents");
        }
    }

    /**
     * Returns the current DOM {@link Document} of this frame, or empty if the page has not loaded yet.
     *
     * <p>This synchronous method blocks the calling thread until the result arrives. It may be called
     * from any thread except restricted protocol/event threads; see {@link io.vlinx.webview.dom.DomThreadException}.
     */
    public Optional<Document> document() {
        if (frameId.isEmpty()) return dom.document();
        // Child frame (including cross-origin): obtain document within its own execution context so handles belong to that frame.
        Object value = awaitSync(js("document"), "child frame document");
        return value instanceof Document document ? Optional.of(document) : Optional.empty();
    }

    /** Evaluates whether copy, cut, or paste is currently enabled based on input/page selection and editable focus. */
    private static final String CLIPBOARD_STATE = "(function (kind) {"
            + " const a = document.activeElement;"
            + " const field = a && (a.tagName === 'INPUT' || a.tagName === 'TEXTAREA') && typeof a.selectionStart === 'number';"
            + " const fieldEditable = field && !a.readOnly && !a.disabled;"
            + " const s = getSelection();"
            + " const node = s && s.anchorNode ? (s.anchorNode.nodeType === 1 ? s.anchorNode : s.anchorNode.parentElement) : null;"
            + " const richEditable = !!(node && node.isContentEditable);"
            + " const selected = field ? a.selectionEnd > a.selectionStart : !!(s && !s.isCollapsed && s.toString().length > 0);"
            + " const editableFocus = fieldEditable || !!(a && a.isContentEditable);"
            + " if (kind === 'COPY') return selected;"
            + " if (kind === 'CUT') return selected && (field ? fieldEditable : richEditable);"
            + " return editableFocus;"
            + "})($KIND)";

    /** Returns whether blocking synchronously on the current thread would deadlock (control channel reader thread or internal event thread). */
    private boolean mustNotBlock() {
        return browser instanceof io.vlinx.webview.Browser owner && owner.mustNotBlockHere();
    }

    private <T> T awaitSync(CompletableFuture<T> future, String what) {
        if (mustNotBlock()) {
            throw new IllegalStateException("Cannot block synchronously waiting for " + what + " on the control channel reader thread or event thread; use the async method instead");
        }
        if (browser instanceof io.vlinx.webview.Browser owner && !owner.isAlive()) {
            throw new io.vlinx.webview.ObjectClosedException("Browser is already closed");
        }
        try {
            return future.get(60, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for " + what, e);
        } catch (java.util.concurrent.ExecutionException e) {
            if (browser instanceof io.vlinx.webview.Browser owner && !owner.isAlive()) {
                throw new io.vlinx.webview.ObjectClosedException("Browser is already closed");
            }
            Throwable cause = e.getCause() instanceof java.util.concurrent.CompletionException c && c.getCause() != null ? c.getCause() : e.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            throw new IllegalStateException("Failed to get " + what + ": " + cause.getMessage(), cause);
        } catch (java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException("Timed out waiting for " + what, e);
        }
    }

    private boolean awaitCommand(CompletableFuture<Boolean> future) {
        if (mustNotBlock()) {
            throw new IllegalStateException("Cannot block synchronously waiting for editor command result on the control channel reader thread or event thread; use the *Async method instead");
        }
        try {
            return Boolean.TRUE.equals(future.get(30, java.util.concurrent.TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for editor command result", e);
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause() instanceof java.util.concurrent.CompletionException c && c.getCause() != null ? c.getCause() : e.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            throw new IllegalStateException("Editor command failed: " + cause.getMessage(), cause);
        } catch (java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException("Timed out waiting for editor command result", e);
        }
    }

    /** Two Frame instances represent the same frame if they belong to the same browser and share the same frame identifier. */
    @Override
    public boolean equals(Object other) {
        return other instanceof Frame frame && frame.dom == dom && frame.frameId.equals(frameId);
    }

    @Override
    public int hashCode() {
        return System.identityHashCode(dom) * 31 + frameId.hashCode();
    }

    /** Alias for {@link #isMainFrame()}. */
    public boolean isMain() {
        return isMainFrame();
    }

    /** Returns the frame's name attribute ({@code <iframe name=...>}), or an empty string if unnamed. Synchronous. */
    public String name() {
        return awaitSync(nameAsync(), "frame name");
    }

    public CompletableFuture<String> nameAsync() {
        return info().thenApply(record -> record.getOrDefault("name", ""));
    }

    /** Returns the current URL of this frame synchronously. */
    public String url() {
        return awaitSync(urlAsync(), "frame URL");
    }

    public CompletableFuture<String> urlAsync() {
        return info().thenApply(record -> record.getOrDefault("url", ""));
    }

    /**
     * Returns the HTML source of this frame.
     *
     * <p><b>Serialized from the live DOM rather than the raw HTTP response body.</b> Any mutations
     * made by scripts are reflected here. To inspect raw response bytes, intercept network responses
     * through {@code browser.network()}.
     */
    public String html() {
        return awaitSync(htmlAsync(), "frame HTML");
    }

    public CompletableFuture<String> htmlAsync() {
        return oneString(FrameOp.SOURCE, "");
    }

    /** Returns the rendered plain text of this frame (visible text stripped of HTML tags) synchronously. */
    public String text() {
        return awaitSync(textAsync(), "frame text");
    }

    public CompletableFuture<String> textAsync() {
        return oneString(FrameOp.TEXT, "");
    }

    /** Navigates this frame to the given URL, returning once the host accepts the request (without waiting for load completion). */
    public void loadUrl(String url) {
        awaitSync(loadUrlAsync(url), "load request");
    }

    public CompletableFuture<Void> loadUrlAsync(String url) {
        return ok(FrameOp.LOAD_URL, url);
    }

    /**
     * Evaluates JavaScript in this frame and waits for the result (numbers map to {@code Double}, etc.).
     * Blocks the calling thread; avoid calling on UI threads, and throws {@link IllegalStateException}
     * if called on the control channel reader thread or event thread. Throws {@link IllegalArgumentException}
     * if {@code code} is empty, and {@link io.vlinx.webview.JsException} if the script throws.
     */
    @SuppressWarnings("unchecked")
    public <T> T executeJavaScript(String code) {
        java.util.Objects.requireNonNull(code, "javaScript");
        if (code.isEmpty()) throw new IllegalArgumentException("JavaScript code must not be empty");
        return (T) awaitSync(js(code), "script result");
    }

    /** Evaluates JavaScript asynchronously and delivers the result to {@code callback} on the Browser's configured callback executor. */
    @SuppressWarnings("unchecked")
    public <T> void executeJavaScript(String code, java.util.function.Consumer<T> callback) {
        java.util.Objects.requireNonNull(callback, "callback");
        java.util.Objects.requireNonNull(code, "javaScript");
        if (code.isEmpty()) throw new IllegalArgumentException("JavaScript code must not be empty");
        js(code).thenAccept(value -> callback.accept((T) value));
    }

    /** Asynchronous script evaluation entry point returning a value; supports both same-origin and cross-origin child frames. */
    public CompletableFuture<Object> executeJavaScriptAsync(String code) {
        return js(code);
    }

    /**
     * Opens the frame's page source.
     *
     * <p><b>Saves the source to a temporary file and opens it in the OS default text editor</b>
     * rather than opening a {@code view-source:} browser tab (off-screen rendering has no tab strip).
     * Matches {@code CefFrame::ViewSource} behavior.
     */
    public CompletableFuture<Void> viewSource() {
        return ok(FrameOp.VIEW_SOURCE, "");
    }

    /** Returns the currently selected plain text synchronously, or an empty string if nothing is selected. */
    public String selectionAsText() {
        return awaitSync(selectionAsTextAsync(), "selected text");
    }

    /** Returns the currently selected HTML fragment synchronously. */
    public String selectionAsHtml() {
        return awaitSync(selectionAsHtmlAsync(), "selected HTML");
    }

    /** Returns whether this frame currently has a non-empty selection synchronously. */
    public boolean hasSelection() {
        return awaitSync(hasSelectionAsync(), "selection");
    }

    public CompletableFuture<String> selectionAsTextAsync() {
        return js("String(window.getSelection())").thenApply(String::valueOf);
    }

    /**
     * Asynchronously returns the HTML of the current selection, or an empty string if nothing is selected.
     *
     * <p>Clones the selection {@code Range} into a temporary container and reads its {@code innerHTML},
     * producing a <b>well-formed HTML fragment with balanced boundary tags</b> even when the selection
     * spans across paragraph boundaries.
     */
    public CompletableFuture<String> selectionAsHtmlAsync() {
        return js("(function(){var s=window.getSelection();"
                + "if(!s||s.rangeCount===0||s.isCollapsed)return '';"
                + "var d=document.createElement('div');"
                + "d.appendChild(s.getRangeAt(0).cloneContents());"
                + "return d.innerHTML;})()").thenApply(String::valueOf);
    }

    public CompletableFuture<Boolean> hasSelectionAsync() {
        return js("(function(){var s=window.getSelection();"
                + "return !!s && s.rangeCount>0 && !s.isCollapsed;})()")
                .thenApply(Boolean.TRUE::equals);
    }

    /** Returns the {@code localStorage} handle for this frame's document. */
    public WebStorage localStorage() {
        return new WebStorage(requireEval(), "window.localStorage", this::mustNotBlock);
    }

    /** Returns the {@code sessionStorage} handle for this frame's document. */
    public WebStorage sessionStorage() {
        return new WebStorage(requireEval(), "window.sessionStorage", this::mustNotBlock);
    }

    /**
     * Runs a synchronous DOM task on the dedicated DOM worker thread.
     *
     * <p>Useful when performing a sequence of synchronous DOM calls from a UI thread without freezing the UI.
     */
    public <T> CompletableFuture<T> async(Callable<T> task) {
        return dom.async(task);
    }

    /**
     * Returns the number of unreleased DOM node handles. <b>Diagnostic utility.</b>
     *
     * <p>This count resets to 0 upon page navigation when all live handles are automatically invalidated.
     * A monotonically growing count during steady-state usage indicates a loop acquiring DOM nodes without closing them.
     */
    public int liveNodeCount() {
        return dom.liveNodeCount();
    }

    // ---------------------------------------------------------------- Internal

    /** Frame sub-operation opcodes matching {@code FrameOp} in {@code frame_ops.h} on the host side. */
    private enum FrameOp {
        SOURCE, TEXT, INFO, LOAD_URL, VIEW_SOURCE, PARENT, CHILDREN, EXECUTE_SCRIPT, EDIT_COMMAND, RENDER_PROCESS
    }

    private CompletableFuture<Map<String, String>> info() {
        return request(FrameOp.INFO, "").thenApply(response -> {
            List<Map<String, String>> records = Results.records(response);
            return records.isEmpty() ? Map.<String, String>of() : records.get(0);
        });
    }

    private CompletableFuture<String> oneString(FrameOp op, String argument) {
        return request(op, argument).thenApply(response -> {
            List<String> values = Results.strings(response);
            return values.isEmpty() ? "" : values.get(0);
        });
    }

    private CompletableFuture<Void> ok(FrameOp op, String argument) {
        return request(op, argument).thenAccept(Results::ok);
    }

    private CompletableFuture<Message> request(FrameOp op, String argument) {
        if (channel == null) {
            return CompletableFuture.failedFuture(
                    new UnsupportedOperationException("This Frame is not attached to a Browser and has no control channel"));
        }
        byte[] body = new BodyWriter()
                .i32(op.ordinal())
                .string(frameId)   // empty string denotes the main frame
                .string(argument)
                .toBytes();
        return channel.send(MessageType.FRAME_OP, body).thenApply(response -> {
            if (response.type() == MessageType.ERROR) {
                throw new CompletionException(
                        new IOException("Host error: " + response.reader().string()));
            }
            return response;
        });
    }

    private CompletableFuture<Object> js(String code) {
        return requireEval().apply(code);
    }

    private Function<String, CompletableFuture<Object>> requireEval() {
        if (eval == null) {
            throw new UnsupportedOperationException(frameId.isEmpty()
                    ? "This Frame is not attached to a Browser and cannot execute scripts"
                    : "Script return values are unavailable on this child frame; use FrameElement.contentDocument() for child frame documents");
        }
        return eval;
    }
}
