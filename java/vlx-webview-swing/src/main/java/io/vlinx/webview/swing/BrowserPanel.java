package io.vlinx.webview.swing;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.EventModifiers;
import io.vlinx.webview.FrameBuffer;
import io.vlinx.webview.KeyEventKind;
import io.vlinx.webview.KeyTranslation;
import io.vlinx.webview.DragOperations;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.PopupLayer;
import io.vlinx.webview.ime.CompositionRange;
import io.vlinx.webview.ime.CompositionUnderline;
import io.vlinx.webview.ime.TextRange;
import io.vlinx.webview.NativeKeyCodes;

import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.Cursor;
import java.awt.Dialog;
import java.awt.FileDialog;
import java.awt.Frame;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.dnd.DnDConstants;
import java.awt.dnd.DropTarget;
import java.awt.dnd.DropTargetDragEvent;
import java.awt.dnd.DropTargetDropEvent;
import java.awt.dnd.DropTargetEvent;
import java.awt.dnd.DropTargetListener;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.FocusEvent;
import java.awt.event.FocusListener;
import java.awt.event.InputEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.InputMethodEvent;
import java.awt.event.InputMethodListener;
import java.awt.event.MouseWheelEvent;
import java.awt.font.TextHitInfo;
import java.awt.font.TextAttribute;
import java.awt.im.InputMethodHighlight;
import java.text.Annotation;
import java.util.function.Consumer;
import java.awt.im.InputMethodRequests;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.File;
import java.nio.file.Path;
import java.text.AttributedCharacterIterator;
import java.text.AttributedString;
import java.util.ArrayList;
import java.util.List;

/**
 * Renders frames from a {@link Browser} in a Swing component and forwards mouse, keyboard, IME,
 * and file drag-and-drop input back to the host.
 *
 * <p>Frames are fetched by polling shared memory on a Swing {@link Timer} (running on the Event
 * Dispatch Thread): whenever a new frame arrives, its BGRA pixel buffer is bulk-copied into a
 * {@link BufferedImage} backing array and the component is repainted. Keeping both copy and paint
 * on the EDT avoids synchronization hazards on the backing raster.
 *
 * <h2>Three Coordinate Spaces</h2>
 *
 * Three distinct dimensions coexist inside this component; conflating them leads to blurry output
 * or offset mouse clicks:
 *
 * <ul>
 *   <li><b>Component size</b>: {@code getWidth()} and {@code getHeight()} in device-independent
 *       logical pixels (DIP) -- the visible size of the Swing component on screen.</li>
 *   <li><b>Rendered logical size</b>: {@code FrameBuffer.logicalWidth()}, the viewport size in DIP
 *       currently rendered by the host. Matches the component size except briefly during the
 *       resize debounce window.</li>
 *   <li><b>Physical pixel size</b>: {@code FrameBuffer.width()}, the pixel dimensions of the shared
 *       memory matrix, equal to the rendered logical size multiplied by the display scale factor
 *       (for example, 2x on Retina displays).</li>
 * </ul>
 *
 * <p>Painting draws the physical-pixel image into the component's logical bounds (see
 * {@link #paintComponent}), and mouse forwarding maps coordinates in logical pixels (see
 * {@link #toRenderedLogicalX}) because CEF always expects input coordinates in DIP regardless of
 * {@code device_scale_factor}.
 */
public final class BrowserPanel extends JPanel implements InputMethodRequests, AutoCloseable {

    /** Frame poll interval in milliseconds (~60 Hz, sufficient for 30-60 fps off-screen rendering with low CPU overhead). */
    private static final int POLL_INTERVAL_MILLIS = 16;

    /**
     * Resize debounce delay in milliseconds.
     *
     * <p>Dragging a window border emits dozens of {@code componentResized} events per second;
     * recreating shared memory and relayouting the page on every intermediate pixel would be
     * prohibitively expensive. Waiting 100 ms after movement settles stretches the last rendered
     * frame smoothly during live dragging while snapping to native resolution almost immediately
     * once the drag pauses.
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
    private boolean resumeOnAttach;
    private String composingText = "";
    private List<CompositionUnderline> composingUnderlines = List.of();
    private double wheelRemainder;
    private final Timer timer;
    private final Timer resizeDebounce;

    /** Currently displayed frame and its backing shared-memory region (sized in physical pixels). */
    private BufferedImage image;
    private int[] pixels;
    private FrameBuffer boundRegion;

    /**
     * Newly negotiated shared-memory region awaiting its first rendered frame.
     *
     * <p>While {@code pendingRegion} has not yet produced a frame, {@link #image} (the last frame
     * from the previous size, stretched to fit) continues to paint so the window never flashes
     * blank across shared-memory recreation.
     */
    private FrameBuffer pendingRegion;
    private BufferedImage pendingImage;
    private int[] pendingPixels;

    /** Target logical dimensions and scale measured from the Swing component vs. last negotiated values. */
    private int desiredLogicalWidth;
    private int desiredLogicalHeight;
    private double desiredScale;
    private int negotiatedLogicalWidth;
    private int negotiatedLogicalHeight;
    private double negotiatedScale;

    /**
     * Most recent IME composition and caret bounds reported by the host, used to position the OS
     * candidate window. Written on the Browser event thread and read on the EDT / IME thread.
     */
    private volatile CompositionRange compositionRange;

    /**
     * Backing buffer and image for off-screen popup overlays (such as {@code <select>} dropdowns
     * and date pickers).
     *
     * <p>CEF renders popups as an independent layer ({@code PET_POPUP}) with its own shared-memory
     * region. {@link #popupHasFrame} records whether at least one frame has been polled into
     * {@link #popupImage}, avoiding painting uninitialized memory during the brief gap between
     * {@code OnPopupShow} and the first popup paint callback.
     */
    private FrameBuffer popupRegion;
    private BufferedImage popupImage;
    private int[] popupPixels;
    private boolean popupHasFrame;
    /** Popup visibility during the last poll pass, used to trigger immediate repaint on visibility transitions. */
    private boolean popupWasVisible;

    /** Files captured on {@code dragEnter} for the active external file drag session. */
    private List<Path> draggedFiles = List.of();
    private boolean dragEnabled = !GraphicsEnvironment.isHeadless();
    private boolean externalDragEnabled = true;
    private final DragAndDrop dragAndDrop = new DragAndDrop() {
        public void enable() { setDragEnabled(true); }
        public void disable() { setDragEnabled(false); }
        public boolean isEnabled() { return dragEnabled; }
        public void enableExternalDrag() { setExternalDragEnabled(true); }
        public void disableExternalDrag() { setExternalDragEnabled(false); }
        public boolean isExternalDragEnabled() { return externalDragEnabled; }
    };

    private long framesDisplayed;
    private long resizeNegotiations;
    private long negotiationFailures;

    public BrowserPanel(Browser browser) {
        this(browser, browser::resize);
    }

    // Package-private constructor allowing same-package regression tests to control async resize completion timing.
    BrowserPanel(Browser browser, ResizeRequest resizeRequest) {
        this.browser = browser;
        this.resizeRequest = java.util.Objects.requireNonNull(resizeRequest);
        this.defaultCallbacks = new DefaultCallbacks(browser, this);
        FrameBuffer region = browser.frameBuffer();
        this.boundRegion = region;
        this.image = new BufferedImage(region.width(), region.height(), BufferedImage.TYPE_INT_ARGB_PRE);
        // Access the underlying int[] directly: little-endian BGRA in shared memory matches
        // TYPE_INT_ARGB_PRE word layout, enabling a single bulk copy per frame.
        this.pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();

        this.negotiatedLogicalWidth = region.logicalWidth();
        this.negotiatedLogicalHeight = region.logicalHeight();
        this.negotiatedScale = region.scaleFactor();
        this.desiredLogicalWidth = negotiatedLogicalWidth;
        this.desiredLogicalHeight = negotiatedLogicalHeight;
        this.desiredScale = negotiatedScale;

        setPreferredSize(new Dimension(region.logicalWidth(), region.logicalHeight()));
        setFocusable(true);
        installInputForwarding();

        this.resizeDebounce = new Timer(RESIZE_DEBOUNCE_MILLIS, event -> negotiateNow());
        this.resizeDebounce.setRepeats(false);

        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent event) {
                scheduleNegotiation();
            }
        });

        installInputMethodForwarding();
        installFileDropTarget();
        defaultCallbacks.configureContextMenu(point -> new java.awt.Point(
                fromRenderedLogicalX(point.x()), fromRenderedLogicalY(point.y())));
        attachBrowserListener();

        this.timer = new Timer(POLL_INTERVAL_MILLIS, event -> tick());
        AutoCloseable registration = browser.onClosing(() -> SwingUtilities.invokeLater(this::close));
        closingRegistration = registration;
        if (closed) unregisterClosing();
    }

    /**
     * Handles host events that require UI updates. Invoked on the Browser event thread, so all
     * Swing component mutations are marshaled onto the EDT.
     */
    private void onBrowserEvent(BrowserEvent event) {
        if (closed || !listening) {
            return;
        }
        if (event instanceof BrowserEvent.ImeCompositionRangeChanged changed) {
            compositionRange = changed.range();
        } else if (event instanceof BrowserEvent.CursorChanged changed) {
            Cursor cursor = Cursors.of(changed.cursor());
            onEventThread(() -> setCursor(cursor));
        } else if (event instanceof BrowserEvent.PopupVisibilityChanged
                || event instanceof BrowserEvent.PopupBoundsChanged) {
            // Repaint immediately when a popup opens, closes, or moves without waiting for the next poll tick.
            onEventThread(this::repaint);
        }
    }

    /**
     * Enables or disables the default Swing file chooser for this component. Explicit async
     * handlers registered on the {@link Browser} still take precedence. When disabled, applications
     * can register their own handler or observe {@link BrowserEvent.FileDialogRequested} and call
     * {@link Browser#completeFileDialog}.
     */
    public void setFileDialogEnabled(boolean enabled) {
        defaultCallbacks.setFileDialogEnabled(enabled);
    }

    /** Returns the {@link Browser} bound to this panel; the caller owns its lifecycle. */
    public Browser getBrowser() { return browser; }

    public DragAndDrop dragAndDrop() { return dragAndDrop; }

    private void setDragEnabled(boolean enabled) {
        if (GraphicsEnvironment.isHeadless()) return;
        dragEnabled = enabled;
        updateDropTarget();
        // In-page drags are gated inside the host process as well.
        browser.setDragAndDropEnabled(enabled);
    }

    private void setExternalDragEnabled(boolean enabled) {
        if (GraphicsEnvironment.isHeadless()) return;
        externalDragEnabled = enabled;
        updateDropTarget();
    }

    private void updateDropTarget() {
        boolean active = !closed && dragEnabled && externalDragEnabled;
        if (!active) cancelDrag();
        DropTarget target = getDropTarget();
        if (target != null) target.setActive(active);
    }

    /** Starts polling shared memory and refreshing rendered frames. */
    public void start() {
        if (closed) {
            throw new IllegalStateException("BrowserPanel is closed");
        }
        attachBrowserListener();
        timer.start();
    }

    /** Stops frame polling and pending resize timers. Must be called before closing the instance. */
    public void stop() {
        timer.stop();
        resizeDebounce.stop();
    }

    /** Completes once default JS dialog, download, context menu, and file dialog handlers are registered with the host; do not block on the EDT. */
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
        // Invalidate in-flight resize generations and force fresh size negotiation if re-attached.
        desiredLogicalWidth = desiredLogicalHeight = -1;
        negotiatedLogicalWidth = negotiatedLogicalHeight = -1;
        defaultCallbacks.close();
        listening = false;
        browser.removeListener(browserListener);
    }

    private void onEventThread(Runnable action) {
        SwingUtilities.invokeLater(() -> {
            if (!closed && listening) {
                action.run();
            }
        });
    }

    @Override
    public void addNotify() {
        super.addNotify();
        attachBrowserListener();
        if (resumeOnAttach && !closed) {
            resumeOnAttach = false;
            start();
        }
    }

    @Override
    public void removeNotify() {
        resumeOnAttach = timer.isRunning();
        stop();
        finishInput();
        cancelDrag();
        detachBrowserListener();
        super.removeNotify();
    }

    /** Releases component timers, images, drop target, and default callbacks on the EDT; the caller retains ownership of the {@link Browser}. */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        stop();
        finishInput();
        cancelDrag();
        closed = true;
        resumeOnAttach = false;
        detachBrowserListener();
        DropTarget target = getDropTarget();
        if (target != null) {
            target.setActive(false);
            target.setComponent(null);
        }
        enableInputMethods(false);
        compositionRange = null;
        image.flush();
        if (pendingImage != null) {
            pendingImage.flush();
        }
        if (popupImage != null) {
            popupImage.flush();
        }
        image = null;
        pixels = null;
        pendingImage = null;
        pendingPixels = null;
        popupImage = null;
        popupPixels = null;
        unregisterClosing();
    }

    private void unregisterClosing() {
        AutoCloseable registration = closingRegistration;
        closingRegistration = null;
        if (registration != null) {
            try {
                registration.close();
            } catch (Exception error) {
                throw new IllegalStateException("Failed to unregister Browser closing callback", error);
            }
        }
    }

    private void finishInput() {
        if (!composingText.isEmpty() && browser.isAlive()) {
            if (getInputContext() != null) {
                getInputContext().endComposition();
            }
            if (!composingText.isEmpty()) {
                browser.imeFinishComposing(false);
            }
        }
        composingText = "";
        composingUnderlines = List.of();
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

    /** Total number of frames copied and scheduled for display so far. */
    public long framesDisplayed() {
        return framesDisplayed;
    }

    /** Total number of resize/scale negotiations sent to the host (useful for verifying debounce behavior). */
    public long resizeNegotiations() {
        return resizeNegotiations;
    }

    /** Number of resize negotiations that failed (automatically retried via the debounce timer). */
    public long negotiationFailures() {
        return negotiationFailures;
    }

    /**
     * Returns the latest IME composition and caret bounds reported by the host, or {@code null} if
     * none has been received yet.
     */
    public CompositionRange compositionRange() {
        return compositionRange;
    }

    /** Returns {@code true} if the currently bound frame buffer's logical dimensions match the component's current width and height. */
    public boolean sizeSettled() {
        return boundRegion.logicalWidth() == getWidth() && boundRegion.logicalHeight() == getHeight();
    }

    /** Returns the device scale factor of the currently displayed frame (e.g., 1.0 on standard displays, 2.0 on Retina). */
    public double renderedScaleFactor() {
        return boundRegion.scaleFactor();
    }

    /** Returns a physical-pixel copy of the currently displayed main frame for inspection or screenshot verification. */
    public BufferedImage snapshot() {
        if (closed) throw new IllegalStateException("BrowserPanel is closed");
        BufferedImage copy = new BufferedImage(image.getWidth(), image.getHeight(),
                BufferedImage.TYPE_INT_ARGB_PRE);
        copy.getRaster().setRect(image.getRaster());
        return copy;
    }

    /**
     * Paints the current browser frame and any active popup overlay.
     *
     * <p>{@link #image} holds physical pixels (e.g., 2560x1600 on a 2x Retina display) while the
     * component bounds are in logical pixels (1280x800). On HiDPI displays, Swing's
     * {@link Graphics2D} already carries the display scale transform, so drawing a 2560x1600 image
     * into a 1280x800 logical rectangle maps 1:1 onto physical device pixels with full sharpness.
     * Actual interpolation only occurs briefly during the 100 ms resize debounce window while the
     * host is still rendering at the previous viewport size.
     */
    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        if (closed || !browser.isAlive()) return;
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g2.drawImage(image, 0, 0, getWidth(), getHeight(), null);
            paintPopup(g2);
        } finally {
            g2.dispose();
        }
    }

    /**
     * Composites the active popup layer over the main view.
     *
     * <p>Because CEF renders the main view and {@code PET_POPUP} into separate pixel buffers, a
     * main-view repaint does not include open dropdowns or date pickers. Re-compositing the popup
     * on every {@link #paintComponent} pass prevents main-frame updates from overwriting an open
     * popup. Popup bounds are reported in rendered logical pixels and scaled proportionally during
     * active resize dragging via {@link #fromRenderedLogicalX}.
     */
    private void paintPopup(Graphics2D g2) {
        PopupLayer popup = browser.popup();
        if (!popup.readyToPaint() || popupImage == null || !popupHasFrame) {
            return;
        }
        Rectangle bounds = popup.bounds();
        int x = fromRenderedLogicalX(bounds.x);
        int y = fromRenderedLogicalY(bounds.y);
        int right = fromRenderedLogicalX(bounds.x + bounds.width);
        int bottom = fromRenderedLogicalY(bounds.y + bounds.height);
        g2.drawImage(popupImage, x, y, Math.max(1, right - x), Math.max(1, bottom - y), null);
    }

    // ---------------------------------------------------------------- Frame Polling & Buffer Switching

    private void tick() {
        if (closed || !browser.isAlive()) {
            stop();
            return;
        }
        // Moving a window across monitors with different scale factors does not always fire
        // componentResized; checking GraphicsConfiguration on each tick is inexpensive and reliable.
        scheduleNegotiation();

        FrameBuffer current = browser.frameBuffer();
        if (current != boundRegion && current != pendingRegion) {
            preparePending(current);
        }

        if (pendingRegion != null) {
            // Keep displaying the previous frame until the newly negotiated region produces its
            // first frame so the component never flashes blank across buffer swaps.
            if (pendingRegion.poll(pendingPixels)) {
                boundRegion = pendingRegion;
                image = pendingImage;
                pixels = pendingPixels;
                pendingRegion = null;
                pendingImage = null;
                pendingPixels = null;
                framesDisplayed++;
                repaint();
            }
            return;
        }

        if (boundRegion.poll(pixels)) {
            framesDisplayed++;
            repaint();
        }

        pollPopup();
    }

    /**
     * Polls the popup shared-memory layer, recreating the popup backing image whenever the region
     * changes and scheduling a repaint on new frames or visibility transitions.
     *
     * <p>Unlike the main view, popup buffer changes do not retain the old image across regions
     * because a new popup region represents a newly opened or resized popup and should never flash
     * stale contents from a prior dropdown.
     */
    private void pollPopup() {
        PopupLayer popup = browser.popup();
        FrameBuffer region = popup.frames();
        if (region != popupRegion) {
            popupRegion = region;
            popupHasFrame = false;
            if (region == null) {
                popupImage = null;
                popupPixels = null;
            } else {
                popupImage = new BufferedImage(region.width(), region.height(),
                        BufferedImage.TYPE_INT_ARGB_PRE);
                popupPixels = ((DataBufferInt) popupImage.getRaster().getDataBuffer()).getData();
            }
        }
        if (popupRegion != null && popupPixels != null && popupRegion.poll(popupPixels)) {
            popupHasFrame = true;
            if (popup.visible()) {
                repaint();
            }
        }
        if (popup.visible() != popupWasVisible) {
            popupWasVisible = popup.visible();
            repaint();
        }
    }

    private void preparePending(FrameBuffer region) {
        pendingRegion = region;
        pendingImage = new BufferedImage(region.width(), region.height(), BufferedImage.TYPE_INT_ARGB_PRE);
        pendingPixels = ((DataBufferInt) pendingImage.getRaster().getDataBuffer()).getData();
    }

    // ---------------------------------------------------------------- Size & Scale Negotiation

    /** Detects the current display's scale factor (1.0 on standard displays, 2.0 on Retina). */
    private double detectScaleFactor() {
        GraphicsConfiguration configuration = getGraphicsConfiguration();
        if (configuration == null) {
            return negotiatedScale;   // Not yet attached to a screen device; keep the last known scale
        }
        return configuration.getDefaultTransform().getScaleX();
    }

    /**
     * Measures current component dimensions and display scale, restarting the debounce timer if
     * either changed since the last measurement.
     */
    private void scheduleNegotiation() {
        if (closed || !listening || !browser.isAlive()) return;
        int width = Math.max(1, getWidth());
        int height = Math.max(1, getHeight());
        double scale = detectScaleFactor();
        if (width == desiredLogicalWidth && height == desiredLogicalHeight && scale == desiredScale) {
            return;
        }
        desiredLogicalWidth = width;
        desiredLogicalHeight = height;
        desiredScale = scale;
        resizeDebounce.restart();
    }

    /** Sends the debounced resize and scale negotiation request to the host. */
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
                SwingUtilities.invokeLater(() -> onNegotiationFailed(generation, width, height, scale, error));
            }
        });
    }

    /**
     * Resets negotiated state and schedules a retry when a resize negotiation fails.
     *
     * <p>The most common failure occurs during early startup when the Swing window becomes visible
     * and detects a HiDPI scale factor before the host has finished creating the underlying CEF
     * browser instance. Clearing {@code negotiatedLogicalWidth} ensures the debounce timer retries
     * rather than leaving the view stuck at 1x resolution.
     */
    private void onNegotiationFailed(long generation, int width, int height, double scale, Throwable error) {
        if (closed || !listening || generation != resizeRequestGeneration) return;
        if (negotiatedLogicalWidth != width || negotiatedLogicalHeight != height
                || negotiatedScale != scale) {
            return;   // Superseded by a newer negotiation
        }
        negotiationFailures++;
        // Reset negotiated dimensions to an invalid sentinel so the next debounce cycle resends.
        negotiatedLogicalWidth = -1;
        negotiatedLogicalHeight = -1;
        if (!browser.isAlive()) {
            return;   // Host terminated; retrying is pointless
        }
        System.err.println("[vlx-webview] Resize negotiation failed, retrying shortly: " + error);
        resizeDebounce.restart();
    }

    // ---------------------------------------------------------------- Input Forwarding & Coordinate Mapping

    /**
     * Maps a Swing component X coordinate to the logical viewport X coordinate expected by CEF.
     *
     * <p><b>CEF mouse coordinates are always in logical pixels (DIP), never physical pixels.</b>
     * Because Swing {@link MouseEvent} coordinates are also in logical pixels, the mapping is 1:1
     * under normal conditions (never multiply by {@code device_scale_factor}). Proportional
     * scaling is only needed during the 100 ms resize debounce window when the component size has
     * changed while the host is still rendering at the previous logical viewport dimensions.
     */
    private int toRenderedLogicalX(int componentX) {
        int componentWidth = getWidth();
        if (componentWidth <= 0 || componentWidth == boundRegion.logicalWidth()) {
            return componentX;
        }
        return (int) Math.round((double) componentX * boundRegion.logicalWidth() / componentWidth);
    }

    /** Maps a Swing component Y coordinate to the logical viewport Y coordinate expected by CEF; see {@link #toRenderedLogicalX}. */
    private int toRenderedLogicalY(int componentY) {
        int componentHeight = getHeight();
        if (componentHeight <= 0 || componentHeight == boundRegion.logicalHeight()) {
            return componentY;
        }
        return (int) Math.round((double) componentY * boundRegion.logicalHeight() / componentHeight);
    }

    private void installInputForwarding() {
        MouseAdapter mouse = new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) {
                if (closed) {
                    return;
                }
                browser.sendMouseEnter(toRenderedLogicalX(e.getX()), toRenderedLogicalY(e.getY()),
                        modifiersOf(e));
            }

            @Override
            public void mouseExited(MouseEvent e) {
                if (closed || !isEnabled()) {   // Disabled components do not forward input to the page
                    return;
                }
                browser.sendMouseLeave(toRenderedLogicalX(e.getX()), toRenderedLogicalY(e.getY()),
                        modifiersOf(e));
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                if (closed || !isEnabled()) {
                    return;
                }
                browser.sendMouseMove(toRenderedLogicalX(e.getX()), toRenderedLogicalY(e.getY()),
                        modifiersOf(e));
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                if (closed || !isEnabled()) {
                    return;
                }
                browser.sendMouseMove(toRenderedLogicalX(e.getX()), toRenderedLogicalY(e.getY()),
                        modifiersOf(e));
            }

            @Override
            public void mousePressed(MouseEvent e) {
                if (closed || !isEnabled()) {
                    return;
                }
                requestFocusInWindow();
                int x = toRenderedLogicalX(e.getX());
                int y = toRenderedLogicalY(e.getY());
                // Send mouseMove before mousePress so Chromium updates the hovered target element first.
                browser.sendMouseMove(x, y, modifiersOf(e));
                browser.sendMousePress(x, y, buttonOf(e), e.getClickCount(), modifiersOf(e));
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                if (closed || !isEnabled()) {
                    return;
                }
                browser.sendMouseRelease(toRenderedLogicalX(e.getX()), toRenderedLogicalY(e.getY()),
                        buttonOf(e), e.getClickCount(), modifiersOf(e));
            }

            @Override
            public void mouseWheelMoved(MouseWheelEvent e) {
                if (closed || !isEnabled()) {
                    return;
                }
                // Convert Swing wheel notches into pixel deltas expected by Chromium (40 px per notch).
                wheelRemainder -= e.getPreciseWheelRotation() * 40;
                int delta = (int) wheelRemainder;
                wheelRemainder -= delta;
                browser.sendMouseWheel(toRenderedLogicalX(e.getX()), toRenderedLogicalY(e.getY()),
                        e.isShiftDown() ? delta : 0, e.isShiftDown() ? 0 : delta, modifiersOf(e));
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
        addMouseWheelListener(mouse);

        installFocusForwarding();
        installKeyForwarding();
    }

    /**
     * Forwards Swing focus changes to CEF.
     *
     * <p><b>Focus forwarding is mandatory for keyboard input.</b> In off-screen rendering mode CEF
     * has no native window handle and treats the browser as unfocused by default, silently dropping
     * all key events until {@code setFocus(true)} is delivered. Forwarding focus loss as well ensures
     * the in-page caret stops blinking when the Swing component loses focus.
     */
    private void installFocusForwarding() {
        addFocusListener(new FocusListener() {
            @Override
            public void focusGained(FocusEvent event) {
                if (!closed) browser.setFocus(true);
            }

            @Override
            public void focusLost(FocusEvent event) {
                finishInput();
            }
        });
        if (isFocusOwner()) {
            browser.setFocus(true);   // Synchronize initial state if already focused before listener attachment
        }
    }

    /**
     * Forwards Swing keyboard events ({@code keyPressed}, {@code keyTyped}, {@code keyReleased}) to
     * CEF as {@code RAW_KEY_DOWN}, {@code CHAR}, and {@code KEY_UP}.
     *
     * <p>Both {@code RAW_KEY_DOWN} and {@code CHAR} are required: {@code RAW_KEY_DOWN} drives
     * navigation keys, editing commands, and shortcuts, while {@code CHAR} inserts typed text. Key
     * codes are translated via {@link KeyTranslation#ofPressOrRelease(KeyEvent)}.
     */
    private void installKeyForwarding() {
        // Disable Swing focus traversal keys so Tab reaches keyPressed and moves focus inside the web page.
        setFocusTraversalKeysEnabled(false);

        addKeyListener(new KeyAdapter() {
            /**
             * Key translation from the most recent {@code keyPressed}, reused to populate the
             * native key code on the immediately following {@code keyTyped} event (where Swing
             * leaves keyCode undefined).
             */
            private KeyTranslation lastPressed;

            @Override
            public void keyPressed(KeyEvent e) {
                if (closed || !isEnabled()) {
                    return;
                }
                KeyTranslation key = KeyTranslation.ofPressOrRelease(e);
                lastPressed = key;
                browser.sendKey(KeyEventKind.RAW_KEY_DOWN, key.windowsKeyCode(), key.nativeKeyCode(),
                        modifiersOf(e), key.character(), key.unmodifiedCharacter());
            }

            @Override
            public void keyTyped(KeyEvent e) {
                char character = e.getKeyChar();
                if (closed || !isEnabled() || !composingText.isEmpty() || character == KeyEvent.CHAR_UNDEFINED) {
                    return;
                }
                // Suppress CHAR events while Command or Ctrl is held so shortcuts like Cmd+C or
                // Ctrl+C execute via RAW_KEY_DOWN without also inserting a literal character.
                if (e.isMetaDown() || e.isControlDown()) {
                    return;
                }
                // Swing delivers '\n' for Enter, whereas Chromium matches '\r' to insert line breaks in textareas.
                if (character == '\n') {
                    character = '\r';
                }
                // Per CEF convention, CHAR events carry the character code in windowsKeyCode;
                // nativeKeyCode is carried over from the preceding keyPressed event.
                int nativeKeyCode = lastPressed != null
                        ? lastPressed.nativeKeyCode()
                        : NativeKeyCodes.UNKNOWN;
                browser.sendKey(KeyEventKind.CHAR, character, nativeKeyCode, modifiersOf(e),
                        character, character);
            }

            @Override
            public void keyReleased(KeyEvent e) {
                if (closed || !isEnabled()) {
                    return;
                }
                KeyTranslation key = KeyTranslation.ofPressOrRelease(e);
                browser.sendKey(KeyEventKind.KEY_UP, key.windowsKeyCode(), key.nativeKeyCode(),
                        modifiersOf(e), key.character(), key.unmodifiedCharacter());
            }
        });
    }

    // ---------------------------------------------------------------- File Drag and Drop

    /**
     * Installs an AWT {@link DropTarget} forwarding external OS file drags into the web page.
     *
     * <p>CEF expects a four-stage sequence: {@code dragEnter} (supplying the file list),
     * {@code dragOver} as the cursor moves, and {@code dragDrop} or {@code dragLeave}. On platforms
     * where AWT cannot read {@link Transferable} data during {@code dragEnter}, file extraction is
     * deferred until {@code drop} and {@code dragEnter} + {@code dragDrop} are sent back-to-back in
     * order over the single-queue control channel.
     */
    private void installFileDropTarget() {
        // Headless environments can still render off-screen components but cannot create native AWT DropTargets.
        if (GraphicsEnvironment.isHeadless()) return;
        new DropTarget(this, DnDConstants.ACTION_COPY, new DropTargetListener() {
            @Override
            public void dragEnter(DropTargetDragEvent event) {
                if (closed || !listening || !isEnabled() || !dragEnabled || !externalDragEnabled || !browser.isAlive()
                        || (event.getSourceActions() & DnDConstants.ACTION_COPY) == 0
                        || !event.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                    cancelDrag();
                    event.rejectDrag();
                    return;
                }
                event.acceptDrag(DnDConstants.ACTION_COPY);
                draggedFiles = readFiles(event.getTransferable());
                if (!draggedFiles.isEmpty()) {
                    browser.dragEnter(draggedFiles,
                            toRenderedLogicalX(event.getLocation().x),
                            toRenderedLogicalY(event.getLocation().y),
                            0, DragOperations.COPY);
                }
            }

            @Override
            public void dragOver(DropTargetDragEvent event) {
                if (closed || !listening || !isEnabled() || !dragEnabled || !externalDragEnabled || !browser.isAlive()
                        || (event.getSourceActions() & DnDConstants.ACTION_COPY) == 0) {
                    cancelDrag();
                    event.rejectDrag();
                    return;
                }
                if (draggedFiles.isEmpty()) {
                    return;
                }
                event.acceptDrag(DnDConstants.ACTION_COPY);
                browser.dragOver(toRenderedLogicalX(event.getLocation().x),
                        toRenderedLogicalY(event.getLocation().y), 0, DragOperations.COPY);
            }

            @Override
            public void dropActionChanged(DropTargetDragEvent event) {
                dragOver(event);
            }

            @Override
            public void dragExit(DropTargetEvent event) {
                cancelDrag();
            }

            @Override
            public void drop(DropTargetDropEvent event) {
                if (closed || !listening || !isEnabled() || !dragEnabled || !externalDragEnabled || !browser.isAlive()
                        || (event.getSourceActions() & DnDConstants.ACTION_COPY) == 0
                        || !event.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                    cancelDrag();
                    event.rejectDrop();
                    return;
                }
                event.acceptDrop(DnDConstants.ACTION_COPY);
                int x = toRenderedLogicalX(event.getLocation().x);
                int y = toRenderedLogicalY(event.getLocation().y);
                if (draggedFiles.isEmpty()) {
                    // Transferable data was unavailable during dragEnter; send dragEnter immediately before dragDrop.
                    List<Path> files = readFiles(event.getTransferable());
                    if (files.isEmpty()) {
                        cancelDrag();
                        event.dropComplete(false);
                        return;
                    }
                    browser.dragEnter(files, x, y, 0, DragOperations.COPY);
                }
                browser.dragDrop(x, y, 0);
                draggedFiles = List.of();
                event.dropComplete(true);
            }
        }, true);
    }

    /** Extracts a file list from {@code transferable}, returning an empty list if unavailable at the current DnD stage. */
    private static List<Path> readFiles(Transferable transferable) {
        if (transferable == null || !transferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
            return List.of();
        }
        try {
            Object data = transferable.getTransferData(DataFlavor.javaFileListFlavor);
            if (!(data instanceof List<?> list)) {
                return List.of();
            }
            List<Path> files = new ArrayList<>(list.size());
            for (Object item : list) {
                if (item instanceof File file) {
                    files.add(file.toPath());
                }
            }
            return files;
        } catch (Exception e) {
            // Reading transferable data during dragEnter fails on several platforms; drop() retries extraction.
            return List.of();
        }
    }

    // ---------------------------------------------------------------- Input Method (IME)

    /**
     * Installs AWT input-method support so CJK and other complex-script IMEs compose and commit
     * text into web page controls.
     *
     * <p>AWT delivers committed characters and active preedit text together inside a single
     * {@link InputMethodEvent}: the first {@link InputMethodEvent#getCommittedCharacterCount()}
     * characters of {@link InputMethodEvent#getText()} are committed via
     * {@link Browser#imeCommitText}, and any remaining characters form the active composition string
     * sent via {@link Browser#imeSetComposition}.
     *
     * <p>For Swing to treat a non-text {@link JPanel} as an active IME client, two conditions must
     * both hold: {@link #getInputMethodRequests()} must return non-null and an
     * {@link InputMethodListener} must be registered.
     */
    private void installInputMethodForwarding() {
        enableInputMethods(true);
        addInputMethodListener(new InputMethodListener() {
            @Override
            public void inputMethodTextChanged(InputMethodEvent event) {
                handleInputMethodText(event);
            }

            @Override
            public void caretPositionChanged(InputMethodEvent event) {
                if (!composingText.isEmpty()) {
                    int caret = event.getCaret() == null ? composingText.length()
                            : event.getCaret().getInsertionIndex();
                    caret = Math.max(0, Math.min(caret, composingText.length()));
                    browser.imeSetComposition(composingText, composingUnderlines,
                            TextRange.NONE, new TextRange(caret, caret));
                }
                event.consume();
            }
        });
    }

    private void handleInputMethodText(InputMethodEvent event) {
        if (closed) {
            event.consume();
            return;
        }
        AttributedCharacterIterator text = event.getText();
        if (text == null) {
            // Composition cleared/cancelled by the IME (e.g., pressing Esc).
            browser.imeCancelComposition();
            composingText = "";
            composingUnderlines = List.of();
            event.consume();
            return;
        }

        int committedCount = event.getCommittedCharacterCount();
        StringBuilder committed = new StringBuilder();
        StringBuilder composing = new StringBuilder();
        int index = 0;
        for (char c = text.first(); c != AttributedCharacterIterator.DONE; c = text.next(), index++) {
            if (index < committedCount) {
                committed.append(c);
            } else {
                composing.append(c);
            }
        }

        // Order matters: commit finalized text first, then set any remaining preedit composition so
        // the commit does not overwrite the new preedit string.
        if (committed.length() > 0) {
            browser.imeCommitText(committed.toString(), TextRange.NONE, 0);
        }
        composingText = composing.toString();
        if (!composingText.isEmpty()) {
            List<CompositionUnderline> underlines = new ArrayList<>();
            int begin = text.getBeginIndex() + committedCount;
            int limit = text.getEndIndex();
            for (int position = begin; position < limit;) {
                text.setIndex(position);
                int next = Math.min(limit, text.getRunLimit(TextAttribute.INPUT_METHOD_HIGHLIGHT));
                Object highlight = text.getAttribute(TextAttribute.INPUT_METHOD_HIGHLIGHT);
                if (highlight instanceof Annotation annotation) {
                    highlight = annotation.getValue();
                }
                boolean selected = highlight instanceof InputMethodHighlight value && value.isSelected();
                underlines.add(CompositionUnderline.plain(position - begin, next - begin, selected));
                position = next;
            }
            composingUnderlines = List.copyOf(underlines);
            int offset = event.getCaret() == null ? composingText.length()
                    : event.getCaret().getInsertionIndex();
            offset = Math.max(0, Math.min(offset, composingText.length()));
            browser.imeSetComposition(composingText, composingUnderlines, TextRange.NONE,
                    new TextRange(offset, offset));
        } else {
            composingUnderlines = List.of();
            if (committed.length() == 0) {
                browser.imeCancelComposition();
            }
        }
        event.consume();
    }

    // ------------------------------------------------ InputMethodRequests

    /**
     * Returns the screen rectangle where the OS IME candidate window should anchor.
     *
     * <p>CEF reports caret bounds in viewport logical pixels via {@code OnImeCompositionRangeChanged};
     * this method maps those bounds to component logical coordinates (accounting for any transient
     * resize stretch) and offsets by {@link #getLocationOnScreen()}. Because both CEF bounds and
     * Swing screen coordinates use logical pixels (DIP), no {@code device_scale_factor}
     * multiplication is applied.
     */
    @Override
    public Rectangle getTextLocation(TextHitInfo offset) {
        Rectangle caret = caretInComponent();
        if (!isShowing()) {
            return caret;   // Component not yet showing on screen; fall back to component-relative bounds
        }
        Point origin = getLocationOnScreen();
        return new Rectangle(origin.x + caret.x, origin.y + caret.y, caret.width, caret.height);
    }

    /** Returns the caret rectangle in component logical coordinates, falling back to the top-left corner before the host reports bounds. */
    private Rectangle caretInComponent() {
        CompositionRange range = compositionRange;
        Rectangle caret = range == null ? null : range.caretBounds();
        if (caret == null) {
            return new Rectangle(0, 0, 1, 16);
        }
        return new Rectangle(fromRenderedLogicalX(caret.x), fromRenderedLogicalY(caret.y),
                Math.max(1, fromRenderedLogicalX(caret.x + caret.width) - fromRenderedLogicalX(caret.x)),
                Math.max(1, fromRenderedLogicalY(caret.y + caret.height) - fromRenderedLogicalY(caret.y)));
    }

    /**
     * Inverse of {@link #toRenderedLogicalX}: maps a rendered viewport logical X coordinate back to
     * component logical coordinates (1:1 except during the 100 ms resize debounce stretch).
     */
    private int fromRenderedLogicalX(int renderedX) {
        int componentWidth = getWidth();
        int renderedWidth = boundRegion.logicalWidth();
        if (componentWidth <= 0 || renderedWidth <= 0 || componentWidth == renderedWidth) {
            return renderedX;
        }
        return (int) Math.round((double) renderedX * componentWidth / renderedWidth);
    }

    /** Inverse of {@link #toRenderedLogicalY}; see {@link #fromRenderedLogicalX}. */
    private int fromRenderedLogicalY(int renderedY) {
        int componentHeight = getHeight();
        int renderedHeight = boundRegion.logicalHeight();
        if (componentHeight <= 0 || renderedHeight <= 0 || componentHeight == renderedHeight) {
            return renderedY;
        }
        return (int) Math.round((double) renderedY * componentHeight / renderedHeight);
    }

    @Override
    public InputMethodRequests getInputMethodRequests() {
        return this;
    }

    /**
     * Remaining {@link InputMethodRequests} query methods for surrounding committed text.
     *
     * <p>Because editable text lives asynchronously inside the out-of-process Chromium renderer
     * rather than in Java memory, synchronous IME reconversion queries return empty/null values.
     * Standard composition and candidate selection are unaffected.
     */
    @Override
    public int getInsertPositionOffset() {
        return 0;
    }

    @Override
    public int getCommittedTextLength() {
        return 0;
    }

    @Override
    public AttributedCharacterIterator getCommittedText(int beginIndex, int endIndex,
                                                        AttributedCharacterIterator.Attribute[] attributes) {
        return new AttributedString("").getIterator();
    }

    @Override
    public AttributedCharacterIterator getSelectedText(
            AttributedCharacterIterator.Attribute[] attributes) {
        return null;
    }

    @Override
    public AttributedCharacterIterator cancelLatestCommittedText(
            AttributedCharacterIterator.Attribute[] attributes) {
        return null;
    }

    @Override
    public TextHitInfo getLocationOffset(int x, int y) {
        return null;
    }

    private static MouseButton buttonOf(MouseEvent e) {
        return switch (e.getButton()) {
            case MouseEvent.BUTTON2 -> MouseButton.MIDDLE;
            case MouseEvent.BUTTON3 -> MouseButton.RIGHT;
            default -> MouseButton.LEFT;
        };
    }

    private static int modifiersOf(InputEvent e) {
        int modifiers = EventModifiers.NONE;
        if (e.isShiftDown()) {
            modifiers |= EventModifiers.SHIFT;
        }
        if (e.isControlDown()) {
            modifiers |= EventModifiers.CONTROL;
        }
        if (e.isAltDown()) {
            modifiers |= EventModifiers.ALT;
        }
        if (e.isMetaDown()) {
            modifiers |= EventModifiers.COMMAND;
        }
        int buttons = e.getModifiersEx();
        if ((buttons & InputEvent.BUTTON1_DOWN_MASK) != 0) {
            modifiers |= EventModifiers.LEFT_BUTTON_DOWN;
        }
        if ((buttons & InputEvent.BUTTON2_DOWN_MASK) != 0) {
            modifiers |= EventModifiers.MIDDLE_BUTTON_DOWN;
        }
        if ((buttons & InputEvent.BUTTON3_DOWN_MASK) != 0) {
            modifiers |= EventModifiers.RIGHT_BUTTON_DOWN;
        }
        return modifiers;
    }
}
