package io.vlinx.webview.compose

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragAndDropTransferAction
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.platform.LocalWindowInfo
import java.awt.datatransfer.DataFlavor
import java.awt.EventQueue
import java.awt.dnd.DropTargetDragEvent
import java.awt.dnd.DropTargetDropEvent
import java.nio.file.Path
import io.vlinx.webview.DragOperations
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalTextInputService
import androidx.compose.ui.text.input.TextInputService
import io.vlinx.webview.ime.CompositionRange
import java.util.function.Consumer
import java.util.concurrent.ConcurrentLinkedQueue
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.WindowScope
import io.vlinx.webview.Browser
import io.vlinx.webview.BrowserEvent
import io.vlinx.webview.EventModifiers
import io.vlinx.webview.FrameBuffer
import io.vlinx.webview.KeyEventKind
import io.vlinx.webview.KeyTranslation
import io.vlinx.webview.MouseButton
import io.vlinx.webview.NativeKeyCodes
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import java.awt.event.KeyEvent as AwtKeyEvent
import org.jetbrains.skia.Image as SkiaImage

/**
 * Renders a [Browser] inside a Compose Desktop layout and forwards pointer, keyboard, drag-and-drop,
 * and IME events back to the native host.
 *
 * Like the Swing, JavaFX, and SWT views, [BrowserView] polls shared memory for new frames,
 * negotiates viewport size and HiDPI scale changes with the host, and translates input events to
 * CEF conventions, with three Compose-specific design characteristics:
 *
 * ## 1. State-driven rendering via [BrowserViewState]
 *
 * Compose UI is a function of state rather than an imperative widget tree. Frame polling, resize
 * negotiation, and telemetry counters live in [BrowserViewState]; arriving frames mutate observable
 * Compose state to trigger recomposition automatically.
 *
 * ## 2. Two-step raster copy per frame
 *
 * Compose Desktop renders through Skia. Because Skiko's raster image factories copy from a JVM
 * `ByteArray` rather than wrapping an external `ByteBuffer` directly (unlike JavaFX `PixelBuffer`),
 * each frame copies from shared memory into a reusable `ByteArray` and then into an immutable Skia
 * raster image.
 *
 * ## 3. Physical pixel coordinates in Compose
 *
 * Compose Desktop reports layout sizes and pointer positions in **physical pixels** (2x logical size
 * on Retina displays), whereas CEF expects mouse coordinates in **logical pixels (DIP)** (unlike
 * Swing, JavaFX, and SWT, which already report logical coordinates). [BrowserViewState.toRenderedLogicalX]
 * converts directly using the ratio between the canvas's physical size and the rendered frame's
 * logical size.
 *
 * ## Input Method (IME)
 *
 * Preedit composition and committed text are forwarded through Compose's `TextInputService`, with
 * OS candidate window bounds computed from the host's reported caret rectangle.
 *
 * @param state View state holder; created automatically by default or passed explicitly to inspect
 *   frame and resize counters.
 */
@Suppress("DEPRECATION")
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun BrowserView(
    browser: Browser,
    modifier: Modifier = Modifier,
    state: BrowserViewState = rememberBrowserViewState(browser),
    ownerWindow: java.awt.Window? = state.defaultOwnerWindow,
) {
    require(state.belongsTo(browser)) { "BrowserViewState and Browser must belong to the same instance" }
    val attachment = remember { Any() }
    val density = LocalDensity.current.density
    val textInputService = LocalTextInputService.current
    val windowInfo = LocalWindowInfo.current
    LaunchedEffect(state, windowInfo.isWindowFocused) { state.onWindowFocusChanged(windowInfo.isWindowFocused) }
    val dropTarget = remember(state) {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) { state.onDragEntered(event) }
            override fun onMoved(event: DragAndDropEvent) { state.onDragMoved(event) }
            override fun onChanged(event: DragAndDropEvent) { state.onDragMoved(event) }
            override fun onExited(event: DragAndDropEvent) { state.cancelDrag() }
            override fun onEnded(event: DragAndDropEvent) { state.cancelDrag() }
            override fun onDrop(event: DragAndDropEvent): Boolean = state.onDrop(event)
        }
    }
    DisposableEffect(state, textInputService, ownerWindow) {
        state.attach(textInputService, ownerWindow, attachment)
        onDispose { state.detach(attachment) }
    }
    val focusRequester = remember { FocusRequester() }

    // Drive polling on Compose's frame clock in lockstep with UI refreshes; cancelled automatically on disposal.
    LaunchedEffect(state, density) {
        while (true) {
            withFrameNanos { state.tick(density) }
        }
    }

    Canvas(
        modifier
            .onSizeChanged { state.onSizeChanged(it) }
            .onGloballyPositioned { state.onLayoutPositionChanged(it, density) }
            .dragAndDropTarget({ event ->
                state.dragAndDropOptions.externalDragEnabled && runCatching { event.awtTransferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor) }.getOrDefault(false)
            }, dropTarget)
            .focusRequester(focusRequester)
            .onFocusChanged { state.onFocusChanged(it.isFocused) }
            .focusable()
            // Intercept in preview phase so Tab is consumed and forwarded to web page focus traversal
            // before Compose uses it to move focus out of the canvas during bubbling.
            .onPreviewKeyEvent { state.onKeyEvent(it) }
            .pointerHoverIcon(state.cursorIcon)
            .pointerInput(state) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type == PointerEventType.Press) focusRequester.requestFocus()
                        state.onPointerEvent(event)
                    }
                }
            },
    ) {
        state.draw(this)
    }
    DefaultDialogs(state.defaultCallbacks)
}

/** Remembers a [BrowserViewState] scoped to this composition and closes it on disposal or when [browser] changes. */
@Composable
fun rememberBrowserViewState(browser: Browser): BrowserViewState =
    rememberBrowserViewState(browser, ownerWindow = null)

/** Remembers a [BrowserViewState] and updates its default native owner window across recompositions. */
@Composable
fun rememberBrowserViewState(
    browser: Browser,
    ownerWindow: java.awt.Window?,
): BrowserViewState {
    val state = remember(browser) { BrowserViewState(browser, ownerWindow) }
    // The native window acts as presentation context; window updates do not recreate state for the same Browser.
    state.defaultOwnerWindow = ownerWindow
    DisposableEffect(state) { onDispose { state.close() } }
    return state
}

/** Renders a [BrowserView] backed by an existing [state] whose lifecycle is managed by the caller or [rememberBrowserViewState]. */
@Composable
fun BrowserView(state: BrowserViewState, modifier: Modifier = Modifier) {
    BrowserView(state.browser, modifier, state, ownerWindow = state.defaultOwnerWindow)
}

/** Displays [browser] inside the current native Compose [WindowScope], closing the view state when leaving composition. */
@Composable
fun WindowScope.BrowserView(browser: Browser, modifier: Modifier = Modifier) {
    val state = io.vlinx.webview.compose.rememberBrowserViewState(browser, window)
    io.vlinx.webview.compose.BrowserView(browser, modifier, state, ownerWindow = window)
}

/** Remembers a [BrowserViewState] bound to the current [WindowScope] native window. */
@Composable
fun WindowScope.rememberBrowserViewState(browser: Browser): BrowserViewState =
    io.vlinx.webview.compose.rememberBrowserViewState(browser, window)

/**
 * Backing state for [BrowserView]: handles shared-memory polling, viewport resize negotiation, and
 * input forwarding.
 *
 * UI callbacks and [tick] execute on the Compose UI / frame-clock thread, avoiding locks on the hot
 * path. Asynchronous host events arrive on a background thread and communicate via `@Volatile`
 * fields or [uiActions], mutating Compose state strictly on the UI thread.
 */
@OptIn(ExperimentalComposeUiApi::class)
class BrowserViewState private constructor(
    /** The [Browser] bound to this state; closing the state does not close the [Browser]. */
    val browser: Browser,
    ownerWindow: java.awt.Window?,
    private val resizeRequest: (Int, Int, Double) -> java.util.concurrent.CompletableFuture<Void>,
) : AutoCloseable {
    @JvmOverloads
    constructor(browser: Browser, ownerWindow: java.awt.Window? = null) :
        this(browser, ownerWindow, { width, height, scale -> browser.resize(width, height, scale) })

    // Package-internal constructor allowing lifecycle tests to control async resize completion timing.
    internal constructor(
        browser: Browser,
        resizeRequest: (Int, Int, Double) -> java.util.concurrent.CompletableFuture<Void>,
    ) : this(browser, null, resizeRequest)

    internal var defaultOwnerWindow: java.awt.Window? = ownerWindow
    private val browserListener = Consumer<BrowserEvent> { onBrowserEvent(it) }
    private val ime = ComposeIme(browser)
    private var textInputService: TextInputService? = null
    private var focused = false
    private var windowFocused = true
    private var currentDensity = 1f
    private var draggedFiles = emptyList<Path>()
    private var rootPosition = Offset.Zero
    @Volatile private var menuCoordinates: LayoutCoordinates? = null
    @Volatile private var menuInputComponent: java.awt.Component? = null
    @Volatile private var menuOwnerWindow: java.awt.Window? = null
    @Volatile private var closed = false
    @Volatile private var attached = true
    private var attachment: Any? = null
    private var closingRegistration: AutoCloseable? = null
    private val uiActions = ConcurrentLinkedQueue<() -> Unit>()
    @Volatile private var compositionRange: CompositionRange? = null
    internal val defaultCallbacks = DefaultCallbacks(browser) { uiActions.add(it) }
    private var dndOptions by mutableStateOf(io.vlinx.webview.compose.dnd.DragAndDropOptions())

    /**
     * Drag-and-drop configuration for this view (both enabled by default).
     * `dragAndDropEnabled` controls in-page HTML5 drag-and-drop, while `externalDragEnabled`
     * controls dragging files in from external applications. Takes effect on attachment and
     * updates immediately when modified while attached.
     */
    var dragAndDropOptions: io.vlinx.webview.compose.dnd.DragAndDropOptions
        get() = dndOptions
        set(value) {
            dndOptions = value
            if (attachment != null) applyDragAndDrop()
        }

    private fun applyDragAndDrop() {
        if (browser.isAlive) browser.setDragAndDropEnabled(dndOptions.dragAndDropEnabled)
    }

    internal fun belongsTo(candidate: Browser): Boolean = browser === candidate
    internal val isClosed: Boolean get() = closed

    internal fun attach(service: TextInputService?, owner: java.awt.Window?, view: Any) {
        check(!closed) { "BrowserViewState is already closed" }
        check(attachment == null) { "BrowserViewState cannot be attached to multiple components simultaneously" }
        attachment = view
        textInputService = service
        menuOwnerWindow = owner
        defaultCallbacks.attach(owner)
        applyDragAndDrop()
        if (!attached) {
            attached = true
            browser.addListener(browserListener)
        }
        if (focused && windowFocused) ime.start(service)
    }

    internal fun detach(view: Any) {
        if (attachment !== view) return
        releaseAttachment()
    }

    private fun releaseAttachment() {
        resizeRequestGeneration++
        desiredLogicalWidth = -1
        desiredLogicalHeight = -1
        negotiatedLogicalWidth = -1
        negotiatedLogicalHeight = -1
        negotiateAt = 0L
        defaultCallbacks.close()
        cancelDrag()
        ime.stop()
        focused = false
        textInputService = null
        menuCoordinates = null
        menuInputComponent = null
        menuOwnerWindow = null
        attached = false
        attachment = null
        browser.removeListener(browserListener)
        uiActions.clear()
        if (browser.isAlive) browser.setFocus(false)
    }

    /** Completes once default callbacks have been registered with the host; do not block on this on the Compose UI thread. */
    fun defaultHandlersReady(): java.util.concurrent.CompletableFuture<Void> = defaultCallbacks.ready

    /** Releases view state resources on the Compose UI thread; caller retains ownership of [browser]. */
    override fun close() {
        if (closed) return
        closed = true
        try {
            releaseAttachment()
        } finally {
            closingRegistration?.close()
            closingRegistration = null
            releaseOwnership(browser, this)
            image = null
            popupImage = null
            surface.dispose()
            pending?.dispose()
            popup?.dispose()
            pending = null
            popup = null
            compositionRange = null
            defaultOwnerWindow = null
        }
    }

    internal fun onPositionChanged(position: Offset, density: Float) {
        rootPosition = position
        currentDensity = density
        locateInput()
    }

    internal fun onLayoutPositionChanged(coordinates: LayoutCoordinates, density: Float) {
        menuCoordinates = coordinates
        onPositionChanged(coordinates.positionInRoot(), density)
    }

    private fun contextMenuAnchor(): java.awt.Component? = menuInputComponent ?: menuOwnerWindow

    private fun contextMenuPoint(point: io.vlinx.webview.ui.Point): java.awt.Point? {
        val coordinates = menuCoordinates ?: return null
        val anchor = contextMenuAnchor() ?: return null
        if (!coordinates.isAttached || !anchor.isShowing) return null
        val screen = coordinates.localToScreen(Offset(
            fromRenderedLogicalX(point.x()).toFloat(), fromRenderedLogicalY(point.y()).toFloat()))
        if (!screen.x.isFinite() || !screen.y.isFinite()) return null
        // Compose 1.7.3 screen offsets scale by the hosting AWT container's defaultTransform.scaleX, independent of LocalDensity overrides.
        val scale = anchor.graphicsConfiguration?.defaultTransform?.scaleX?.toFloat() ?: return null
        if (!scale.isFinite() || scale <= 0f) return null
        val location = java.awt.Point(Math.round(screen.x / scale), Math.round(screen.y / scale))
        javax.swing.SwingUtilities.convertPointFromScreen(location, anchor)
        return location
    }

    private fun locateInput() {
        val caret = compositionRange?.caretBounds() ?: java.awt.Rectangle(0, 0, 1, 16)
        val left = rootPosition.x + fromRenderedLogicalX(caret.x)
        val top = rootPosition.y + fromRenderedLogicalY(caret.y)
        val right = rootPosition.x + fromRenderedLogicalX(caret.x + caret.width)
        val bottom = rootPosition.y + fromRenderedLogicalY(caret.y + caret.height)
        ime.locate(Rect(left, top, maxOf(left + 1, right), maxOf(top + 1, bottom)))
    }

    private companion object {
        private val owners = WeakHashMap<Browser, WeakReference<BrowserViewState>>()

        @Synchronized
        fun claimOwnership(browser: Browser, state: BrowserViewState) {
            check(browser.isAlive) { "Cannot create BrowserViewState for a closed Browser" }
            // Single-owner state error wording.
            check(owners[browser]?.get() == null) {
                "The `Browser` instance is already used by another state instance.  " +
                    "Use another browser instance or close the state that is using this one."
            }
            owners[browser] = WeakReference(state)
        }

        @Synchronized
        fun releaseOwnership(browser: Browser, state: BrowserViewState) {
            if (owners[browser]?.get() === state) owners.remove(browser)
        }

        /**
         * Resize debounce interval in milliseconds, matching the Swing, JavaFX, and SWT views.
         *
         * Dragging a window border produces bursts of intermediate size updates; waiting 100 ms
         * before renegotiating avoids thrashing shared-memory allocations and CEF relayouts while
         * stretching the last rendered frame in the interim.
         */
        const val RESIZE_DEBOUNCE_MILLIS = 100L

        /**
         * Pixels scrolled per mouse wheel notch.
         *
         * Compose's `scrollDelta.y` reports wheel notches (positive downward, like Swing's
         * `getWheelRotation`), whereas Chromium expects pixel deltas with positive upward.
         */
        const val PIXELS_PER_NOTCH = 40f

        /** Maximum interval in milliseconds between consecutive presses counted as a multi-click. */
        const val MULTI_CLICK_MILLIS = 500L
    }

    /** Currently displayed frame surface and its backing shared-memory region. */
    private var surface = Surface(browser.frameBuffer())

    /**
     * Newly negotiated shared-memory region awaiting its first rendered frame.
     *
     * While non-null, [draw] keeps stretching the previous frame from [surface] until [pending]
     * produces its first frame, preventing blank flashes across resize transitions.
     */
    private var pending: Surface? = null

    /** Overlay surface for `<select>` and other CEF popup widgets rendered into a separate buffer. */
    private var popup: Surface? = null
    private var popupRegion: FrameBuffer? = null
    private var popupHasFrame = false

    /** Current main-frame bitmap; mutating triggers Canvas recomposition and redraw. */
    private var image by mutableStateOf<ImageBitmap?>(null)
    private var popupImage by mutableStateOf<ImageBitmap?>(null)

    /** Current pointer cursor icon updated when the host reports a cursor change. */
    var cursorIcon by mutableStateOf(PointerIcon.Default)
        private set

    /** Physical pixel dimensions occupied by the Canvas in the Compose layout. */
    private var canvasSize = IntSize.Zero

    /** Target logical dimensions and scale measured from layout; triggers renegotiation when changed. */
    private var desiredLogicalWidth = surface.region.logicalWidth()
    private var desiredLogicalHeight = surface.region.logicalHeight()
    private var desiredScale = surface.region.scaleFactor()
    private var negotiatedLogicalWidth = desiredLogicalWidth
    private var negotiatedLogicalHeight = desiredLogicalHeight
    private var negotiatedScale = desiredScale
    private var resizeRequestGeneration = 0L

    /** Epoch timestamp (ms) when debounced resize negotiation becomes due, or 0 when idle. */
    private var negotiateAt = 0L

    /** Most recently pressed key translation, used to supply native key codes to subsequent CHAR events. */
    private var lastPressed: KeyTranslation? = null

    /** Mouse button from the most recent press event, retained as fallback on release. */
    private var lastButton = MouseButton.LEFT
    private var lastPressAt = 0L
    private var clickCount = 0

    var framesDisplayed = 0L
        private set
    var resizeNegotiations = 0L
        private set
    var negotiationFailures = 0L
        private set

    init {
        claimOwnership(browser, this)
        try {
            defaultCallbacks.configureContextMenu(::contextMenuAnchor, ::contextMenuPoint)
            browser.addListener(browserListener)
            val registration = browser.onClosing { EventQueue.invokeLater { close() } }
            closingRegistration = registration
            // Construction may occur off the EDT; ensure an early close notification leaves no dangling registration.
            if (closed) {
                registration.close()
                closingRegistration = null
            }
        } catch (error: RuntimeException) {
            browser.removeListener(browserListener)
            releaseOwnership(browser, this)
            throw error
        }
    }

    /** Returns true when the active rendered frame's logical size matches the desired component size (no transitional stretching). */
    fun sizeSettled(): Boolean =
        surface.region.logicalWidth() == desiredLogicalWidth &&
            surface.region.logicalHeight() == desiredLogicalHeight

    /** Scale factor of the currently displayed frame (e.g. 1.0 on standard displays, 2.0 on Retina). */
    fun renderedScaleFactor(): Double = surface.region.scaleFactor()

    // ---------------------------------------------------------------- Frame polling and region switching

    /** Runs once per Compose frame tick. */
    internal fun tick(density: Float) {
        if (closed || !attached || !browser.isAlive) return
        currentDensity = density
        while (true) {
            val action = uiActions.poll() ?: break
            action()
        }
        locateInput()
        scheduleNegotiation(density)
        runNegotiationIfDue()

        val current = browser.frameBuffer()
        if (current !== surface.region && current !== pending?.region) {
            pending = Surface(current)
        }

        val waiting = pending
        if (waiting != null) {
            // Keep displaying the previous frame until the newly negotiated region produces its first frame.
            val next = waiting.poll()
            if (next != null) {
                surface = waiting
                pending = null
                image = next
                framesDisplayed++
            }
            return
        }

        surface.poll()?.let {
            image = it
            framesDisplayed++
        }
        pollPopup()
    }

    /**
     * Polls the popup overlay buffer, recreating its [Surface] whenever the backing region changes.
     *
     * Unlike the main frame, stale popup images are discarded immediately when the popup region
     * changes so content from a previous dropdown never flashes over a newly opened popup.
     */
    private fun pollPopup() {
        val layer = browser.popup()
        val region = layer.frames()
        if (region !== popupRegion) {
            popupRegion = region
            popupHasFrame = false
            popup = region?.let { Surface(it) }
            popupImage = null
        }
        popup?.poll()?.let {
            popupHasFrame = true
            popupImage = it
        }
    }

    // ---------------------------------------------------------------- Rendering

    /**
     * Draws the main browser frame across the canvas and composites any active popup overlay on top.
     *
     * Both the raster [ImageBitmap] and [DrawScope.size] are in **physical pixels**, mapping 1:1 at
     * steady state for crisp HiDPI text rendering (stretching only during the 100 ms resize debounce
     * window).
     *
     * Popup overlays must be composited separately because Chromium renders widgets such as `<select>`
     * dropdowns into an independent popup layer outside the main frame buffer.
     */
    internal fun draw(scope: DrawScope) {
        val current = image ?: return
        val width = scope.size.width.toInt()
        val height = scope.size.height.toInt()
        if (width <= 0 || height <= 0) {
            return
        }
        scope.drawImage(current, dstSize = IntSize(width, height))

        val layer = browser.popup()
        val overlay = popupImage
        if (!layer.readyToPaint() || overlay == null || !popupHasFrame) {
            return
        }
        val bounds = layer.bounds()
        val left = fromRenderedLogicalX(bounds.x)
        val top = fromRenderedLogicalY(bounds.y)
        val right = fromRenderedLogicalX(bounds.x + bounds.width)
        val bottom = fromRenderedLogicalY(bounds.y + bounds.height)
        scope.drawImage(
            overlay,
            dstOffset = IntOffset(left, top),
            dstSize = IntSize(maxOf(1, right - left), maxOf(1, bottom - top)),
        )
    }

    // ---------------------------------------------------------------- Size and scale negotiation

    internal fun onSizeChanged(size: IntSize) {
        canvasSize = size
    }

    /**
     * Measures current logical viewport dimensions and scale, pushing out the debounce deadline
     * whenever either changes (including monitor DPI transitions via Compose `Density`).
     */
    private fun scheduleNegotiation(density: Float) {
        if (canvasSize.width <= 0 || canvasSize.height <= 0) {
            return
        }
        // Convert Compose physical pixels back to logical pixels expected by CEF viewport sizing.
        val width = maxOf(1, Math.round(canvasSize.width / density))
        val height = maxOf(1, Math.round(canvasSize.height / density))
        val scale = density.toDouble()
        if (width == desiredLogicalWidth && height == desiredLogicalHeight && scale == desiredScale) {
            return
        }
        desiredLogicalWidth = width
        desiredLogicalHeight = height
        desiredScale = scale
        negotiateAt = System.currentTimeMillis() + RESIZE_DEBOUNCE_MILLIS
    }

    /** Sends a resize negotiation request to the host once the debounce deadline elapses. */
    private fun runNegotiationIfDue() {
        if (negotiateAt == 0L || System.currentTimeMillis() < negotiateAt) {
            return
        }
        negotiateAt = 0L
        if (desiredLogicalWidth == negotiatedLogicalWidth &&
            desiredLogicalHeight == negotiatedLogicalHeight &&
            desiredScale == negotiatedScale
        ) {
            return
        }
        val width = desiredLogicalWidth
        val height = desiredLogicalHeight
        val scale = desiredScale
        negotiatedLogicalWidth = width
        negotiatedLogicalHeight = height
        negotiatedScale = scale
        resizeNegotiations++
        val generation = ++resizeRequestGeneration
        resizeRequest(width, height, scale).whenComplete { _, error ->
            if (error != null) {
                uiActions.add { onNegotiationFailed(generation, width, height, scale, error) }
            }
        }
    }

    /**
     * Clears negotiated state and schedules a retry when an async resize request fails.
     *
     * Early negotiations right after window creation can arrive before the host browser instance is
     * ready; resetting `negotiatedLogicalWidth`/`Height` ensures the view retries rather than getting
     * stuck at stale initial dimensions or 1x scaling on Retina displays.
     */
    private fun onNegotiationFailed(generation: Long, width: Int, height: Int, scale: Double, error: Throwable) {
        if (closed || !attached || generation != resizeRequestGeneration) return
        if (negotiatedLogicalWidth != width ||
            negotiatedLogicalHeight != height ||
            negotiatedScale != scale
        ) {
            return // Superseded by a newer resize negotiation
        }
        negotiationFailures++
        negotiatedLogicalWidth = -1
        negotiatedLogicalHeight = -1
        if (!browser.isAlive) {
            return // Host has exited; no point retrying
        }
        System.err.println("[vlx-webview] Resize negotiation failed, retrying later: $error")
        negotiateAt = System.currentTimeMillis() + RESIZE_DEBOUNCE_MILLIS
    }

    // ---------------------------------------------------------------- Input forwarding and coordinate conversion

    /**
     * Converts a canvas physical-pixel X coordinate into the rendered frame's logical-pixel (DIP) space.
     *
     * Using the ratio `logicalWidth / canvasSize.width` accounts for both HiDPI scale factor and any
     * temporary stretching during the 100 ms resize debounce window in a single step.
     */
    private fun toRenderedLogicalX(x: Float): Int {
        val width = canvasSize.width
        return if (width <= 0) 0 else Math.round(x * surface.region.logicalWidth() / width)
    }

    private fun toRenderedLogicalY(y: Float): Int {
        val height = canvasSize.height
        return if (height <= 0) 0 else Math.round(y * surface.region.logicalHeight() / height)
    }

    /** Inverse conversion from page logical pixels to canvas physical pixels (used for popup bounds and caret positioning). */
    private fun fromRenderedLogicalX(x: Int): Int {
        val rendered = surface.region.logicalWidth()
        return if (rendered <= 0) x else Math.round(x.toFloat() * canvasSize.width / rendered)
    }

    private fun fromRenderedLogicalY(y: Int): Int {
        val rendered = surface.region.logicalHeight()
        return if (rendered <= 0) y else Math.round(y.toFloat() * canvasSize.height / rendered)
    }

    internal fun onPointerEvent(event: PointerEvent) {
        if (closed || !attached) return
        event.awtEventOrNull?.component?.let { menuInputComponent = it }
        val change = event.changes.firstOrNull() ?: return
        val x = toRenderedLogicalX(change.position.x)
        val y = toRenderedLogicalY(change.position.y)
        val modifiers = ComposeInput.modifiersOf(event)
        when (event.type) {
            PointerEventType.Enter -> browser.sendMouseEnter(x, y, modifiers)
            PointerEventType.Exit -> browser.sendMouseLeave(x, y, modifiers)
            PointerEventType.Move -> browser.sendMouseMove(x, y, modifiers)

            PointerEventType.Press -> {
                lastButton = ComposeInput.buttonOf(event)
                val now = System.currentTimeMillis()
                clickCount = if (now - lastPressAt <= MULTI_CLICK_MILLIS) clickCount + 1 else 1
                lastPressAt = now
                // Send mouse-move before press so Chromium updates hover target before dispatching mousedown.
                browser.sendMouseMove(x, y, modifiers)
                browser.sendMousePress(x, y, lastButton, clickCount, modifiers)
            }

            PointerEventType.Release ->
                browser.sendMouseRelease(x, y, ComposeInput.changedButtonOf(event) ?: lastButton,
                    maxOf(1, clickCount), modifiers)

            PointerEventType.Scroll -> {
                val delta = Math.round(-change.scrollDelta.y * PIXELS_PER_NOTCH)
                val deltaX = Math.round(-change.scrollDelta.x * PIXELS_PER_NOTCH)
                browser.sendMouseWheel(x, y, deltaX, delta, modifiers)
            }
        }
    }

    /**
     * Forwards focus changes to CEF. Mandatory for keyboard input in off-screen rendering mode:
     * without an OS child window, CEF assumes it is unfocused and silently drops key events unless
     * `setFocus(true)` has been called.
     */
    internal fun onFocusChanged(focused: Boolean) {
        if (closed || !attached) return
        this.focused = focused
        applyFocus()
    }

    internal fun onWindowFocusChanged(focused: Boolean) {
        windowFocused = focused
        if (!closed && attached) applyFocus()
    }

    private fun applyFocus() {
        val active = focused && windowFocused
        if (active) ime.start(textInputService) else ime.stop()
        if (browser.isAlive) browser.setFocus(active)
    }

    private fun dragPoint(event: DragAndDropEvent): Offset? {
        val point = when (val native = event.nativeEvent) {
            is DropTargetDragEvent -> native.location
            is DropTargetDropEvent -> native.location
            else -> return null
        }
        // Public AWT DnD events report logical pixels, whereas Compose rootPosition is in physical pixels.
        return Offset(point.x * currentDensity - rootPosition.x,
            point.y * currentDensity - rootPosition.y)
    }

    internal fun onDragEntered(event: DragAndDropEvent) {
        if (closed || !attached || !browser.isAlive || event.action != DragAndDropTransferAction.Copy) {
            cancelDrag()
            return
        }
        val point = dragPoint(event) ?: run {
            cancelDrag()
            return
        }
        val files = runCatching {
            @Suppress("UNCHECKED_CAST")
            (event.awtTransferable.getTransferData(DataFlavor.javaFileListFlavor) as List<java.io.File>)
                .map { it.toPath() }
        }.getOrDefault(emptyList())
        if (files.isEmpty()) {
            cancelDrag()
            return
        }
        if (files != draggedFiles) {
            cancelDrag()
            draggedFiles = files
            browser.dragEnter(files, toRenderedLogicalX(point.x), toRenderedLogicalY(point.y),
                0, DragOperations.COPY)
        }
    }

    internal fun onDragMoved(event: DragAndDropEvent) {
        onDragEntered(event)
        val point = dragPoint(event) ?: run {
            cancelDrag()
            return
        }
        if (draggedFiles.isNotEmpty() && attached && browser.isAlive) {
            browser.dragOver(toRenderedLogicalX(point.x), toRenderedLogicalY(point.y), 0, DragOperations.COPY)
        }
    }

    internal fun onDrop(event: DragAndDropEvent): Boolean {
        if (closed || !attached || !browser.isAlive || event.action != DragAndDropTransferAction.Copy) {
            cancelDrag()
            return false
        }
        onDragEntered(event)
        val point = dragPoint(event) ?: run {
            cancelDrag()
            return false
        }
        if (draggedFiles.isEmpty()) return false
        browser.dragDrop(toRenderedLogicalX(point.x), toRenderedLogicalY(point.y), 0)
        draggedFiles = emptyList()
        return true
    }

    internal fun cancelDrag() {
        if (draggedFiles.isNotEmpty() && browser.isAlive) browser.dragLeave()
        draggedFiles = emptyList()
    }

    /**
     * Forwards keyboard events to CEF as `RAW_KEY_DOWN`, `CHAR`, and `KEY_UP`.
     *
     * Physical key press/release events are translated via [KeyTranslation], while printable
     * characters are emitted exclusively from AWT `KEY_TYPED` events (surfaced by Compose Desktop
     * as [KeyEventType.Unknown] with a valid UTF-16 code point) to avoid duplicate characters and
     * preserve keyboard layout semantics. Ordinary characters are suppressed while IME preedit
     * composition is active.
     *
     * Because Compose Desktop's `Key.nativeKeyCode` directly exposes the AWT virtual key code,
     * [KeyTranslation] in `vlx-webview-core` can be reused without a separate keymap table.
     *
     * @return true if the event was consumed and should not propagate further
     */
    internal fun onKeyEvent(event: KeyEvent): Boolean {
        if (closed || !attached) return false
        event.awtEventOrNull?.component?.let { menuInputComponent = it }
        val character = event.utf16CodePoint.toChar()
        // Compose Desktop maps AWT KEY_TYPED to KeyEventType.Unknown while preserving utf16CodePoint.
        if (event.type == KeyEventType.Unknown) {
            if (!ime.composing) sendCharIfPrintable(character, ComposeInput.modifiersOf(event))
            return character.code != 0 && character != AwtKeyEvent.CHAR_UNDEFINED
        }
        val modifiers = ComposeInput.modifiersOf(event)
        when (event.type) {
            KeyEventType.KeyDown -> {
                val key = KeyTranslation.ofKeyCode(event.key.nativeKeyCode, character)
                lastPressed = key
                browser.sendKey(
                    KeyEventKind.RAW_KEY_DOWN, key.windowsKeyCode(), key.nativeKeyCode(),
                    modifiers, key.character(), key.unmodifiedCharacter(),
                )
            }

            KeyEventType.KeyUp -> {
                val key = KeyTranslation.ofKeyCode(event.key.nativeKeyCode, character)
                browser.sendKey(
                    KeyEventKind.KEY_UP, key.windowsKeyCode(), key.nativeKeyCode(),
                    modifiers, key.character(), key.unmodifiedCharacter(),
                )
            }

            // Pass non-key/char events up to parent handlers.
            else -> return false
        }
        return true
    }

    /**
     * Sends a `CHAR` event when a keystroke produces a printable character.
     *
     * Skipped when:
     * - The character is `0` or `CHAR_UNDEFINED` (pure function or modifier keys).
     * - `Command` or `Ctrl` is held (shortcut commands are triggered by `RAW_KEY_DOWN`; emitting a
     *   `CHAR` alongside `Cmd+C` would type `'c'` into focused inputs while copying).
     */
    private fun sendCharIfPrintable(character: Char, modifiers: Int) {
        if (character.code == 0 || character == AwtKeyEvent.CHAR_UNDEFINED) {
            return
        }
        if (modifiers and (EventModifiers.COMMAND or EventModifiers.CONTROL) != 0) {
            return
        }
        // Normalize '\n' to '\r', which Chromium expects to trigger newline insertion in <textarea>.
        val fixed = if (character == '\n') '\r' else character
        // Per CEF convention, CHAR events store the UTF-16 character code in windowsKeyCode.
        val nativeKeyCode = lastPressed?.nativeKeyCode() ?: NativeKeyCodes.UNKNOWN
        browser.sendKey(KeyEventKind.CHAR, fixed.code, nativeKeyCode, modifiers, fixed, fixed)
    }

    // ---------------------------------------------------------------- Asynchronous host events

    /**
     * Handles events arriving on the Browser event thread by updating volatile state or queuing UI
     * actions for the next Compose frame tick.
     */
    private fun onBrowserEvent(event: BrowserEvent) {
        if (closed || !attached) return
        when (event) {
            is BrowserEvent.CursorChanged -> uiActions.add {
                cursorIcon = ComposeCursors.of(event.cursor())
            }
            is BrowserEvent.ImeCompositionRangeChanged -> compositionRange = event.range()
            else -> Unit
        }
    }

    // ---------------------------------------------------------------- Frame surface

    /**
     * Pairs a shared-memory [FrameBuffer] region with a reusable staging `ByteArray`.
     *
     * The `ByteArray` is allocated once per region, while a new immutable [SkiaImage] is constructed
     * whenever [poll] detects a new frame.
     */
    private class Surface(val region: FrameBuffer) {

        private var bytes = ByteArray(region.width() * region.height() * 4)

        fun dispose() { bytes = ByteArray(0) }

        /**
         * Shared-memory frames use premultiplied BGRA byte order, matching [ColorType.BGRA_8888]
         * and [ColorAlphaType.PREMUL] for both the main view and popup overlays.
         */
        private val info = ImageInfo(
            region.width(), region.height(), ColorType.BGRA_8888, ColorAlphaType.PREMUL,
        )

        /** Polls the shared-memory region and returns a new [ImageBitmap] if a fresh frame arrived, or null otherwise. */
        fun poll(): ImageBitmap? {
            if (!region.poll(bytes)) {
                return null
            }
            return SkiaImage.makeRaster(info, bytes, region.width() * 4).use { it.toComposeImageBitmap() }
        }
    }
}
