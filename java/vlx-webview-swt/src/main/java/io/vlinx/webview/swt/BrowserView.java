package io.vlinx.webview.swt;

import io.vlinx.webview.Browser;
import io.vlinx.webview.MacSurfaceLayer;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.UnsupportedRenderingModeException;
import java.util.Objects;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Composite;

/**
 * Displays a Browser in a Composite. Create and use it on its Display thread.
 * Disposing the view releases the rendering child's resources, leaving the
 * caller responsible for the Browser's lifetime.
 *
 * <p>Off-screen browsers use {@link BrowserCanvas} to paint frames and forward input; windowed
 * ({@code HARDWARE_ACCELERATED}) browsers embed Chromium's native window via {@link WindowedSurface} on Windows and
 * Linux, whereas on macOS (where cross-process native view embedding is unavailable) {@link BrowserCanvas} still
 * handles input while {@link MacSurfaceLayer} displays GPU textures shared by the host directly through the system
 * compositor.
 */
public final class BrowserView extends Composite {
    /** Child widget in off-screen mode (and on macOS); {@code null} in windowed mode on Windows/Linux. */
    private final BrowserCanvas canvas;
    /** Child widget in windowed mode on Windows/Linux; {@code null} in off-screen mode or on macOS. */
    private final WindowedSurface windowed;
    private AutoCloseable closingRegistration;
    private static final boolean MAC = "cocoa".equals(SWT.getPlatform());
    /** Size most recently set via setSize/setBounds, returned by computeSize (matching JxBrowser). */
    private int width;
    private int height;

    private BrowserView(Composite parent, Browser browser) {
        super(parent, SWT.NONE);
        setLayout(new FillLayout());
        if (Objects.requireNonNull(browser).renderingMode() == RenderingMode.HARDWARE_ACCELERATED && !MAC) {
            canvas = null;
            windowed = new WindowedSurface(this, browser);
        } else {
            canvas = new BrowserCanvas(this, browser);
            windowed = null;
        }
        addListener(SWT.Dispose, event -> unregisterClosing());
        var display = getDisplay();
        closingRegistration = browser.onClosing(() -> {
            if (!display.isDisposed()) display.asyncExec(() -> {
                if (!isDisposed()) dispose();
            });
        });
        if (canvas != null) canvas.start();
        else windowed.start();
        if (MAC && browser.renderingMode() == RenderingMode.HARDWARE_ACCELERATED) attachLayer(canvas, browser);
    }

    /** macOS hardware-accelerated mode: attaches a surface layer to the canvas's NSView and closes it on disposal. */
    private static void attachLayer(BrowserCanvas canvas, Browser browser) {
        MacSurfaceLayer layer = MacSurfaceLayer.attach(browser, cocoaView(canvas));
        layer.attached().exceptionally(error -> {
            java.util.logging.Logger.getLogger(BrowserView.class.getName())
                    .log(java.util.logging.Level.WARNING, "Host did not start delivering frames", error);
            return null;
        });
        canvas.setData(MacSurfaceLayer.class.getName(), layer);
        canvas.addListener(SWT.Dispose, event -> layer.close());
    }

    /** Returns the NSView pointer of an SWT Cocoa control via reflection ({@code control.view.id}), absent on other platforms. */
    private static long cocoaView(org.eclipse.swt.widgets.Control control) {
        try {
            Object view = org.eclipse.swt.widgets.Control.class.getField("view").get(control);
            return view.getClass().getField("id").getLong(view);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Unable to obtain NSView from this version of SWT", error);
        }
    }

    public static BrowserView newInstance(Composite parent, Browser browser) {
        return new BrowserView(Objects.requireNonNull(parent), Objects.requireNonNull(browser));
    }

    public Browser getBrowser() { checkWidget(); return canvas != null ? canvas.getBrowser() : windowed.getBrowser(); }

    /**
     * Drag-and-drop control. In windowed mode on Windows and Linux, drag-and-drop is handled directly by Chromium's
     * native window and is not accessible here.
     *
     * @throws UnsupportedRenderingModeException in hardware-accelerated windowed mode on Windows/Linux
     */
    public DragAndDrop dragAndDrop() {
        checkWidget();
        if (canvas == null) throw new UnsupportedRenderingModeException(RenderingMode.HARDWARE_ACCELERATED);
        return canvas.dragAndDrop();
    }

    @Override
    public Point computeSize(int wHint, int hHint, boolean changed) {
        checkWidget();
        return new Point(width, height);
    }

    @Override
    public void setSize(int width, int height) {
        super.setSize(width, height);
        this.width = width;
        this.height = height;
        layout();
    }

    @Override
    public void setBounds(int x, int y, int width, int height) {
        super.setBounds(x, y, width, height);
        this.width = width;
        this.height = height;
        layout();
    }

    @Override
    public void setBounds(Rectangle bounds) {
        super.setBounds(bounds);
        this.width = bounds.width;
        this.height = bounds.height;
        layout();
    }

    @Override
    public void setVisible(boolean visible) {
        super.setVisible(visible);
        Composite child = canvas != null ? canvas : windowed;
        if (child != null && !child.isDisposed()) {
            child.setVisible(visible);
            // Notify the engine as well: pause rendering when hidden and update document.visibilityState to "hidden".
            Browser browser = getBrowser();
            if (browser.isAlive()) browser.setHidden(!visible).exceptionally(error -> null);
        }
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        Composite child = canvas != null ? canvas : windowed;
        if (child != null && !child.isDisposed()) child.setEnabled(enabled);
    }

    @Override
    public boolean setFocus() { checkWidget(); return canvas != null ? canvas.setFocus() : windowed.setFocus(); }

    @Override
    public boolean forceFocus() { checkWidget(); return canvas != null ? canvas.forceFocus() : windowed.forceFocus(); }

    private void unregisterClosing() {
        AutoCloseable registration = closingRegistration;
        closingRegistration = null;
        if (registration != null) {
            try { registration.close(); }
            catch (Exception error) { throw new IllegalStateException("Unregistering Browser close listener", error); }
        }
    }
}
