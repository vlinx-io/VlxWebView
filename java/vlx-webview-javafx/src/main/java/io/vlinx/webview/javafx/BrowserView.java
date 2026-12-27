package io.vlinx.webview.javafx;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.DragOperations;
import io.vlinx.webview.ime.CompositionRange;
import io.vlinx.webview.ime.CompositionUnderline;
import io.vlinx.webview.ime.TextRange;
import io.vlinx.webview.FrameBuffer;
import io.vlinx.webview.KeyEventKind;
import io.vlinx.webview.KeyTranslation;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.NativeKeyCodes;
import io.vlinx.webview.PopupLayer;

import javafx.animation.AnimationTimer;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.image.ImageView;
import javafx.scene.image.PixelBuffer;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.InputMethodEvent;
import javafx.scene.input.InputMethodHighlight;
import javafx.scene.input.InputMethodRequests;
import javafx.scene.input.TransferMode;
import javafx.geometry.Point2D;
import java.util.function.Consumer;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.StackPane;
import javafx.stage.Window;
import javafx.util.Duration;

import java.awt.Rectangle;
import java.io.File;
import java.nio.IntBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Displays a {@link Browser}'s rendered frames inside a JavaFX scene and forwards mouse, keyboard,
 * touch, input method, and drag-and-drop events back to the host.
 *
 * <p>Follows the same architecture as {@code swing.BrowserPanel}: periodically polls shared memory
 * for new frames, renegotiates viewport dimensions and display scale with the host when changed,
 * and translates input events to CEF conventions, implemented atop JavaFX primitives.
 *
 * <h2>Zero-Copy Rendering</h2>
 *
 * <p>In Swing, every frame copies the shared-memory pixel matrix into a {@code BufferedImage} array.
 * JavaFX avoids that copy: {@link PixelBuffer} wraps an existing direct buffer directly as image
 * backing storage, so handing {@link FrameBuffer#directPixels()} to {@code PixelBuffer} uploads
 * pixels from the host's shared memory straight to GPU textures with <b>zero intermediate copies</b>.
 *
 * <p>The trade-off is that mid-frame tearing cannot be detected; see {@link FrameBuffer#directPixels()}.
 * When tearing detection is required, pass {@code zeroCopy = false} to the constructor to fall back
 * to per-frame copying with sequence-number tear checks.
 *
 * <h2>Three Coordinate &amp; Size Spaces</h2>
 *
 * Mixing these three spaces causes blurry rendering or offset clicks:
 *
 * <ul>
 *   <li><b>Component size</b>: {@code getWidth()} and {@code getHeight()}, in logical pixels (DIPs) as seen on screen.</li>
 *   <li><b>Rendered logical size</b>: {@code FrameBuffer.logicalWidth()}, the logical viewport size currently rendered by the host.</li>
 *   <li><b>Physical pixel size</b>: {@code FrameBuffer.width()}, the actual pixel dimensions of the shared-memory buffer.</li>
 * </ul>
 *
 * <p>{@link ImageView} is sized in component logical pixels ({@code fitWidth}/{@code fitHeight}) while
 * the backing image holds physical pixels, giving a 1:1 physical pixel mapping on HiDPI/Retina displays.
 * Mouse coordinates are sent in logical pixels -- <b>never multiply them by the scale factor</b>.
 *
 * <h2>Input Method Support</h2>
 *
 * <p>Commits composed text, updates pre-edit underlines via JavaFX input method events, and positions
 * the OS candidate window using component screen coordinates.
 */
public final class BrowserView extends StackPane implements AutoCloseable {

    /**
     * Resize debounce interval in milliseconds, matching the Swing implementation.
     *
     * <p>Dragging a window border fires dozens of resize events per second; rebuilding shared memory
     * and relayouting in CEF on every intermediate step would be prohibitively expensive. We wait
     * until resizing pauses for 100 ms before negotiating with the host, stretching the previous
     * frame in the meantime.
     */
    private static final int RESIZE_DEBOUNCE_MILLIS = 100;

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
    private volatile boolean closed;
    private volatile boolean listening;
    private boolean running;
    private boolean composing;
    private volatile CompositionRange compositionRange;
    private List<Path> draggedFiles = List.of();
    private boolean dragEnabled = true;
    private boolean externalDragEnabled = true;
    private final DragAndDrop dragAndDrop = new DragAndDrop() {
        public void enable() { dragEnabled = true; browser.setDragAndDropEnabled(true); }
        public void disable() { dragEnabled = false; cancelDrag(); browser.setDragAndDropEnabled(false); }
        public boolean isEnabled() { return dragEnabled; }
        public void enableExternalDrag() { externalDragEnabled = true; }
        public void disableExternalDrag() { externalDragEnabled = false; cancelDrag(); }
        public boolean isExternalDragEnabled() { return externalDragEnabled; }
    };
    private final java.util.Map<Integer, io.vlinx.webview.ui.TouchPoint> activeTouches = new java.util.LinkedHashMap<>();
    private final ImageView mainView = new ImageView();
    private final ImageView popupView = new ImageView();
    private final PauseTransition resizeDebounce =
            new PauseTransition(Duration.millis(RESIZE_DEBOUNCE_MILLIS));
    private final AnimationTimer timer;
    private final boolean zeroCopy;

    /** Currently displayed surface and its backing shared-memory region. */
    private Surface surface;

    /**
     * Newly negotiated surface awaiting its first rendered frame.
     *
     * <p>While pending, the previous surface continues to be displayed (stretched to fit) until the
     * new shared-memory region produces its first frame, preventing blank flashes during resize.
     */
    private Surface pending;

    /** Popup overlay surface. CEF renders popups (such as {@code <select>} menus) into a separate frame buffer. */
    private Surface popup;
    private FrameBuffer popupRegion;
    private boolean popupHasFrame;
    private boolean popupWasVisible;

    /** Latest logical dimensions and scale measured from the scene; triggers renegotiation when different from negotiated values. */
    private int desiredLogicalWidth;
    private int desiredLogicalHeight;
    private double desiredScale;
    private int negotiatedLogicalWidth;
    private int negotiatedLogicalHeight;
    private double negotiatedScale;

    private long framesDisplayed;
    private long resizeNegotiations;
    private long negotiationFailures;

    /** Creates and starts a zero-copy {@code BrowserView} for the given browser. */
    public static BrowserView newInstance(Browser browser) {
        BrowserView view = new BrowserView(java.util.Objects.requireNonNull(browser));
        view.start();
        VIEWS.put(browser, new java.lang.ref.WeakReference<>(view));
        return view;
    }

    /** Most recently created view per browser, held weakly so unused views and browsers remain eligible for GC. */
    private static final java.util.Map<Browser, java.lang.ref.WeakReference<BrowserView>> VIEWS =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /**
     * Returns the most recently created live {@code BrowserView} for the given browser, if any.
     * Used by the default popup handler to resolve the opener view's screen coordinates.
     */
    public static java.util.Optional<BrowserView> of(Browser browser) {
        java.lang.ref.WeakReference<BrowserView> ref = VIEWS.get(browser);
        return java.util.Optional.ofNullable(ref == null ? null : ref.get());
    }

    public DragAndDrop dragAndDrop() { return dragAndDrop; }

    public BrowserView(Browser browser) {
        this(browser, true);
    }

    /**
     * @param zeroCopy {@code true} to back the JavaFX image directly with shared memory (zero copies);
     *                 {@code false} to copy pixels per frame, which is slightly slower but detects torn frames
     */
    public BrowserView(Browser browser, boolean zeroCopy) {
        this(browser, zeroCopy, browser::resize);
    }

    // Package-private constructor allowing same-package regression tests to control async resize completion timing.
    BrowserView(Browser browser, boolean zeroCopy, ResizeRequest resizeRequest) {
        this.browser = browser;
        this.resizeRequest = java.util.Objects.requireNonNull(resizeRequest);
        this.defaultCallbacks = new DefaultCallbacks(browser, () -> getScene() == null ? null : getScene().getWindow());
        this.zeroCopy = zeroCopy;

        FrameBuffer region = browser.frameBuffer();
        this.surface = Surface.of(region, zeroCopy);
        this.negotiatedLogicalWidth = region.logicalWidth();
        this.negotiatedLogicalHeight = region.logicalHeight();
        this.negotiatedScale = region.scaleFactor();
        this.desiredLogicalWidth = negotiatedLogicalWidth;
        this.desiredLogicalHeight = negotiatedLogicalHeight;
        this.desiredScale = negotiatedScale;

        mainView.setImage(surface.image());
        mainView.setSmooth(true);
        mainView.setManaged(false);
        popupView.setSmooth(true);
        popupView.setManaged(false);
        popupView.setVisible(false);
        // Place popupView after mainView so popup overlays render on top in JavaFX child order.
        getChildren().addAll(mainView, popupView);

        setPrefSize(region.logicalWidth(), region.logicalHeight());
        // Region has a transparent background by default; pick on bounds so transparent areas still receive mouse events.
        setPickOnBounds(true);
        setFocusTraversable(true);
        installTouchForwarding();

        resizeDebounce.setOnFinished(event -> negotiateNow());
        installInputForwarding();
        installInputMethodForwarding();
        installFileDropTarget();
        defaultCallbacks.configureContextMenu(point -> localToScreen(
                fromRenderedLogicalX(point.x()), fromRenderedLogicalY(point.y())));
        attachBrowserListener();


        this.timer = new AnimationTimer() {
            @Override
            public void handle(long now) {
                tick();
            }
        };
        sceneProperty().addListener((observable, previous, current) -> {
            if (current == null) {
                timer.stop();
                resizeDebounce.stop();
                finishInput();
                cancelDrag();
                detachBrowserListener();
            } else if (!closed) {
                attachBrowserListener();
                if (running) {
                    timer.start();
                }
            }
        });
        closingRegistration = browser.onClosing(() -> Platform.runLater(this::close));
    }

    /** Starts frame polling and display updates. */
    public void start() {
        if (closed) {
            throw new IllegalStateException("BrowserView is already closed");
        }
        running = true;
        attachBrowserListener();
        timer.start();
    }

    /** Stops frame polling. Must be called before closing the browser so the timer stops reading closed shared memory. */
    public void stop() {
        running = false;
        timer.stop();
        resizeDebounce.stop();
    }

    /** Completes once default JS dialog, download, context menu, and file chooser handlers finish host registration; do not block on the UI thread. */
    public java.util.concurrent.CompletableFuture<Void> defaultHandlersReady() {
        return defaultCallbacks.ready();
    }

    private void attachBrowserListener() {
        if (!closed && !listening) {
            browser.addListener(browserListener);
            listening = true;
            defaultCallbacks.attach();
        }
    }

    private void detachBrowserListener() {
        resizeRequestGeneration++;
        // Results from prior resize requests no longer belong to the current Scene; renegotiate actual dimensions on re-attach.
        desiredLogicalWidth = desiredLogicalHeight = -1;
        negotiatedLogicalWidth = negotiatedLogicalHeight = -1;
        defaultCallbacks.close();
        listening = false;
        browser.removeListener(browserListener);
    }

    private void onFxThread(Runnable action) {
        Platform.runLater(() -> {
            if (!closed && listening) {
                action.run();
            }
        });
    }

    /** Releases component resources on the JavaFX application thread; closing the underlying {@link Browser} remains the caller's responsibility. */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        stop();
        finishInput();
        cancelDrag();
        closed = true;
        detachBrowserListener();
        setInputMethodRequests(null);
        mainView.setImage(null);
        popupView.setImage(null);
        pending = null;
        popup = null;
        compositionRange = null;
        AutoCloseable registration = closingRegistration;
        closingRegistration = null;
        if (registration != null) {
            try {
                registration.close();
            } catch (Exception error) {
                throw new IllegalStateException("Failed to unregister Browser closing listener", error);
            }
        }
    }

    private void finishInput() {
        cancelTouches();
        if (composing && browser.isAlive()) {
            browser.imeFinishComposing(false);
        }
        composing = false;
        lastPressed = null;
        if (browser.isAlive()) {
            browser.setFocus(false);
        }
    }

    private void installTouchForwarding() {
        setOnTouchPressed(this::forwardTouch);
        setOnTouchMoved(this::forwardTouch);
        setOnTouchReleased(this::forwardTouch);
    }

    private void forwardTouch(javafx.scene.input.TouchEvent event) {
        if (closed || !listening || !browser.isAlive()) return;
        javafx.scene.input.TouchPoint changed = event.getTouchPoint();
        io.vlinx.webview.ui.TouchPoint.State state = switch (changed.getState()) {
            case PRESSED -> io.vlinx.webview.ui.TouchPoint.State.PRESSED;
            case MOVED -> io.vlinx.webview.ui.TouchPoint.State.MOVED;
            case RELEASED -> io.vlinx.webview.ui.TouchPoint.State.RELEASED;
            case STATIONARY -> null;
        };
        if (state == null) return;
        if (state == io.vlinx.webview.ui.TouchPoint.State.PRESSED) requestFocus();
        var point = io.vlinx.webview.ui.TouchPoint.newBuilder(changed.getId(),
                io.vlinx.webview.ui.Point.of((int) changed.getScreenX(), (int) changed.getScreenY()), state)
                .positionInWidget(io.vlinx.webview.ui.Point.of(toRenderedLogicalX(changed.getX()), toRenderedLogicalY(changed.getY())))
                .positionInScreen(io.vlinx.webview.ui.Point.of((int) changed.getScreenX(), (int) changed.getScreenY())).build();
        if (state == io.vlinx.webview.ui.TouchPoint.State.RELEASED) activeTouches.remove(changed.getId());
        else activeTouches.put(changed.getId(), point);
        var touches = List.copyOf(activeTouches.values());
        var changedPoints = List.of(point);
        var modifiers = new io.vlinx.webview.ui.KeyModifiers(event.isAltDown(), false,
                event.isShiftDown(), event.isControlDown(), event.isMetaDown());
        io.vlinx.webview.ui.event.TouchEvent forwarded = switch (state) {
            case PRESSED -> io.vlinx.webview.ui.event.TouchStarted.newBuilder(touches)
                    .changedTouches(changedPoints).keyModifiers(modifiers).build();
            case MOVED -> io.vlinx.webview.ui.event.TouchMoved.newBuilder(touches)
                    .changedTouches(changedPoints).keyModifiers(modifiers).build();
            case RELEASED -> io.vlinx.webview.ui.event.TouchEnded.newBuilder(touches)
                    .changedTouches(changedPoints).keyModifiers(modifiers).build();
            case CANCELLED -> throw new IllegalStateException("JavaFX does not produce CANCELLED touch point state");
        };
        browser.dispatch(forwarded);
        event.consume();
    }

    private void cancelTouches() {
        if (!activeTouches.isEmpty() && browser.isAlive()) {
            var canceled = activeTouches.values().stream().map(point ->
                    io.vlinx.webview.ui.TouchPoint.newBuilder(point.id(), point.positionInScreen(),
                            io.vlinx.webview.ui.TouchPoint.State.CANCELLED)
                            .positionInWidget(point.positionInWidget())
                            .positionInScreen(point.positionInScreen()).build()).toList();
            browser.dispatch(io.vlinx.webview.ui.event.TouchCanceled.newBuilder(List.of())
                    .changedTouches(canceled).build());
        }
        activeTouches.clear();
    }

    private void cancelDrag() {
        if (!draggedFiles.isEmpty() && browser.isAlive()) {
            browser.dragLeave();
        }
        draggedFiles = List.of();
    }

    /** Returns the {@link Browser} bound to this view; the caller remains responsible for its lifecycle. */
    public Browser getBrowser() { return browser; }

    /** Returns the total number of frames displayed so far, useful for FPS measurement and stall checks. */
    public long framesDisplayed() {
        return framesDisplayed;
    }

    /** Returns the total number of resize negotiations sent to the host, useful for verifying resize debounce. */
    public long resizeNegotiations() {
        return resizeNegotiations;
    }

    /** Returns the number of failed resize negotiations. Failures retry automatically; exposed for diagnostics. */
    public long negotiationFailures() {
        return negotiationFailures;
    }

    /** Returns whether zero-copy rendering is active ({@code false} if disabled or if {@link PixelBuffer} fell back to copying). */
    public boolean zeroCopy() {
        return surface.direct();
    }

    /** Returns whether the rendered logical dimensions match the component's current width and height (false while stretched during resize). */
    public boolean sizeSettled() {
        return surface.region().logicalWidth() == (int) getWidth()
                && surface.region().logicalHeight() == (int) getHeight();
    }

    /** Returns the scale factor of the currently displayed frame ({@code 1.0} for standard DPI, {@code 2.0} for Retina/HiDPI). */
    public double renderedScaleFactor() {
        return surface.region().scaleFactor();
    }

    /**
     * Captures a physical-pixel copy of the current frame for visual inspection or headless verification.
     *
     * <p>Reads directly from shared memory rather than reading back from {@link WritableImage},
     * since in zero-copy mode the image is already a view over that shared memory.
     */
    public WritableImage snapshot() {
        FrameBuffer region = surface.region();
        int width = region.width();
        int height = region.height();
        int[] pixels = new int[width * height];
        region.directPixels().get(0, pixels, 0, pixels.length);
        WritableImage copy = new WritableImage(width, height);
        copy.getPixelWriter().setPixels(0, 0, width, height,
                PixelFormat.getIntArgbPreInstance(), pixels, 0, width);
        return copy;
    }

    /** Enables or revokes default file chooser presentation for this view; explicit async handlers still take precedence. */
    public void setFileDialogEnabled(boolean enabled) {
        defaultCallbacks.setFileDialogEnabled(enabled);
    }

    // ---------------------------------------------------------------- Layout

    /**
     * Fills the component with the main view and positions the popup overlay at its page coordinates.
     *
     * <p>{@link ImageView}'s {@code fitWidth}/{@code fitHeight} are in logical pixels while the backing
     * image is in physical pixels; on a 2x Retina display JavaFX scales the image by 0.5 in logical
     * space, landing each physical pixel cleanly on one physical screen pixel with crisp text edges.
     */
    @Override
    protected void layoutChildren() {
        super.layoutChildren();
        mainView.setFitWidth(getWidth());
        mainView.setFitHeight(getHeight());
        mainView.relocate(0, 0);
        layoutPopup();
    }

    /**
     * Positions the popup overlay at its bounds within the page.
     *
     * <p><b>Rendering this layer is essential:</b> Chromium renders widgets such as {@code <select>}
     * dropdowns into a separate popup layer excluded from the main frame buffer. Without rendering
     * the popup surface separately, scrolling or repainting the main page immediately covers an open
     * dropdown.
     *
     * <p>Popup bounds are in logical pixels (same unit as mouse coordinates) and only require
     * proportional scaling during the 100 ms resize-debounce window when the main frame is stretched.
     */
    private void layoutPopup() {
        PopupLayer layer = browser.popup();
        boolean show = layer.readyToPaint() && popup != null && popupHasFrame;
        popupView.setVisible(show);
        if (!show) {
            return;
        }
        Rectangle bounds = layer.bounds();
        double x = fromRenderedLogicalX(bounds.x);
        double y = fromRenderedLogicalY(bounds.y);
        double right = fromRenderedLogicalX(bounds.x + bounds.width);
        double bottom = fromRenderedLogicalY(bounds.y + bounds.height);
        popupView.setFitWidth(Math.max(1, right - x));
        popupView.setFitHeight(Math.max(1, bottom - y));
        popupView.relocate(x, y);
    }

    // ---------------------------------------------------------------- Frame Polling & Surface Switching

    /** Runs once per JavaFX pulse on the JavaFX application thread. */
    private void tick() {
        if (closed || !browser.isAlive()) {
            stop();
            return;
        }
        // Moving a window across monitors with different DPI scales fires no size-change event, so check on each pulse.
        scheduleNegotiation();

        FrameBuffer current = browser.frameBuffer();
        if (current != surface.region() && (pending == null || current != pending.region())) {
            pending = Surface.of(current, zeroCopy);
        }

        if (pending != null) {
            // Keep displaying the previous frame until the new shared-memory region produces its first frame to avoid blank flashes.
            if (pending.poll()) {
                surface = pending;
                pending = null;
                mainView.setImage(surface.image());
                framesDisplayed++;
                requestLayout();
            }
            return;
        }

        if (surface.poll()) {
            framesDisplayed++;
        }
        pollPopup();
    }

    /**
     * Polls the popup overlay surface, rebuilding when its region changes and updating layout on new frames.
     *
     * <p>Unlike the main surface, the popup layer does not retain stale frames across region switches:
     * a new popup region represents entirely different popup content, so showing a stale dropdown image
     * for even a frame or two would be undesirable.
     */
    private void pollPopup() {
        PopupLayer layer = browser.popup();
        FrameBuffer region = layer.frames();
        if (region != popupRegion) {
            popupRegion = region;
            popupHasFrame = false;
            popup = region == null ? null : Surface.of(region, zeroCopy);
            popupView.setImage(popup == null ? null : popup.image());
        }
        if (popup != null && popup.poll()) {
            popupHasFrame = true;
            if (layer.visible()) {
                layoutPopup();
            }
        }
        if (layer.visible() != popupWasVisible) {
            popupWasVisible = layer.visible();
            layoutPopup();
        }
    }

    // ---------------------------------------------------------------- Size & Scale Negotiation

    /**
     * Detects the output scale factor of the monitor currently hosting this view ({@code 1.0} standard, {@code 2.0} Retina).
     *
     * <p>Uses {@link Window#getOutputScaleX()}, which tracks the window's active display dynamically
     * when dragged across monitors, rather than {@code Screen.getPrimary()}, which would report the
     * wrong scale on a secondary display.
     */
    private double detectScaleFactor() {
        Scene scene = getScene();
        Window window = scene == null ? null : scene.getWindow();
        if (window == null) {
            return negotiatedScale;   // Not yet attached to a window; keep current negotiated scale.
        }
        double scale = window.getOutputScaleX();
        return scale > 0 ? scale : negotiatedScale;
    }

    /**
     * Measures current component dimensions and display scale, restarting the debounce timer if changed.
     *
     * <p>Called dozens of times per second while dragging a window border, but sends a host resize
     * negotiation only once resizing settles.
     */
    private void scheduleNegotiation() {
        if (closed || !listening || !browser.isAlive()) return;
        int width = Math.max(1, (int) Math.round(getWidth()));
        int height = Math.max(1, (int) Math.round(getHeight()));
        double scale = detectScaleFactor();
        if (width == desiredLogicalWidth && height == desiredLogicalHeight && scale == desiredScale) {
            return;
        }
        desiredLogicalWidth = width;
        desiredLogicalHeight = height;
        desiredScale = scale;
        resizeDebounce.playFromStart();
    }

    /** Invoked when the resize debounce timer expires to negotiate new dimensions with the host. */
    private void negotiateNow() {
        if (closed || !listening || !browser.isAlive()) return;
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
                Platform.runLater(() -> onNegotiationFailed(generation, width, height, scale, error));
            }
        });
    }

    /**
     * Schedules an automatic retry when resize negotiation fails.
     *
     * <p>The most common cause of failure is negotiating too early -- right as the window appears
     * and reports its display scale before the host-side browser instance is ready. Leaving the size
     * marked as negotiated would prevent retries and keep rendering at the initial scale (causing
     * blurry text on Retina displays), so we clear the negotiated record and restart the debounce timer.
     */
    private void onNegotiationFailed(long generation, int width, int height, double scale, Throwable error) {
        if (closed || !listening || generation != resizeRequestGeneration) return;
        if (negotiatedLogicalWidth != width || negotiatedLogicalHeight != height
                || negotiatedScale != scale) {
            return;   // Superseded by a newer negotiation; ignore this failure.
        }
        negotiationFailures++;
        negotiatedLogicalWidth = -1;
        negotiatedLogicalHeight = -1;
        if (!browser.isAlive()) {
            return;   // Host is gone; retrying would be pointless.
        }
        System.err.println("[vlx-webview] Resize negotiation failed, retrying shortly: " + error);
        resizeDebounce.playFromStart();
    }

    // ---------------------------------------------------------------- Input Forwarding & Coordinate Mapping

    /**
     * Converts a component X coordinate to the logical X coordinate expected by CEF.
     *
     * <p><b>CEF mouse coordinates use logical pixels (DIPs), not physical pixels.</b> JavaFX
     * {@code MouseEvent} coordinates are also in logical pixels, so under normal conditions the
     * mapping is 1:1 -- <b>never multiply by the display scale factor</b>, or clicks on Retina
     * screens will land at twice the intended offset.
     *
     * <p>Proportional scaling is needed only during the 100 ms resize-debounce window while the
     * component has resized but the host is still rendering frames at the previous logical size.
     */
    private int toRenderedLogicalX(double componentX) {
        double componentWidth = getWidth();
        int rendered = surface.region().logicalWidth();
        if (componentWidth <= 0 || (int) componentWidth == rendered) {
            return (int) Math.round(componentX);
        }
        return (int) Math.round(componentX * rendered / componentWidth);
    }

    /** Vertical counterpart to {@link #toRenderedLogicalX}. */
    private int toRenderedLogicalY(double componentY) {
        double componentHeight = getHeight();
        int rendered = surface.region().logicalHeight();
        if (componentHeight <= 0 || (int) componentHeight == rendered) {
            return (int) Math.round(componentY);
        }
        return (int) Math.round(componentY * rendered / componentHeight);
    }

    /** Inverse of {@link #toRenderedLogicalX}: maps a rendered page X coordinate back to component coordinates. */
    private double fromRenderedLogicalX(int renderedX) {
        double componentWidth = getWidth();
        int rendered = surface.region().logicalWidth();
        if (componentWidth <= 0 || rendered <= 0 || (int) componentWidth == rendered) {
            return renderedX;
        }
        return renderedX * componentWidth / rendered;
    }

    /** Vertical counterpart to {@link #fromRenderedLogicalX}. */
    private double fromRenderedLogicalY(int renderedY) {
        double componentHeight = getHeight();
        int rendered = surface.region().logicalHeight();
        if (componentHeight <= 0 || rendered <= 0 || (int) componentHeight == rendered) {
            return renderedY;
        }
        return renderedY * componentHeight / rendered;
    }

    private void installInputForwarding() {
        setOnMouseEntered(e -> {
            if (!closed) {
                browser.sendMouseEnter(toRenderedLogicalX(e.getX()), toRenderedLogicalY(e.getY()),
                        FxKeys.modifiersOf(e));
            }
        });
        setOnMouseExited(e -> {
            if (!closed) {
                browser.sendMouseLeave(toRenderedLogicalX(e.getX()), toRenderedLogicalY(e.getY()),
                        FxKeys.modifiersOf(e));
            }
        });
        setOnMouseMoved(this::onMouseMove);
        setOnMouseDragged(this::onMouseMove);
        setOnMousePressed(this::onMousePressed);
        setOnMouseReleased(this::onMouseReleased);
        setOnScroll(this::onScroll);

        installFocusForwarding();
        installKeyForwarding();
    }

    private void onMouseMove(MouseEvent e) {
        if (closed) {
            e.consume();
            return;
        }
        browser.sendMouseMove(toRenderedLogicalX(e.getX()), toRenderedLogicalY(e.getY()),
                FxKeys.modifiersOf(e));
    }

    private void onMousePressed(MouseEvent e) {
        if (closed) {
            e.consume();
            return;
        }
        requestFocus();
        int x = toRenderedLogicalX(e.getX());
        int y = toRenderedLogicalY(e.getY());
        // Send mouse-move before mouse-press so Chromium updates its hovered target before dispatching press/release.
        browser.sendMouseMove(x, y, FxKeys.modifiersOf(e));
        browser.sendMousePress(x, y, buttonOf(e), e.getClickCount(), FxKeys.modifiersOf(e));
    }

    private void onMouseReleased(MouseEvent e) {
        if (closed) {
            e.consume();
            return;
        }
        browser.sendMouseRelease(toRenderedLogicalX(e.getX()), toRenderedLogicalY(e.getY()),
                buttonOf(e), e.getClickCount(), FxKeys.modifiersOf(e));
    }

    /**
     * Forwards scroll wheel deltas. JavaFX's {@code deltaY} is already expressed in pixel displacement
     * with the same sign convention expected by Chromium (positive when scrolling up), so it can be
     * passed directly without unit multiplication or sign inversion.
     */
    private void onScroll(ScrollEvent e) {
        if (closed) {
            e.consume();
            return;
        }
        browser.sendMouseWheel(toRenderedLogicalX(e.getX()), toRenderedLogicalY(e.getY()),
                (int) Math.round(e.getDeltaX()), (int) Math.round(e.getDeltaY()),
                FxKeys.modifiersOf(e));
    }

    /**
     * Forwards focus changes to CEF. <b>Required for keyboard input to work.</b>
     *
     * <p>In off-screen rendering mode there is no native browser window, so CEF assumes it is
     * unfocused unless explicitly notified and silently drops all key events otherwise.
     */
    private void installFocusForwarding() {
        focusedProperty().addListener((observable, was, now) -> {
            if (!now) {
                finishInput();
            } else if (!closed) {
                browser.setFocus(true);
            }
        });
        if (isFocused()) {
            browser.setFocus(true);
        }
    }

    /**
     * Installs keyboard event filters. Each keystroke is forwarded to CEF as three events
     * ({@code RAWKEYDOWN}, {@code CHAR}, and {@code KEYUP}) so both navigation/editing keys
     * and printable characters work properly.
     *
     * <p><b>Why event filters instead of {@code setOnKeyPressed}:</b> JavaFX handles {@code Tab}
     * focus traversal before bubbling handlers run. Capturing and consuming events in an event
     * filter prevents JavaFX focus traversal from intercepting {@code Tab}, allowing web pages
     * to manage internal tab focus order.
     */
    private void installKeyForwarding() {
        addEventFilter(KeyEvent.KEY_PRESSED, this::onKeyPressed);
        addEventFilter(KeyEvent.KEY_TYPED, this::onKeyTyped);
        addEventFilter(KeyEvent.KEY_RELEASED, this::onKeyReleased);
    }

    /**
     * Translation of the most recently pressed key. The subsequent {@code KEY_TYPED} event carries no
     * key code, so attaching the native key code from the preceding press ensures DOM {@code keypress}
     * events report the expected {@code KeyboardEvent.code}.
     */
    private KeyTranslation lastPressed;

    private void onKeyPressed(KeyEvent e) {
        if (closed) {
            e.consume();
            return;
        }
        KeyTranslation key = translate(e);
        lastPressed = key;
        browser.sendKey(KeyEventKind.RAW_KEY_DOWN, key.windowsKeyCode(), key.nativeKeyCode(),
                FxKeys.modifiersOf(e), key.character(), key.unmodifiedCharacter());
        e.consume();
    }

    private void onKeyTyped(KeyEvent e) {
        String text = e.getCharacter();
        if (closed || composing || text == null || text.isEmpty()) {
            e.consume();
            return;
        }
        char character = text.charAt(0);
        // Suppress CHAR events while Command or Ctrl is held: shortcuts are triggered by RAWKEYDOWN,
        // and sending a CHAR event would insert literal characters (e.g. 'c' on Cmd+C) into focused inputs.
        if (e.isMetaDown() || e.isControlDown()) {
            e.consume();
            return;
        }
        // JavaFX reports Enter as '\n', whereas Chromium matches '\r' for its newline insertion editing command.
        if (character == '\n') {
            character = '\r';
        }
        // By CEF convention, CHAR events store the character code itself in the windowsKeyCode slot.
        int nativeKeyCode = lastPressed != null ? lastPressed.nativeKeyCode() : NativeKeyCodes.UNKNOWN;
        for (int index = 0; index < text.length(); index++) {
            char value = text.charAt(index) == '\n' ? '\r' : text.charAt(index);
            browser.sendKey(KeyEventKind.CHAR, value, nativeKeyCode, FxKeys.modifiersOf(e), value, value);
        }
        e.consume();
    }

    private void onKeyReleased(KeyEvent e) {
        if (closed) {
            e.consume();
            return;
        }
        KeyTranslation key = translate(e);
        browser.sendKey(KeyEventKind.KEY_UP, key.windowsKeyCode(), key.nativeKeyCode(),
                FxKeys.modifiersOf(e), key.character(), key.unmodifiedCharacter());
        e.consume();
    }

    private static KeyTranslation translate(KeyEvent e) {
        return KeyTranslation.ofKeyCode(FxKeys.toSwingKeyCode(e.getCode()), FxKeys.characterOf(e));
    }

    private static MouseButton buttonOf(MouseEvent e) {
        return switch (e.getButton()) {
            case MIDDLE -> MouseButton.MIDDLE;
            case SECONDARY -> MouseButton.RIGHT;
            default -> MouseButton.LEFT;
        };
    }

    // ---------------------------------------------------------------- Input Method & External File Drag-and-Drop

    private void installInputMethodForwarding() {
        setInputMethodRequests(new InputMethodRequests() {
            @Override
            public Point2D getTextLocation(int offset) {
                CompositionRange range = compositionRange;
                Rectangle caret = range == null ? null : range.caretBounds();
                if (range != null && offset >= 0 && offset < range.characterBounds().size()) {
                    caret = range.characterBounds().get(offset);
                }
                if (caret == null) {
                    caret = new Rectangle(0, 0, 1, 16);
                }
                Point2D point = localToScreen(fromRenderedLogicalX(caret.x),
                        fromRenderedLogicalY(caret.y + caret.height));
                return point == null ? Point2D.ZERO : point;
            }

            @Override
            public int getLocationOffset(int x, int y) {
                CompositionRange range = compositionRange;
                if (range == null) {
                    return -1;
                }
                Point2D local = screenToLocal(x, y);
                if (local == null) {
                    return -1;
                }
                int rx = toRenderedLogicalX(local.getX());
                int ry = toRenderedLogicalY(local.getY());
                for (int index = 0; index < range.characterBounds().size(); index++) {
                    if (range.characterBounds().get(index).contains(rx, ry)) {
                        return index;
                    }
                }
                return -1;
            }

            @Override
            public void cancelLatestCommittedText() {
                // Committed text is owned by the host; reconversion requires surrounding-text snapshot wiring.
            }

            @Override
            public String getSelectedText() {
                return "";
            }
        });
        setOnInputMethodTextChanged(this::onInputMethodText);
    }

    private void onInputMethodText(InputMethodEvent event) {
        if (closed) {
            event.consume();
            return;
        }
        String committed = event.getCommitted();
        if (!committed.isEmpty()) {
            browser.imeCommitText(committed, TextRange.NONE, 0);
        }
        StringBuilder text = new StringBuilder();
        List<CompositionUnderline> underlines = new ArrayList<>();
        for (var run : event.getComposed()) {
            int start = text.length();
            text.append(run.getText());
            if (text.length() > start) {
                boolean selected = run.getHighlight() == InputMethodHighlight.SELECTED_RAW
                        || run.getHighlight() == InputMethodHighlight.SELECTED_CONVERTED;
                underlines.add(CompositionUnderline.plain(start, text.length(), selected));
            }
        }
        composing = !text.isEmpty();
        if (composing) {
            int caret = Math.max(0, Math.min(event.getCaretPosition(), text.length()));
            browser.imeSetComposition(text.toString(), underlines, TextRange.NONE,
                    new TextRange(caret, caret));
        } else if (committed.isEmpty()) {
            browser.imeCancelComposition();
        }
        event.consume();
    }

    private void installFileDropTarget() {
        setOnDragOver(event -> {
            if (closed || !listening || isDisabled() || !dragEnabled || !externalDragEnabled
                    || !browser.isAlive() || !event.getDragboard().hasFiles()) {
                cancelDrag();
                return;
            }
            event.acceptTransferModes(TransferMode.COPY);
            List<Path> files = event.getDragboard().getFiles().stream().map(File::toPath).toList();
            int x = toRenderedLogicalX(event.getX());
            int y = toRenderedLogicalY(event.getY());
            if (!files.equals(draggedFiles)) {
                cancelDrag();
                draggedFiles = files;
                browser.dragEnter(files, x, y, 0, DragOperations.COPY);
            }
            browser.dragOver(x, y, 0, DragOperations.COPY);
            event.consume();
        });
        setOnDragExited(event -> cancelDrag());
        setOnDragDropped(event -> {
            if (closed || !listening || isDisabled() || !dragEnabled || !externalDragEnabled || !browser.isAlive()
                    || event.getTransferMode() != TransferMode.COPY || !event.getDragboard().hasFiles()) {
                cancelDrag();
                event.setDropCompleted(false);
            } else {
                List<Path> files = event.getDragboard().getFiles().stream().map(File::toPath).toList();
                int x = toRenderedLogicalX(event.getX());
                int y = toRenderedLogicalY(event.getY());
                if (!files.equals(draggedFiles)) {
                    cancelDrag();
                    browser.dragEnter(files, x, y, 0, DragOperations.COPY);
                }
                draggedFiles = List.of();
                browser.dragDrop(x, y, 0);
                event.setDropCompleted(true);
            }
            event.consume();
        });
    }

    // ---------------------------------------------------------------- Host Browser Events

    /**
     * Handles UI-relevant events reported by the host.
     *
     * <p>Runs on the {@link Browser} event thread rather than the JavaFX application thread, so any
     * node mutation is marshaled via {@link #onFxThread(Runnable)}.
     */
    private void onBrowserEvent(BrowserEvent event) {
        if (closed || !listening) {
            return;
        }
        if (event instanceof BrowserEvent.ImeCompositionRangeChanged changed) {
            compositionRange = changed.range();
            return;
        }
        if (event instanceof BrowserEvent.CursorChanged changed) {
            var cursor = FxCursors.of(changed.cursor());
            onFxThread(() -> setCursor(cursor));
        } else if (event instanceof BrowserEvent.PopupVisibilityChanged
                || event instanceof BrowserEvent.PopupBoundsChanged) {
            // Relayout immediately when the popup appears, hides, or moves rather than waiting for the next pulse.
            onFxThread(this::layoutPopup);
        }
    }

    // ---------------------------------------------------------------- Surface

    /**
     * Pairs a shared-memory {@link FrameBuffer} region with its corresponding JavaFX {@link WritableImage}.
     *
     * <p>Used independently for the main surface, the popup surface, and any transient pending surface
     * during resize transitions.
     *
     * <p>Supports two rendering modes: when {@code direct} is non-null (zero-copy), the image reads
     * directly from shared memory; when {@code copy} is non-null, pixels are copied into an intermediate
     * {@code int[]} on each frame. Exactly one of {@code direct} or {@code copy} is non-null.
     */
    private static final class Surface {

        private final FrameBuffer region;
        private final WritableImage image;
        private final PixelBuffer<IntBuffer> direct;
        private final int[] copy;

        private Surface(FrameBuffer region, WritableImage image,
                        PixelBuffer<IntBuffer> direct, int[] copy) {
            this.region = region;
            this.image = image;
            this.direct = direct;
            this.copy = copy;
        }

        /**
         * Creates a surface for the given shared-memory region. When {@code zeroCopy} is requested,
         * attempts to wrap the direct buffer in a {@link PixelBuffer} first and gracefully falls back
         * to pixel copying if the runtime environment rejects it.
         */
        static Surface of(FrameBuffer region, boolean zeroCopy) {
            if (zeroCopy) {
                try {
                    PixelBuffer<IntBuffer> buffer = new PixelBuffer<>(region.width(), region.height(),
                            region.directPixels(), PixelFormat.getIntArgbPreInstance());
                    return new Surface(region, new WritableImage(buffer), buffer, null);
                } catch (RuntimeException e) {
                    System.err.println("[vlx-webview] Zero-copy rendering unavailable, falling back to pixel copy: " + e);
                }
            }
            return new Surface(region, new WritableImage(region.width(), region.height()),
                    null, new int[region.width() * region.height()]);
        }

        FrameBuffer region() {
            return region;
        }

        WritableImage image() {
            return image;
        }

        boolean direct() {
            return direct != null;
        }

        /** Marks the image dirty (or copies pixels) if a new frame has arrived. Must be called on the JavaFX application thread. */
        boolean poll() {
            if (direct != null) {
                if (!region.pollDirect()) {
                    return false;
                }
                // Returning null marks the entire buffer dirty so JavaFX re-uploads the shared-memory pixels to the GPU.
                direct.updateBuffer(buffer -> null);
                return true;
            }
            if (!region.poll(copy)) {
                return false;
            }
            image.getPixelWriter().setPixels(0, 0, region.width(), region.height(),
                    PixelFormat.getIntArgbPreInstance(), copy, 0, region.width());
            return true;
        }
    }
}
