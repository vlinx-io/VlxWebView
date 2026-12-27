package io.vlinx.webview.swt;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.DragOperations;
import io.vlinx.webview.ime.CompositionRange;
import io.vlinx.webview.ime.CompositionUnderline;
import io.vlinx.webview.ime.TextRange;
import org.eclipse.swt.dnd.DND;
import org.eclipse.swt.dnd.DropTarget;
import org.eclipse.swt.dnd.DropTargetAdapter;
import org.eclipse.swt.dnd.DropTargetEvent;
import org.eclipse.swt.dnd.FileTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.graphics.TextStyle;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.widgets.IME;
import org.eclipse.swt.widgets.Caret;
import org.eclipse.swt.widgets.Event;
import java.util.function.Consumer;
import io.vlinx.webview.FrameBuffer;
import io.vlinx.webview.KeyEventKind;
import io.vlinx.webview.KeyTranslation;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.NativeKeyCodes;
import io.vlinx.webview.PopupLayer;

import org.eclipse.swt.SWT;
import org.eclipse.swt.events.FocusAdapter;
import org.eclipse.swt.events.FocusEvent;
import org.eclipse.swt.events.KeyEvent;
import org.eclipse.swt.events.KeyListener;
import org.eclipse.swt.events.MouseEvent;
import org.eclipse.swt.events.MouseListener;
import org.eclipse.swt.events.MouseMoveListener;
import org.eclipse.swt.events.MouseWheelListener;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.PaletteData;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.FileDialog;

import java.awt.Rectangle;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Renders frames from a {@link Browser} onto an SWT {@link Canvas} and forwards mouse, keyboard, IME, and drag-and-drop
 * events back to the host.
 *
 * <p>Follows the same overall design as {@code swing.BrowserPanel}: periodically polls shared memory for new frames and
 * triggers a redraw when one arrives; renegotiates dimensions and scale factor with the host on resize or monitor
 * changes; and translates mouse and keyboard events according to CEF conventions. Three SWT-specific characteristics
 * deserve special attention:
 *
 * <h2>1. Byte-oriented pixel layout rather than packed ints</h2>
 *
 * <p>SWT's {@link ImageData} accepts a {@code byte[]} whose channel layout is described by the three masks of a
 * {@link PaletteData}. Shared memory uses BGRA byte order, so <b>bytes are copied in bulk and channel masks tell SWT
 * where each color channel sits</b>. The public {@link ImageData} path also unpremultiplies RGB and stores straight
 * alpha separately; see {@link #PALETTE} for how the masks are derived.
 *
 * <p>This fallback path involves <b>two copies</b>: shared memory into {@code byte[]}, and {@code byte[]} into the
 * native bitmap, since SWT's public API has no zero-copy memory-backed image wrapper (unlike JavaFX's
 * {@code PixelBuffer}).
 *
 * <p><b>On macOS, however, a single {@link Image} can be reused in place.</b> See {@link CocoaSurface}: we allocate a
 * BGRA-backed native bitmap once, wrap an SWT {@link Image} around it, and copy frame bytes directly into it on each
 * frame, rebuilding only when dimensions change. That eliminates per-frame native bitmap allocation, {@code NSImage}
 * construction, and SWT's per-pixel {@code ImageData.blit} pass. On other platforms where {@link CocoaSurface} is
 * unavailable, we fall back to creating a new {@link Image} per frame and disposing the previous one.
 *
 * <h2>2. Strict UI-thread confinement</h2>
 *
 * <p>All UI operations must run on the Display thread across every platform, and <b>on macOS this requirement is
 * strictly enforced</b>: SWT/Cocoa requires UI work on thread 0 ({@code -XstartOnFirstThread}), throwing
 * {@code SWTException} immediately if another thread touches a widget. All host callbacks are therefore dispatched via
 * {@link Display#asyncExec}.
 *
 * <h2>3. Explicit native resource disposal</h2>
 *
 * <p>{@link Image} instances and custom cursors hold native OS handles that SWT does not garbage-collect. Everything
 * created by this widget is explicitly disposed on {@code SWT.Dispose}.
 *
 * <h2>Input Method (IME)</h2>
 *
 * <p>Uses SWT's {@link IME} and {@link Caret} to forward preedit composition, committed text, and candidate window
 * positioning, disposing IME resources when the widget is disposed.
 */
public final class BrowserCanvas extends Canvas {
    /** Returns the Browser bound to this canvas; the caller remains responsible for its lifecycle. */
    public Browser getBrowser() { return browser; }

    /**
     * Frame polling interval. Off-screen rendering defaults to 30 fps, so 16 ms keeps up comfortably with low CPU
     * overhead.
     *
     * <p>SWT has no Swing-style repeating {@code Timer}, so each tick reschedules itself via {@link Display#timerExec}.
     *
     * <p>When running at higher frame rates ({@code BrowserOptions.frameRate}), reduce this interval via
     * {@code -Dvlxwebview.swt.pollIntervalMillis=<ms>} to avoid dropping frames or to align benchmark polling cadence.
     */
    private static final int POLL_INTERVAL_MILLIS =
            Math.max(1, Integer.getInteger("vlxwebview.swt.pollIntervalMillis", 16));

    /** Resize debounce window in milliseconds, matching {@code swing.BrowserPanel}. */
    private static final int RESIZE_DEBOUNCE_MILLIS = 100;

    /**
     * Pixels scrolled per wheel line.
     *
     * <p>SWT reports scroll deltas in lines, whereas Chromium expects pixel deltas. By Chromium's convention, one wheel
     * notch equals 3 lines or 40 pixels, giving 40/3 pixels per line.
     */
    private static final double PIXELS_PER_LINE = 40.0 / 3.0;

    /**
     * Channel masks describing how SWT interprets bytes copied from shared memory.
     *
     * <p>Each pixel in shared memory is stored as four bytes: B, G, R, A. SWT reads 32-bit pixels in <b>big-endian</b>
     * byte order ({@code data[0]<<24 | data[1]<<16 | data[2]<<8 | data[3]}), producing {@code 0xBBGGRRAA}: red occupies
     * bits 8..15, green bits 16..23, and blue bits 24..31.
     *
     * <p>Using the common {@code (0xFF0000, 0xFF00, 0xFF)} masks instead would swap red and blue channels.
     */
    private static final PaletteData PALETTE =
            new PaletteData(0x0000FF00, 0x00FF0000, 0xFF000000);

    private final Browser browser;
    @FunctionalInterface
    interface ResizeRequest {
        java.util.concurrent.CompletableFuture<Void> send(int width, int height, double scale);
    }
    private final ResizeRequest resizeRequest;
    private long resizeRequestGeneration;
    private final DefaultCallbacks defaultCallbacks;
    private AutoCloseable closingRegistration;
    private final Consumer<BrowserEvent> browserListener = this::onBrowserEvent;
    private final IME inputMethod;
    private final Caret inputCaret;
    private DropTarget fileDropTarget;
    private String composingText = "";
    private List<Path> draggedFiles = List.of();
    private boolean dragEnabled = true;
    private boolean externalDragEnabled = true;
    private final DragAndDrop dragAndDrop = new DragAndDrop() {
        public void enable() { checkWidget(); dragEnabled = true; browser.setDragAndDropEnabled(true); }
        public void disable() { checkWidget(); dragEnabled = false; cancelDrag(); browser.setDragAndDropEnabled(false); }
        public boolean isEnabled() { checkWidget(); return dragEnabled; }
        public void enableExternalDrag() { checkWidget(); externalDragEnabled = true; }
        public void disableExternalDrag() { checkWidget(); externalDragEnabled = false; cancelDrag(); }
        public boolean isExternalDragEnabled() { checkWidget(); return externalDragEnabled; }
    };

    public DragAndDrop dragAndDrop() { checkWidget(); return dragAndDrop; }
    private final Display display;
    private final SwtCursors cursors;
    private final Runnable poll = this::tick;
    private final Runnable negotiate = this::negotiateNow;

    /** Currently displayed surface and its backing shared-memory frame buffer. */
    private Surface surface;

    /**
     * Next shared-memory surface awaiting its first rendered frame.
     *
     * <p>While pending, the previous surface continues to be drawn (scaled to fit) until the new buffer produces its
     * first frame, preventing blank flashes during shared-memory reallocation.
     */
    private Surface pending;

    /** Popup overlay surface (e.g. {@code <select>} dropdowns), rendered by CEF as a separate layer. */
    private Surface popup;
    private FrameBuffer popupRegion;
    private boolean popupHasFrame;
    private boolean popupWasVisible;

    /** Desired logical size and scale measured from the widget; triggers renegotiation when different from negotiated values. */
    private int desiredLogicalWidth;
    private int desiredLogicalHeight;
    private double desiredScale;
    private int negotiatedLogicalWidth;
    private int negotiatedLogicalHeight;
    private double negotiatedScale;

    /** Most recently pressed key translation. SWT emits a single key-press event carrying both key code and character. */
    private KeyTranslation lastPressed;

    private boolean running;
    private long framesDisplayed;
    private long resizeNegotiations;
    private long negotiationFailures;

    public BrowserCanvas(Composite parent, Browser browser) {
        this(parent, browser, browser::resize);
    }

    // Package-private constructor allowing regression tests to control async resize completion timing.
    BrowserCanvas(Composite parent, Browser browser, ResizeRequest resizeRequest) {
        // Background is explicitly drawn in paint() so transparent frames do not ghost over previous frames.
        // DOUBLE_BUFFERED composites off-screen to avoid tearing.
        super(parent, SWT.NO_BACKGROUND | SWT.DOUBLE_BUFFERED);
        this.browser = browser;
        this.resizeRequest = java.util.Objects.requireNonNull(resizeRequest);
        this.display = parent.getDisplay();
        this.cursors = new SwtCursors(display);
        this.inputCaret = new Caret(this, SWT.NONE);
        inputCaret.setBounds(0, 0, 1, 16);
        inputCaret.setVisible(false);
        this.inputMethod = new IME(this, SWT.NONE);
        inputMethod.addListener(SWT.ImeComposition, this::onInputMethod);
        setIME(inputMethod);

        FrameBuffer region = browser.frameBuffer();
        this.surface = new Surface(region);
        this.negotiatedLogicalWidth = region.logicalWidth();
        this.negotiatedLogicalHeight = region.logicalHeight();
        this.negotiatedScale = region.scaleFactor();
        this.desiredLogicalWidth = negotiatedLogicalWidth;
        this.desiredLogicalHeight = negotiatedLogicalHeight;
        this.desiredScale = negotiatedScale;

        addPaintListener(event -> paint(event.gc));
        addListener(SWT.Resize, event -> scheduleNegotiation());
        addListener(SWT.Dispose, event -> onDispose());
        installInputForwarding();
        installFileDropTarget();
        browser.addListener(browserListener);
        this.defaultCallbacks = new DefaultCallbacks(browser, display, this::getShell);
        defaultCallbacks.configureContextMenu(this, point -> toDisplay(
                fromRenderedLogicalX(point.x()), fromRenderedLogicalY(point.y())));
        closingRegistration = browser.onClosing(() -> onDisplayThread(this::dispose));
    }

    /** Starts polling and rendering frames. */
    public void start() {
        checkWidget();
        if (running) {
            return;
        }
        running = true;
        display.timerExec(POLL_INTERVAL_MILLIS, poll);
    }

    /** Stops frame polling and pending resize timers. Call before closing the Browser so timers do not read closed shared memory. */
    public void stop() {
        running = false;
        display.timerExec(-1, poll);      // Negative delay cancels any pending scheduled execution.
        display.timerExec(-1, negotiate);
    }

    /** Total number of frames displayed so far, useful for FPS measurement and stall detection. */
    public long framesDisplayed() {
        return framesDisplayed;
    }

    /** Total number of resize negotiations sent so far, useful for verifying debounce behavior. */
    public long resizeNegotiations() {
        return resizeNegotiations;
    }

    /** Total number of failed resize negotiations (retried automatically; exposed for diagnostics). */
    public long negotiationFailures() {
        return negotiationFailures;
    }

    /** Whether the currently rendered logical dimensions match the widget dimensions (otherwise the image is temporarily scaled). */
    public boolean sizeSettled() {
        Point size = getSize();
        return surface.region.logicalWidth() == size.x && surface.region.logicalHeight() == size.y;
    }

    /** Scale factor of the currently displayed frame (e.g. 1.0 on standard displays, 2.0 on Retina). */
    public double renderedScaleFactor() {
        return surface.region.scaleFactor();
    }

    /** Enables or revokes this widget's default file dialog handler; explicit async handlers still take precedence. */
    public void setFileDialogEnabled(boolean enabled) {
        defaultCallbacks.setFileDialogEnabled(enabled);
    }

    @Override
    public Point computeSize(int widthHint, int heightHint, boolean changed) {
        checkWidget();
        return new Point(widthHint == SWT.DEFAULT ? surface.region.logicalWidth() : widthHint,
                heightHint == SWT.DEFAULT ? surface.region.logicalHeight() : heightHint);
    }

    // ---------------------------------------------------------------- Painting

    /**
     * Paints the current frame. The backing image is in <b>physical pixels</b> (e.g. 1800x1280 on Retina), whereas the
     * widget bounds are in <b>logical points</b> (e.g. 900x640), so we draw into the logical widget bounds.
     *
     * <p>On HiDPI/Retina displays, the underlying graphics context already carries a 2x scale transform, so drawing an
     * 1800x1280 image into a 900x640 logical rectangle maps 1:1 to physical screen pixels with crisp text edges.
     */
    private void paint(GC gc) {
        Point size = getSize();
        if (size.x <= 0 || size.y <= 0) return;
        drawBackground(gc, 0, 0, size.x, size.y, 0, 0);
        if (!browser.isAlive() || surface.image == null) return;
        gc.setAntialias(SWT.ON);
        gc.setInterpolation(SWT.HIGH);
        gc.drawImage(surface.image, 0, 0, surface.region.width(), surface.region.height(),
                0, 0, size.x, size.y);
        paintPopup(gc);
    }

    /**
     * Composites the popup overlay above the main view.
     *
     * <p><b>Required for correctness:</b> Chromium renders widgets such as {@code <select>} dropdown menus into a
     * separate popup frame buffer absent from the main view buffer. Without compositing this layer on every repaint,
     * scrolling or repainting the main view would immediately overwrite the open dropdown.
     *
     * <p>Popup bounds are reported in logical pixels and only require proportional scaling while the main view is being
     * stretched during the resize debounce window.
     */
    private void paintPopup(GC gc) {
        PopupLayer layer = browser.popup();
        if (!layer.readyToPaint() || popup == null || popup.image == null || !popupHasFrame) {
            return;
        }
        Rectangle bounds = layer.bounds();
        int x = fromRenderedLogicalX(bounds.x);
        int y = fromRenderedLogicalY(bounds.y);
        int right = fromRenderedLogicalX(bounds.x + bounds.width);
        int bottom = fromRenderedLogicalY(bounds.y + bounds.height);
        gc.drawImage(popup.image, 0, 0, popup.region.width(), popup.region.height(),
                x, y, Math.max(1, right - x), Math.max(1, bottom - y));
    }

    // ---------------------------------------------------------------- Frame polling and surface switching

    private void tick() {
        if (!running || isDisposed() || !browser.isAlive()) {
            running = false;
            return;
        }
        try {
            // Moving a window across monitors with different DPI scales (e.g. Retina to standard) does not fire SWT.Resize, so check here.
            scheduleNegotiation();

            FrameBuffer current = browser.frameBuffer();
            if (current != surface.region && (pending == null || current != pending.region)) {
                if (pending != null) {
                    pending.dispose();
                }
                pending = new Surface(current);
            }

            if (pending != null) {
                // Keep drawing the old frame until the new buffer produces its first frame to avoid blank flashes.
                if (pending.poll()) {
                    surface.dispose();
                    surface = pending;
                    pending = null;
                    framesDisplayed++;
                    redraw();
                }
                return;
            }

            if (surface.poll()) {
                framesDisplayed++;
                redraw();
            }
            pollPopup();
        } finally {
            if (running && !isDisposed()) {
                display.timerExec(POLL_INTERVAL_MILLIS, poll);
            }
        }
    }

    /**
     * Polls the popup overlay buffer, recreating its surface when the buffer changes and redrawing on new frames.
     *
     * <p>Unlike the main view, popups do not retain the old image across buffer replacements: a new popup buffer
     * represents completely different popup content, so waiting a frame is preferable to flashing stale dropdown pixels.
     */
    private void pollPopup() {
        PopupLayer layer = browser.popup();
        FrameBuffer region = layer.frames();
        if (region != popupRegion) {
            popupRegion = region;
            popupHasFrame = false;
            if (popup != null) {
                popup.dispose();
            }
            popup = region == null ? null : new Surface(region);
        }
        if (popup != null && popup.poll()) {
            popupHasFrame = true;
            if (layer.visible()) {
                redraw();
            }
        }
        if (layer.visible() != popupWasVisible) {
            popupWasVisible = layer.visible();
            redraw();
        }
    }

    // ---------------------------------------------------------------- Size and scale negotiation

    /**
     * Detects the scale factor of the monitor currently hosting this widget (1.0 standard, 2.0 Retina).
     *
     * <p>Uses {@link org.eclipse.swt.widgets.Monitor#getZoom()}, which returns a percentage (e.g. 200 for 2x).
     * <b>Do not use {@code Display.getDPI()}</b>, which always returns 72 on macOS regardless of Retina scaling.
     * Querying the widget's current monitor ensures scale updates when the window moves to another display.
     */
    private double detectScaleFactor() {
        if (isDisposed()) {
            return negotiatedScale;
        }
        int zoom = getMonitor().getZoom();
        return zoom > 0 ? zoom / 100.0 : negotiatedScale;
    }

    /**
     * Measures current widget size and scale factor, resetting the debounce timer whenever either changes.
     *
     * <p>Called dozens of times per second during interactive window resizing, but only fires a host negotiation once
     * resizing pauses.
     */
    private void scheduleNegotiation() {
        if (isDisposed()) {
            return;
        }
        Point size = getSize();
        int width = Math.max(1, size.x);
        int height = Math.max(1, size.y);
        double scale = detectScaleFactor();
        if (width == desiredLogicalWidth && height == desiredLogicalHeight && scale == desiredScale) {
            return;
        }
        desiredLogicalWidth = width;
        desiredLogicalHeight = height;
        desiredScale = scale;
        // Rescheduling the same Runnable in SWT automatically cancels any prior pending execution, acting as debounce.
        display.timerExec(RESIZE_DEBOUNCE_MILLIS, negotiate);
    }

    /** Sends the debounced resize and scale negotiation request to the host. */
    private void negotiateNow() {
        if (isDisposed() || !browser.isAlive()) {
            return;
        }
        if (desiredLogicalWidth == negotiatedLogicalWidth
                && desiredLogicalHeight == negotiatedLogicalHeight
                && desiredScale == negotiatedScale) {
            return;
        }
        int width = desiredLogicalWidth;
        int height = desiredLogicalHeight;
        double scale = desiredScale;
        negotiatedLogicalWidth = width;
        negotiatedLogicalHeight = height;
        negotiatedScale = scale;
        resizeNegotiations++;
        long generation = ++resizeRequestGeneration;
        resizeRequest.send(width, height, scale).whenComplete((ignored, error) -> {
            if (error != null) {
                onDisplayThread(() -> onNegotiationFailed(generation, width, height, scale, error));
            }
        });
    }

    /**
     * Clears recorded negotiated dimensions and schedules a retry when negotiation fails.
     *
     * <p>Early negotiations can fail before the native browser object finishes initializing. Resetting the negotiated
     * dimensions ensures the debounce timer retries rather than leaving the view stuck at an outdated scale factor.
     */
    private void onNegotiationFailed(long generation, int width, int height, double scale, Throwable error) {
        if (isDisposed() || generation != resizeRequestGeneration) return;
        if (negotiatedLogicalWidth != width || negotiatedLogicalHeight != height
                || negotiatedScale != scale) {
            return;   // Superseded by a newer resize negotiation.
        }
        negotiationFailures++;
        negotiatedLogicalWidth = -1;
        negotiatedLogicalHeight = -1;
        if (!browser.isAlive()) {
            return;   // Host is closed; retrying is pointless.
        }
        System.err.println("[vlx-webview] Resize negotiation failed, retrying shortly: " + error);
        display.timerExec(RESIZE_DEBOUNCE_MILLIS, negotiate);
    }

    // ---------------------------------------------------------------- Input forwarding and coordinate mapping

    /**
     * Maps a widget X coordinate to CEF logical viewport coordinates.
     *
     * <p><b>CEF mouse coordinates use logical pixels (DIP), not physical pixels.</b> SWT widget coordinates are also in
     * logical points, so <b>under settled dimensions the mapping is 1:1 without multiplying by scale factor</b>.
     *
     * <p>Scaling is only needed during the 100 ms resize debounce window while the widget has resized but the host is
     * still rendering frames at the previous logical size.
     */
    private int toRenderedLogicalX(int componentX) {
        int componentWidth = getSize().x;
        int rendered = surface.region.logicalWidth();
        if (componentWidth <= 0 || componentWidth == rendered) {
            return componentX;
        }
        return (int) Math.round((double) componentX * rendered / componentWidth);
    }

    /** Maps a widget Y coordinate to CEF logical viewport coordinates; see {@link #toRenderedLogicalX}. */
    private int toRenderedLogicalY(int componentY) {
        int componentHeight = getSize().y;
        int rendered = surface.region.logicalHeight();
        if (componentHeight <= 0 || componentHeight == rendered) {
            return componentY;
        }
        return (int) Math.round((double) componentY * rendered / componentHeight);
    }

    /** Inverse of {@link #toRenderedLogicalX}: maps a rendered logical X coordinate back to widget coordinates. */
    private int fromRenderedLogicalX(int renderedX) {
        int componentWidth = getSize().x;
        int rendered = surface.region.logicalWidth();
        if (componentWidth <= 0 || rendered <= 0 || componentWidth == rendered) {
            return renderedX;
        }
        return (int) Math.round((double) renderedX * componentWidth / rendered);
    }

    /** Inverse of {@link #toRenderedLogicalY}: maps a rendered logical Y coordinate back to widget coordinates. */
    private int fromRenderedLogicalY(int renderedY) {
        int componentHeight = getSize().y;
        int rendered = surface.region.logicalHeight();
        if (componentHeight <= 0 || rendered <= 0 || componentHeight == rendered) {
            return renderedY;
        }
        return (int) Math.round((double) renderedY * componentHeight / rendered);
    }

    private void installInputForwarding() {
        addMouseMoveListener(new MouseMoveListener() {
            @Override
            public void mouseMove(MouseEvent e) {
                browser.sendMouseMove(toRenderedLogicalX(e.x), toRenderedLogicalY(e.y),
                        SwtKeys.modifiersOf(e.stateMask));
            }
        });
        addMouseListener(new MouseListener() {
            @Override
            public void mouseDown(MouseEvent e) {
                setFocus();
                int x = toRenderedLogicalX(e.x);
                int y = toRenderedLogicalY(e.y);
                // Send mouse move before press so Chromium updates hover target before the press lands.
                browser.sendMouseMove(x, y, SwtKeys.modifiersOf(e.stateMask));
                browser.sendMousePress(x, y, buttonOf(e), Math.max(1, e.count),
                        SwtKeys.modifiersAfterButtonChange(e.stateMask, e.button, true));
            }

            @Override
            public void mouseUp(MouseEvent e) {
                browser.sendMouseRelease(toRenderedLogicalX(e.x), toRenderedLogicalY(e.y),
                        buttonOf(e), Math.max(1, e.count),
                        SwtKeys.modifiersAfterButtonChange(e.stateMask, e.button, false));
            }

            @Override
            public void mouseDoubleClick(MouseEvent e) {
                // SWT already delivers two press/release pairs carrying e.count before mouseDoubleClick; nothing extra to send.
            }
        });
        addMouseWheelListener(new MouseWheelListener() {
            @Override
            public void mouseScrolled(MouseEvent e) {
                // SWT reports scroll lines with the same sign convention as Chromium (positive = scroll up); convert to pixels.
                int delta = (int) Math.round(e.count * PIXELS_PER_LINE);
                browser.sendMouseWheel(toRenderedLogicalX(e.x), toRenderedLogicalY(e.y),
                        0, delta, SwtKeys.modifiersOf(e.stateMask));
            }
        });

        addListener(SWT.MouseEnter, e -> browser.sendMouseEnter(
                toRenderedLogicalX(e.x), toRenderedLogicalY(e.y), SwtKeys.modifiersOf(e.stateMask)));
        addListener(SWT.MouseExit, e -> browser.sendMouseLeave(
                toRenderedLogicalX(e.x), toRenderedLogicalY(e.y), SwtKeys.modifiersOf(e.stateMask)));
        addListener(SWT.MouseHorizontalWheel, e -> browser.sendMouseWheel(
                toRenderedLogicalX(e.x), toRenderedLogicalY(e.y),
                (int) Math.round(e.count * PIXELS_PER_LINE), 0, SwtKeys.modifiersOf(e.stateMask)));

        installFocusForwarding();
        installKeyForwarding();
    }

    /**
     * Forwards focus changes to CEF. <b>Required for keyboard input to work:</b> off-screen rendering has no native
     * window focus of its own, so CEF silently drops key events unless explicitly told it has focus.
     */
    private void installFocusForwarding() {
        addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent event) {
                browser.setFocus(true);
            }

            @Override
            public void focusLost(FocusEvent event) {
                finishInput();
            }
        });
    }

    /**
     * Forwards keyboard events to CEF as {@code RAW_KEY_DOWN}, {@code CHAR} (when printable), and {@code KEY_UP}.
     *
     * <p><b>Unlike Swing, which emits three separate key events, SWT emits only two</b> (press and release) and packs
     * the typed character into {@code KeyEvent.character} on key press. We therefore synthesize the {@code CHAR} event
     * immediately after {@code RAW_KEY_DOWN} whenever a printable character was produced.
     *
     * <p>Disables SWT's default {@link SWT#Traverse} handling ({@code event.doit = false}) so Tab keys are forwarded to
     * the web page for in-page focus navigation rather than consumed by SWT widget traversal.
     */
    private void installKeyForwarding() {
        addListener(SWT.Traverse, event -> event.doit = false);
        addKeyListener(new KeyListener() {
            @Override
            public void keyPressed(KeyEvent e) {
                KeyTranslation key = translate(e);
                lastPressed = key;
                int modifiers = SwtKeys.modifiersOf(e.stateMask);
                browser.sendKey(KeyEventKind.RAW_KEY_DOWN, key.windowsKeyCode(), key.nativeKeyCode(),
                        modifiers, key.character(), key.unmodifiedCharacter());
                sendCharIfPrintable(e, modifiers);
            }

            @Override
            public void keyReleased(KeyEvent e) {
                KeyTranslation key = translate(e);
                browser.sendKey(KeyEventKind.KEY_UP, key.windowsKeyCode(), key.nativeKeyCode(),
                        SwtKeys.modifiersOf(e.stateMask), key.character(), key.unmodifiedCharacter());
            }
        });
    }

    /**
     * Emits a {@code CHAR} event after key press if a printable character was typed.
     *
     * <p>Skipped when:
     * <ul>
     *   <li><b>{@code character == 0}</b>: non-character function/navigation/modifier keys.</li>
     *   <li><b>Command or Ctrl is held</b>: shortcuts trigger commands via {@code RAW_KEY_DOWN}; emitting a {@code CHAR}
     *       event would also insert literal text (e.g. typing 'c' on Cmd+C).</li>
     * </ul>
     */
    private void sendCharIfPrintable(KeyEvent e, int modifiers) {
        char character = e.character;
        if (!composingText.isEmpty() || character == 0) {
            return;
        }
        if ((e.stateMask & (SWT.COMMAND | SWT.CTRL)) != 0) {
            return;
        }
        // SWT reports CR (\r) for Return, matching Chromium's expectation; normalize numpad Enter (\n) to \r.
        if (character == '\n') {
            character = '\r';
        }
        // Per CEF convention, windowsKeyCode carries the character code itself on CHAR events.
        int nativeKeyCode = lastPressed != null ? lastPressed.nativeKeyCode() : NativeKeyCodes.UNKNOWN;
        browser.sendKey(KeyEventKind.CHAR, character, nativeKeyCode, modifiers, character, character);
    }

    private static KeyTranslation translate(KeyEvent e) {
        char character = e.character == 0 ? SwtKeys.CHAR_UNDEFINED : e.character;
        return KeyTranslation.ofKeyCode(SwtKeys.toSwingKeyCode(e.keyCode), character);
    }

    private static MouseButton buttonOf(MouseEvent e) {
        return switch (e.button) {
            case 2 -> MouseButton.MIDDLE;
            case 3 -> MouseButton.RIGHT;
            default -> MouseButton.LEFT;
        };
    }

    // ---------------------------------------------------------------- Input method and native file drop

    private void onInputMethod(Event event) {
        if (event.detail == SWT.COMPOSITION_SELECTION) {
            event.start = 0;
            event.end = composingText.length();
            event.text = composingText;
            return;
        }
        if (event.detail == SWT.COMPOSITION_OFFSET) {
            event.index = -1;
            event.count = 0;
            return;
        }
        if (event.detail != SWT.COMPOSITION_CHANGED) {
            return;
        }
        String text = event.text == null ? "" : event.text;
        int committed = Math.max(0, Math.min(inputMethod.getCommitCount(), text.length()));
        if (committed > 0) {
            browser.imeCommitText(text.substring(0, committed), TextRange.NONE, 0);
        }
        composingText = text.substring(committed);
        if (composingText.isEmpty()) {
            if (committed == 0) {
                browser.imeCancelComposition();
            }
        } else {
            List<CompositionUnderline> underlines = new ArrayList<>();
            int[] ranges = inputMethod.getRanges();
            TextStyle[] styles = inputMethod.getStyles();
            int base = Math.max(0, inputMethod.getCompositionOffset()) + committed;
            for (int index = 0; index + 1 < ranges.length; index += 2) {
                int from = Math.max(0, ranges[index] - base);
                int to = Math.min(composingText.length(), ranges[index + 1] + 1 - base);
                if (to <= from) {
                    continue;
                }
                TextStyle style = index / 2 < styles.length ? styles[index / 2] : null;
                boolean thick = style != null && (style.underlineStyle == SWT.UNDERLINE_DOUBLE
                        || style.underlineStyle == SWT.UNDERLINE_ERROR);
                underlines.add(new CompositionUnderline(from, to,
                        style == null ? 0 : argb(style.foreground),
                        style == null ? 0 : argb(style.background), thick,
                        CompositionUnderline.UnderlineStyle.SOLID));
            }
            if (underlines.isEmpty()) {
                underlines.add(CompositionUnderline.plain(0, composingText.length(), false));
            }
            int caret = inputMethod.getCaretOffset() - base;
            caret = Math.max(0, Math.min(caret, composingText.length()));
            browser.imeSetComposition(composingText, underlines, TextRange.NONE,
                    new TextRange(caret, caret));
        }
        // Already handled through IME; prevent SWT from synthesizing duplicate key events for the same text.
        event.doit = false;
    }

    private static int argb(Color color) {
        if (color == null || color.isDisposed()) {
            return 0;
        }
        return 0xff000000 | color.getRed() << 16 | color.getGreen() << 8 | color.getBlue();
    }

    private void updateInputCaret(CompositionRange range) {
        Rectangle caret = range.caretBounds();
        if (caret != null && !inputCaret.isDisposed()) {
            int x = fromRenderedLogicalX(caret.x);
            int y = fromRenderedLogicalY(caret.y);
            inputCaret.setBounds(x, y,
                    Math.max(1, fromRenderedLogicalX(caret.x + caret.width) - x),
                    Math.max(1, fromRenderedLogicalY(caret.y + caret.height) - y));
        }
    }

    private void finishInput() {
        if (!composingText.isEmpty() && browser.isAlive()) {
            browser.imeFinishComposing(false);
        }
        composingText = "";
        lastPressed = null;
        if (browser.isAlive()) {
            browser.setFocus(false);
        }
    }

    private void cancelDrag() {
        if (!draggedFiles.isEmpty() && browser.isAlive()) {
            browser.dragLeave();
        }
        draggedFiles = List.of();
    }

    private void installFileDropTarget() {
        fileDropTarget = new DropTarget(this, DND.DROP_COPY);
        fileDropTarget.setTransfer(new Transfer[] {FileTransfer.getInstance()});
        fileDropTarget.addDropListener(new DropTargetAdapter() {
            @Override
            public void dragEnter(DropTargetEvent event) {
                if (acceptsFileDrop(event)) {
                    enterFiles(event);
                }
            }

            @Override
            public void dragOver(DropTargetEvent event) {
                if (!acceptsFileDrop(event)) {
                    return;
                }
                enterFiles(event);
                if (!draggedFiles.isEmpty()) {
                    Point point = toControl(event.x, event.y);
                    browser.dragOver(toRenderedLogicalX(point.x), toRenderedLogicalY(point.y),
                            0, DragOperations.COPY);
                }
            }

            @Override
            public void dragOperationChanged(DropTargetEvent event) {
                dragOver(event);
            }

            @Override
            public void dragLeave(DropTargetEvent event) {
                cancelDrag();
            }

            @Override
            public void drop(DropTargetEvent event) {
                if (!acceptsFileDrop(event)) {
                    return;
                }
                enterFiles(event);
                if (draggedFiles.isEmpty()) {
                    event.detail = DND.DROP_NONE;
                    return;
                }
                Point point = toControl(event.x, event.y);
                browser.dragDrop(toRenderedLogicalX(point.x), toRenderedLogicalY(point.y), 0);
                draggedFiles = List.of();
                event.detail = DND.DROP_COPY;
            }

            private boolean acceptsFileDrop(DropTargetEvent event) {
                if (isDisposed() || !isEnabled() || !dragEnabled || !externalDragEnabled || !browser.isAlive()
                        || (event.operations & DND.DROP_COPY) == 0
                        || event.currentDataType == null
                        || !FileTransfer.getInstance().isSupportedType(event.currentDataType)) {
                    cancelDrag();
                    event.detail = DND.DROP_NONE;
                    return false;
                }
                event.detail = DND.DROP_COPY;
                return true;
            }

            private void enterFiles(DropTargetEvent event) {
                Object data = event.data;
                if (data == null && event.currentDataType != null) {
                    data = FileTransfer.getInstance().nativeToJava(event.currentDataType);
                }
                if (!(data instanceof String[] names) || names.length == 0) {
                    return;
                }
                List<Path> files = new ArrayList<>();
                try {
                    for (String name : names) {
                        if (name == null || name.isEmpty()) {
                            cancelDrag();
                            event.detail = DND.DROP_NONE;
                            return;
                        }
                        files.add(Path.of(name));
                    }
                } catch (InvalidPathException error) {
                    cancelDrag();
                    event.detail = DND.DROP_NONE;
                    return;
                }
                if (!files.equals(draggedFiles)) {
                    cancelDrag();
                    draggedFiles = List.copyOf(files);
                    Point point = toControl(event.x, event.y);
                    browser.dragEnter(draggedFiles, toRenderedLogicalX(point.x),
                            toRenderedLogicalY(point.y), 0, DragOperations.COPY);
                }
            }
        });
    }

    // ---------------------------------------------------------------- Host events

    /**
     * Handles events reported by the host that require UI updates.
     *
     * <p>Invoked on the Browser's event thread rather than the SWT Display thread, so every widget operation is
     * marshaled via {@link #onDisplayThread} (mandatory on macOS, where off-thread widget access throws immediately).
     */
    private void onBrowserEvent(BrowserEvent event) {
        if (event instanceof BrowserEvent.ImeCompositionRangeChanged changed) {
            onDisplayThread(() -> updateInputCaret(changed.range()));
            return;
        }
        if (event instanceof BrowserEvent.CursorChanged changed) {
            onDisplayThread(() -> setCursor(cursors.of(changed.cursor())));
        } else if (event instanceof BrowserEvent.PopupVisibilityChanged
                || event instanceof BrowserEvent.PopupBoundsChanged) {
            // Redraw immediately when a popup appears or moves rather than waiting for the next polling tick.
            onDisplayThread(this::redraw);
        }
    }

    /** Marshals an action onto the SWT Display thread, ignoring it if the display or widget is already disposed. */
    private void onDisplayThread(Runnable action) {
        if (display.isDisposed()) {
            return;
        }
        display.asyncExec(() -> {
            if (!isDisposed()) {
                action.run();
            }
        });
    }

    // ---------------------------------------------------------------- Disposal

    /** Completes once default callbacks have finished registering with the host; do not block on the Display thread. */
    public java.util.concurrent.CompletableFuture<Void> defaultHandlersReady() {
        return defaultCallbacks.ready();
    }

    private void onDispose() {
        resizeRequestGeneration++;
        defaultCallbacks.close();
        stop();
        browser.removeListener(browserListener);
        finishInput();
        cancelDrag();
        if (fileDropTarget != null && !fileDropTarget.isDisposed()) {
            fileDropTarget.dispose();
        }
        if (!inputMethod.isDisposed()) {
            inputMethod.dispose();
        }
        if (!inputCaret.isDisposed()) {
            inputCaret.dispose();
        }
        surface.dispose();
        if (pending != null) {
            pending.dispose();
        }
        if (popup != null) {
            popup.dispose();
        }
        cursors.dispose();
        AutoCloseable registration = closingRegistration;
        closingRegistration = null;
        if (registration != null) {
            try {
                registration.close();
            } catch (Exception error) {
                throw new IllegalStateException("Failed to unregister Browser close listener", error);
            }
        }
    }

    // ---------------------------------------------------------------- Frame surface

    /**
     * Pairs a shared-memory {@link FrameBuffer} with its corresponding SWT {@link Image}.
     *
     * <p>Selects one of two rendering strategies at construction time:
     *
     * <ul>
     *   <li><b>Reusable</b> ({@link CocoaSurface}, macOS only): reuses a single {@link Image} and copies frame pixels
     *       directly into its backing native bitmap each frame.</li>
     *   <li><b>Per-frame</b> (cross-platform fallback): reuses one {@link ImageData} buffer in place and constructs a
     *       new {@link Image} on each frame while disposing the previous {@link Image} immediately so native handles
     *       are never leaked.</li>
     * </ul>
     *
     * <p>Both paths expose a physical-pixel-sized {@link Image} identically to callers.
     */
    private final class Surface {

        private final FrameBuffer region;

        /** Reusable macOS surface, or {@code null} when falling back to per-frame Image creation. */
        private final CocoaSurface reusable;

        /** Staging buffer for the reusable path (one {@code 0xAARRGGBB} pixel per element). */
        private int[] pixels;

        /** Staging ImageData and byte buffer for the per-frame fallback path. */
        private ImageData data;
        private byte[] bytes;

        private Image image;

        Surface(FrameBuffer region) {
            this.region = region;
            this.reusable = CocoaSurface.create(display, region.width(), region.height());
            if (reusable != null) {
                this.pixels = new int[region.width() * region.height()];
                this.bytes = null;
                this.data = null;
                // Leave image null until the first frame arrives so uninitialized bitmap memory is never painted.
            } else {
                this.pixels = null;
                this.bytes = new byte[region.width() * region.height() * 4];
                // The 5th argument (scanlinePad = 4) specifies row byte alignment; since width * 4 is already a
                // multiple of 4, rows are tightly packed and match the shared-memory stride byte-for-byte.
                this.data = new ImageData(region.width(), region.height(), 32, PALETTE, 4, bytes);
            }
        }

        /** Polls for a new frame, updating the backing image and returning {@code true} if one arrived. Must run on the Display thread. */
        boolean poll() {
            if (reusable != null) {
                if (!region.poll(pixels)) {
                    return false;
                }
                reusable.write(pixels);
                image = reusable.image();
                return true;
            }
            if (!region.poll(bytes)) {
                return false;
            }
            // ImageData expects straight (unpremultiplied) RGB and separate alpha; the next poll overwrites bytes completely.
            FramePixels.restoreStraightAlpha(data, bytes);
            Image next = new Image(display, data);
            if (image != null) {
                image.dispose();
            }
            image = next;
            return true;
        }

        void dispose() {
            if (reusable != null) {
                reusable.dispose();
            } else if (image != null && !image.isDisposed()) {
                image.dispose();
            }
            image = null;
            pixels = null;
            data = null;
            bytes = null;
        }
    }
}
