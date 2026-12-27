package io.vlinx.webview;

/**
 * Events emitted by the browser host. Subscribe via {@link Browser#addListener}.
 * Callbacks run on the Browser's event executor thread rather than the Swing Event Dispatch Thread;
 * dispatch to the UI thread before updating UI components.
 */
public interface BrowserEvent {

    /** The browser instance has been created and is ready to accept navigation and input commands. */
    record BrowserCreated() implements BrowserEvent {
    }

    /** Started loading a URL. */
    record LoadStarted(String url) implements BrowserEvent {
    }

    /**
     * Finished loading a URL. {@code httpStatus} is the HTTP status code reported by CEF,
     * which may be 0 for local pages or non-HTTP schemes.
     */
    record LoadFinished(String url, int httpStatus) implements BrowserEvent {
    }

    /**
     * The IME composition caret or range position inside the page changed.
     *
     * <p>The coordinates carried by this event allow the IME candidate window to float next to
     * the active caret. Swing's {@code BrowserPanel} subscribes to and handles this event
     * automatically; handle it directly only when implementing a custom UI integration.
     */
    record ImeCompositionRangeChanged(io.vlinx.webview.ime.CompositionRange range)
            implements BrowserEvent {
    }

    /**
     * A load failed due to DNS resolution failure, connection refusal, cancellation, or another error.
     *
     * <p>A failed load does not suppress {@link LoadFinished} because the error page itself
     * completes the loading lifecycle; determine whether a navigation failed by checking whether
     * this event was received.
     *
     * @param url       the URL that failed to load
     * @param errorCode the Chromium network error code (always negative)
     * @param errorText the symbolic error name, such as {@code ERR_NAME_NOT_RESOLVED}
     */
    record LoadFailed(String url, int errorCode, String errorText) implements BrowserEvent {
    }

    /**
     * The loading state changed. This event is more comprehensive than {@link LoadStarted} /
     * {@link LoadFinished}: it also fires when a navigation fails or is canceled, so
     * <b>use this event to determine whether back and forward navigation buttons should be enabled</b>.
     */
    record LoadingStateChanged(boolean loading, boolean canGoBack, boolean canGoForward)
            implements BrowserEvent {
    }

    /** The page title changed. */
    record TitleChanged(String title) implements BrowserEvent {
    }

    /**
     * The URL to display in the address bar changed. May fire multiple times during a single
     * navigation (for example, across redirects).
     */
    record AddressChanged(String url) implements BrowserEvent {
    }

    /**
     * The mouse cursor shape changed.
     *
     * <p>Swing's {@code BrowserPanel} subscribes to and handles this event automatically;
     * handle it directly only when implementing a custom UI layer (see {@code swing.Cursors}
     * for AWT cursor mappings).
     */
    record CursorChanged(CursorType cursor) implements BrowserEvent {
    }

    /**
     * A popup overlay (such as an HTML {@code <select>} dropdown) appeared or disappeared.
     *
     * <p>The UI layer should repaint upon receiving this event: composite the popup overlay when
     * visible, and clear it when hidden. Retrieve the popup bounds and pixels from
     * {@link Browser#popup()}.
     */
    record PopupVisibilityChanged(boolean visible) implements BrowserEvent {
    }

    /**
     * A popup overlay changed position or size. Retrieve the current popup state from
     * {@link Browser#popup()}.
     */
    record PopupBoundsChanged(java.awt.Rectangle bounds) implements BrowserEvent {
    }

    /**
     * A context menu was requested. See {@link ContextMenuParams} for parameter details.
     *
     * <p>The host clears CEF's default menu model, so <b>leaving this event unhandled suppresses
     * the context menu</b> rather than displaying an unmanaged native menu.
     */
    record ContextMenuRequested(ContextMenuParams params) implements BrowserEvent {
    }

    /**
     * An autofill suggestion popup should be displayed.
     *
     * <p><b>This event is emitted only after calling {@code browser.autofillSuggestions().enable()}</b>,
     * and the listener must respond (via {@code pick} or {@code cancel}); otherwise the engine
     * assumes the popup remains open. See {@link io.vlinx.webview.suggestions.AutofillSuggestions}
     * for details and usage.
     *
     * @param suggestions the ordered suggestion items from the engine; pass the list index to {@code pick}
     * @param x           logical X coordinate of the triggering form element relative to the top-left of the viewport
     * @param y           logical Y coordinate of the triggering form element relative to the top-left of the viewport
     * @param width       logical width of the form element
     * @param height      logical height of the form element
     */
    record AutofillSuggestionsShown(java.util.List<io.vlinx.webview.suggestions.Suggestion> suggestions,
                                    int x,
                                    int y,
                                    int width,
                                    int height) implements BrowserEvent {
    }

    /**
     * The engine dismissed the autofill suggestion list (for example, when the input lost focus
     * or the page navigated away).
     *
     * <p>Indices from the previously shown list are invalidated after this event; do not call
     * {@code pick} for it.
     */
    record AutofillSuggestionsHidden() implements BrowserEvent {
    }

    /**
     * The page requested opening a new window (e.g., a {@code target="_blank"} link or {@code window.open}).
     *
     * @param url         the target URL
     * @param frameName   the target frame or window name, usually empty
     * @param disposition the raw CEF {@code WindowOpenDisposition} value
     * @param userGesture whether the request was triggered by an explicit user gesture rather than script automation
     * @param navigated   whether the host navigated in place according to the active {@link PopupPolicy}
     */
    record OpenUrlRequested(String url,
                            String frameName,
                            int disposition,
                            boolean userGesture,
                            boolean navigated,
                            io.vlinx.webview.ui.Rect initialBounds,
                            double scaleFactor) implements BrowserEvent {

        public OpenUrlRequested(String url, String frameName, int disposition, boolean userGesture,
                                boolean navigated) {
            this(url, frameName, disposition, userGesture, navigated, null, 1.0);
        }

        /** Window position and size requested by {@code window.open}, or empty if unspecified. */
        public java.util.Optional<io.vlinx.webview.ui.Rect> initialBoundsOf() {
            return java.util.Optional.ofNullable(initialBounds);
        }
    }

    /**
     * The page started capturing from a camera or microphone.
     * Corresponds to JxBrowser's {@code MediaStreamCaptureStarted}.
     */
    record MediaStreamCaptureStarted(MediaStreamType mediaStreamType) implements BrowserEvent {
    }

    /** The page stopped capturing from a camera or microphone. */
    record MediaStreamCaptureStopped(MediaStreamType mediaStreamType) implements BrowserEvent {
    }

    /**
     * The page requested changing the window position or size ({@code window.moveTo} / {@code resizeTo}).
     * In off-screen mode there is no native browser window, so this event simply reports the request
     * for the embedding application to handle if desired.
     */
    record UpdateBoundsRequested(io.vlinx.webview.ui.Rect bounds, double scaleFactor) implements BrowserEvent {
    }

    /** A frame (including the main frame) started loading. Main-frame loads also emit {@link LoadStarted}. */
    record FrameLoadStarted(io.vlinx.webview.frame.Frame frame, String url) implements BrowserEvent {
    }

    /** A frame finished loading (including subresources). */
    record FrameLoadFinished(io.vlinx.webview.frame.Frame frame, String url, int httpStatus) implements BrowserEvent {
    }

    /** A frame finished parsing its document ({@code DOMContentLoaded}), firing earlier than {@link FrameLoadFinished}. */
    record FrameDocumentLoadFinished(io.vlinx.webview.frame.Frame frame, String url) implements BrowserEvent {
    }

    /** A frame failed to load. */
    record FrameLoadFailed(io.vlinx.webview.frame.Frame frame, String url, int errorCode, String errorText)
            implements BrowserEvent {
    }

    /**
     * A navigation started. Includes same-document navigations ({@code pushState} or fragment changes,
     * where {@code sameDocument} is {@code true}); {@code serverRedirect} indicates a server-side redirect hop.
     */
    record NavigationStarted(String url, io.vlinx.webview.frame.Frame frame, boolean inMainFrame,
                             boolean sameDocument, boolean serverRedirect, boolean userGesture)
            implements BrowserEvent {
        public boolean isInMainFrame() {
            return inMainFrame;
        }

        public boolean isSameDocument() {
            return sameDocument;
        }
    }

    /** A navigation finished. {@code errorCode} is the Chromium network error code (0 on success). */
    record NavigationFinished(String url, io.vlinx.webview.frame.Frame frame, boolean inMainFrame,
                              boolean sameDocument, boolean fragmentNavigation, boolean serverRedirect,
                              boolean committed, int errorCode) implements BrowserEvent {
        public boolean isInMainFrame() {
            return inMainFrame;
        }

        public boolean isSameDocument() {
            return sameDocument;
        }

        public boolean isFragmentNavigation() {
            return fragmentNavigation;
        }

        public boolean isServerRedirect() {
            return serverRedirect;
        }

        public boolean hasCommitted() {
            return committed;
        }
    }

    /** An in-progress navigation was stopped via {@code stopLoad()}. */
    record NavigationStopped(String url) implements BrowserEvent {
    }

    /**
     * The page requested opening an external protocol unhandled by the browser (such as {@code mailto:}
     * or a custom OS scheme). The engine never launches external protocols automatically; call
     * {@code browser.openExternalApp(url)} to proceed, or ignore the event to cancel.
     * The four text fields provide localized default copy for a confirmation dialog.
     */
    record ExternalAppRequested(String url, io.vlinx.webview.frame.Frame frame, String title,
                                String message, String openActionText, String cancelActionText)
            implements BrowserEvent {
    }

    /**
     * The page requested a file chooser dialog. <b>A response is required</b>; see {@link FileDialogRequest}.
     *
     * <p>Swing's {@code BrowserPanel} handles this event by default and opens a standard file chooser.
     */
    record FileDialogRequested(FileDialogRequest request) implements BrowserEvent {
    }

    /** The host canceled a pending file dialog request; no reply may be submitted for {@code dialogId} afterward. */
    record FileDialogClosed(long dialogId, FileDialogCloseReason reason) implements BrowserEvent {
    }

    enum FileDialogCloseReason {
        NAVIGATION, TIMEOUT, BROWSER_CLOSED;

        public static FileDialogCloseReason fromCode(int code) {
            if (code < 0 || code >= values().length) {
                throw new io.vlinx.webview.protocol.ProtocolException("Invalid file dialog close reason");
            }
            return values()[code];
        }
    }

    /** The context menu session ended; no menu selection may be submitted for this {@code menuId}/{@code targetGeneration} afterward. */
    record ContextMenuClosed(long menuId, long targetGeneration,
                             ContextMenuCloseReason reason) implements BrowserEvent {
    }

    enum ContextMenuCloseReason {
        DISMISSED, NAVIGATION, TIMEOUT, BROWSER_CLOSED, CONFIG_CHANGED, REPLACED;

        public static ContextMenuCloseReason fromCode(int code) {
            if (code < 0 || code >= values().length) {
                throw new io.vlinx.webview.protocol.ProtocolException("Invalid context menu close reason");
            }
            return values()[code];
        }
    }

    /** Final message sent by the host before a graceful exit. Not emitted if the host is killed with {@code SIGKILL}. */
    record HostExiting(String reason) implements BrowserEvent {
    }

    /**
     * The Java side detected that the native host process has terminated.
     * Because the browser runs out-of-process, a native crash invalidates only this {@link Browser}
     * instance while leaving the JVM and other instances unaffected.
     *
     * <p>This event only reports termination; it does not automatically restart the host.
     *
     * @param signal   which signal detected the termination first
     * @param exitCode the host process exit code, or {@code null} if the process had not yet been reaped when detected
     */
    record HostTerminated(Signal signal, Integer exitCode) implements BrowserEvent {
    }

    /**
     * A console message logged inside the page via {@code console.log}, {@code warn}, {@code error}, etc.
     * Corresponds to JxBrowser's {@code ConsoleMessageReceived} and {@code js.ConsoleMessage}.
     *
     * @param level   severity level; see {@link ConsoleLevel}
     * @param message the formatted console message text
     * @param source  the originating script URL or identifier
     * @param line    the 1-based line number in the source script
     */
    record ConsoleMessageReceived(ConsoleLevel level, String message, String source, int line)
            implements BrowserEvent {
    }

    /**
     * Severity levels for console messages, corresponding 1-to-1 with CEF's {@code cef_log_severity_t}.
     */
    enum ConsoleLevel {
        /** Unspecified severity reported by the engine. */
        DEFAULT,
        VERBOSE,
        INFO,
        WARNING,
        ERROR,
        FATAL,
        /** An unrecognized severity code returned by the engine. */
        UNKNOWN;

        public static ConsoleLevel fromCode(int code) {
            return switch (code) {
                case 0 -> DEFAULT;
                case 1 -> VERBOSE;
                case 2 -> INFO;
                case 3 -> WARNING;
                case 4 -> ERROR;
                case 5 -> FATAL;
                default -> UNKNOWN;
            };
        }
    }

    /**
     * Status bar text changed (for example, the target URL while hovering over a link, or an empty
     * string when the pointer moves away). Corresponds to JxBrowser's {@code StatusChanged}.
     */
    record StatusChanged(String statusText) implements BrowserEvent {
    }

    /**
     * Page load progress changed, ranging from {@code 0.0} to {@code 1.0}.
     * Corresponds to JxBrowser's {@code LoadProgressChanged}.
     */
    record LoadProgressChanged(double progress) implements BrowserEvent {
    }

    /**
     * The render process state changed. Covers JxBrowser's {@code RenderProcessStarted},
     * {@code RenderProcessTerminated}, {@code BrowserBecameUnresponsive}, and
     * {@code BrowserBecameResponsive}.
     *
     * <p><b>This is distinct from host process termination.</b> When a render process crashes,
     * the page goes blank while the host process remains alive, and navigating again recovers;
     * when the host process terminates, the entire {@link Browser} instance is invalidated and
     * {@link HostTerminated} is emitted instead.
     *
     * @param state         whether the render process started, became unresponsive, became responsive, or terminated
     * @param status        termination category; {@link TerminationStatus#STILL_RUNNING} for non-termination states
     * @param errorCode     meaningful only on termination; preserves the actual error code supplied by CEF
     * @param errorText     error description supplied by CEF's termination callback
     * @param rawStatusCode raw CEF termination status code; empty for non-termination events or four-argument manual construction
     */
    record RenderProcessChanged(RenderProcessState state, TerminationStatus status,
                                int errorCode, String errorText,
                                java.util.OptionalInt rawStatusCode) implements BrowserEvent {
        /** Preserves the four-argument constructor; manually constructed events carry no raw host status code. */
        public RenderProcessChanged(RenderProcessState state, TerminationStatus status,
                                    int errorCode, String errorText) {
            this(state, status, errorCode, errorText, java.util.OptionalInt.empty());
        }

        static RenderProcessChanged fromHostBody(io.vlinx.webview.protocol.BodyReader reader) {
            RenderProcessState state = RenderProcessState.fromCode(reader.i32());
            int rawStatus = reader.i32();
            int errorCode = reader.i32();
            String errorText = reader.string();
            boolean terminated = state == RenderProcessState.TERMINATED;
            return new RenderProcessChanged(state,
                    terminated ? TerminationStatus.fromCode(rawStatus) : TerminationStatus.STILL_RUNNING,
                    errorCode, errorText,
                    terminated ? java.util.OptionalInt.of(rawStatus) : java.util.OptionalInt.empty());
        }
    }

    /** Lifecycle states of a Chromium render process. */
    enum RenderProcessState {
        /** Render process started and is ready to receive commands. */
        STARTED,
        /** Render process has not processed input events for 15 seconds. */
        UNRESPONSIVE,
        /** Render process became responsive again. */
        RESPONSIVE,
        /** Render process exited or crashed. */
        TERMINATED;

        public static RenderProcessState fromCode(int code) {
            return switch (code) {
                case 0 -> STARTED;
                case 1 -> UNRESPONSIVE;
                case 2 -> RESPONSIVE;
                case 3 -> TERMINATED;
                default -> throw new IllegalArgumentException("Unknown render process state: " + code);
            };
        }
    }

    /**
     * Render process termination categories. CEF's termination callback uses its own encoding and
     * must not be decoded by ordinal position in this enum.
     *
     * <p>{@link #NORMAL_TERMINATION} and {@link #STILL_RUNNING} have no corresponding CEF
     * termination callback values. Windows integrity failures and unrecognized CEF codes map to
     * {@link #UNKNOWN}, while {@link RenderProcessChanged#rawStatusCode()} retains the original
     * code for diagnostics.
     */
    enum TerminationStatus {
        /** Clean process exit; not emitted by CEF's termination callback. */
        NORMAL_TERMINATION,
        /** Non-zero exit status. */
        ABNORMAL_TERMINATION,
        /** Terminated by a signal or task manager. */
        PROCESS_WAS_KILLED,
        /** Render process crashed. */
        PROCESS_CRASHED,
        /** Process is still running (used for non-termination state events). */
        STILL_RUNNING,
        /** Child process failed to launch. */
        LAUNCH_FAILED,
        /** Out of memory; on some platforms this may be reported as a crash instead. */
        OOM,
        /** Unmapped status code; inspect {@link RenderProcessChanged#rawStatusCode()} for the raw code. */
        UNKNOWN,
        /** @deprecated Use {@link #NORMAL_TERMINATION}; no longer used when decoding host events. */
        @Deprecated
        NORMAL,
        /** @deprecated Use {@link #OOM}; no longer used when decoding host events. */
        @Deprecated
        OUT_OF_MEMORY;

        /** Decodes a termination status from CEF's {@code cef_termination_status_t} wire code. */
        public static TerminationStatus fromCode(int code) {
            return switch (code) {
                case 0 -> ABNORMAL_TERMINATION;
                case 1 -> PROCESS_WAS_KILLED;
                case 2 -> PROCESS_CRASHED;
                case 3 -> OOM;
                case 4 -> LAUNCH_FAILED;
                default -> UNKNOWN;
            };
        }
    }

    /**
     * A frame inside the page changed lifecycle state. Corresponds to JxBrowser's
     * {@code FrameCreated} and {@code FrameDeleted}.
     *
     * @param change    whether the frame was created, deleted, or detached from its render process
     * @param frameId   the engine-assigned identifier for this frame
     * @param name      the frame name ({@code <iframe name=...>}), or empty if unnamed
     * @param url       the current URL of the frame
     * @param mainFrame whether this is the main frame
     * @param parentId  the parent frame's identifier, or empty for the main frame
     */
    record FrameChanged(FrameChange change, String frameId, String name, String url,
                        boolean mainFrame, String parentId) implements BrowserEvent {
    }

    /** Lifecycle transitions of a page frame. */
    enum FrameChange {
        /** Frame was created. */
        CREATED,
        /** Frame was destroyed. */
        DELETED,
        /**
         * Frame detached from its render process. During a cross-process navigation, the old render
         * process is swapped out and its frames emit {@code DETACHED}; {@link #DELETED} is not
         * guaranteed to follow.
         */
        DETACHED;

        public static FrameChange fromCode(int code) {
            return switch (code) {
                case 0 -> CREATED;
                case 1 -> DELETED;
                case 2 -> DETACHED;
                default -> throw new IllegalArgumentException("Unknown frame change: " + code);
            };
        }
    }

    /**
     * Focus state changed. Corresponds to JxBrowser's {@code FocusRequested}, {@code FocusGained},
     * and {@code FocusLost}.
     *
     * <p><b>In off-screen rendering mode, focus is owned by the embedding application</b>: the engine
     * reports focus transitions, while actual focus state must still be driven via
     * {@link Browser#setFocus}. When page script calls {@code element.focus()}, a
     * {@link FocusChange#REQUESTED} event is emitted.
     *
     * @param change  whether the engine requested focus, gained focus, lost focus via Tab traversal, or blurred
     * @param forward meaningful only for {@link FocusChange#LOST}: {@code true} when tabbing forward (Tab),
     *                {@code false} when tabbing backward (Shift+Tab)
     */
    record FocusChanged(FocusChange change, boolean forward) implements BrowserEvent {
    }

    /**
     * The favicon URLs declared by the page changed. Corresponds to JxBrowser's {@code FaviconChanged}.
     *
     * <p><b>Only icon URLs are reported here, not image bytes.</b> To avoid unnecessary network traffic,
     * the icon image is downloaded lazily only when {@link Browser#favicon()} is called. All icon URLs
     * declared by the page (potentially across multiple sizes) are included.
     */
    record FaviconChanged(java.util.List<String> iconUrls) implements BrowserEvent {
    }

    /** Focus transition types. */
    enum FocusChange {
        /** The engine requested focus. */
        REQUESTED,
        /** The engine gained focus. */
        GAINED,
        /** Tab traversal reached the start or end of the page, yielding focus to the surrounding UI. */
        LOST,
        /** Focus was explicitly removed (via {@code setFocus(false)} / {@code unfocus()}). */
        BLURRED;

        public static FocusChange fromCode(int code) {
            return switch (code) {
                case 0 -> REQUESTED;
                case 1 -> GAINED;
                case 2 -> LOST;
                case 3 -> BLURRED;
                default -> throw new IllegalArgumentException("Unknown focus change: " + code);
            };
        }
    }

    /** Signals indicating that the native host process terminated. */
    enum Signal {
        /** The control-plane socket reached EOF or encountered an I/O error. */
        CONTROL_CHANNEL_CLOSED,
        /** {@link Process#onExit()} completed. */
        PROCESS_EXITED
    }
}
