package io.vlinx.webview.swt;

import io.vlinx.webview.Browser;
import io.vlinx.webview.protocol.UiAwareFuture;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;

/**
 * Windowed rendering surface ({@code RenderingMode.HARDWARE_ACCELERATED}) for Windows and Linux (X11):
 * embeds Chromium's native child window inside this {@link Composite}'s native window so Chromium
 * renders directly and receives mouse, keyboard, and IME input natively. This control manages
 * attachment, detachment, resizing, and focus handoff.
 *
 * <p>On Linux, GTK is unaware when keyboard focus enters a foreign X11 child window: when the user
 * clicks the web page, this control claims SWT focus so subsequent clicks on sibling SWT widgets
 * trigger {@code FocusOut}, allowing the host to return X11 input focus to the Java window.
 */
final class WindowedSurface extends Composite {
    private static final Logger LOG = Logger.getLogger(WindowedSurface.class.getName());
    /** Maximum wait for the host to reparent the browser window before disposal proceeds anyway. */
    private static final long DETACH_TIMEOUT_MILLIS = 2000;
    /** Displays that already have a registered UI message pump (once per Display). */
    private static final Set<Display> PUMPED = ConcurrentHashMap.newKeySet();

    private static final boolean GTK = "gtk".equals(SWT.getPlatform());

    private final Browser browser;
    /** Default UI presenters for JS dialogs, downloads, file choosers, and context menus, matching BrowserCanvas. */
    private final DefaultCallbacks defaultCallbacks;

    WindowedSurface(Composite parent, Browser browser) {
        // Chromium's child window covers the entire surface; suppress SWT background erase to reduce resize flicker.
        super(parent, SWT.NO_BACKGROUND);
        this.browser = browser;
        registerPump(getDisplay());
        defaultCallbacks = new DefaultCallbacks(browser, getDisplay(), this::getShell);
        // Host coordinates are logical page coordinates; since the native child fills this control, convert via toDisplay.
        defaultCallbacks.configureContextMenu(this, point -> toDisplay(point.x(), point.y()));
        addListener(SWT.Resize, event -> resizeBrowser());
        addListener(SWT.FocusIn, event -> {
            if (browser.isAlive()) browser.setFocus(true).exceptionally(error -> null);
        });
        io.vlinx.webview.event.Subscription focusGained = null;
        if (GTK) {
            addListener(SWT.FocusOut, event -> {
                if (browser.isAlive()) browser.setFocus(false).exceptionally(error -> null);
            });
            // When the user clicks the web page, GTK does not notice and SWT focus stays on the previous control.
            Display display = getDisplay();
            focusGained = browser.on(io.vlinx.webview.browser.event.FocusGained.class, event -> {
                if (!display.isDisposed()) display.asyncExec(() -> {
                    if (!isDisposed() && !isFocusControl()) forceFocus();
                });
            });
        }
        io.vlinx.webview.event.Subscription subscription = focusGained;
        addListener(SWT.Dispose, event -> {
            if (subscription != null) subscription.unsubscribe();
            detach();
            defaultCallbacks.close();
        });
    }

    Browser getBrowser() {
        return browser;
    }

    /** Attaches the native browser window into this control (queued on the host if browser creation is still in progress). */
    void start() {
        browser.attachWindow(nativeHandle(this)).exceptionally(error -> {
            LOG.log(Level.WARNING, "Failed to attach native browser window", error);
            return null;
        });
        resizeBrowser();
    }

    private void resizeBrowser() {
        if (isDisposed() || !browser.isAlive()) return;
        var size = getSize();
        if (size.x <= 0 || size.y <= 0) return;
        browser.resize(size.x, size.y, getMonitor().getZoom() / 100.0).exceptionally(error -> null);
    }

    /** Reparents the browser window back to the host's parking window before this control is destroyed. */
    private void detach() {
        if (!browser.isAlive()) return;
        try {
            // Wait on the UI thread: the registered pump (see registerPump) keeps dispatching UI messages while waiting.
            browser.detachWindow().get(DETACH_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException error) {
            LOG.warning("Timed out waiting for host to detach native browser window");
        } catch (Exception error) {
            LOG.log(Level.WARNING, "Failed to detach native browser window", error);
        }
    }

    /**
     * In windowed mode, the host child window shares input-queue affinity with this Display thread;
     * synchronous waits on the UI thread must pump UI messages to avoid cross-process Win32/X11
     * deadlocks during window creation or teardown. Registered once per Display and removed on
     * Display disposal. See {@link UiAwareFuture}.
     */
    private static void registerPump(Display display) {
        if (!PUMPED.add(display)) return;
        AutoCloseable registration = UiAwareFuture.registerPump(display.getThread(), done -> {
            while (!done.getAsBoolean() && !display.isDisposed()) {
                if (!display.readAndDispatch()) {
                    try {
                        Thread.sleep(1);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        });
        display.disposeExec(() -> {
            PUMPED.remove(display);
            try {
                registration.close();
            } catch (Exception ignored) {
                // Unregistration does not fail
            }
        });
    }

    /**
     * Extracts the native window handle for {@code control}: {@code Control.handle} is an {@code HWND}
     * on Windows and a {@code GtkWidget*} on Linux (resolved to its {@code GdkWindow} and X11 XID).
     * Accessed via reflection because {@code Control}'s handle field differs across SWT platforms
     * (macOS uses {@code view}).
     *
     * <p>Linux intentionally avoids {@code SWT.EMBEDDED} ({@code GtkSocket}), which treats embedded
     * windows as XEmbed clients, intercepts resize/map requests, and self-destructs on reparenting.
     */
    static long nativeHandle(Control control) {
        long handle;
        try {
            handle = Control.class.getField("handle").getLong(control);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Cannot obtain native window handle on this SWT platform", error);
        }
        return GTK ? x11Window(handle) : handle;
    }

    /** Resolves the X11 window ID for a GtkWidget (realizing its GdkWindow if needed under GTK 3). */
    private static long x11Window(long widget) {
        ClassLoader loader = Control.class.getClassLoader();
        try {
            Class<?> os = Class.forName("org.eclipse.swt.internal.gtk.OS", true, loader);
            if (!(Boolean) os.getMethod("isX11").invoke(null)) {
                throw new IllegalStateException("Windowed mode on Linux requires X11; set GDK_BACKEND=x11 before launching under Wayland");
            }
            Class<?> gtk = Class.forName("org.eclipse.swt.internal.gtk.GTK", true, loader);
            if (gtk.getField("GTK4").getBoolean(null)) throw new IllegalStateException("Windowed mode does not support GTK 4");
            gtk.getMethod("gtk_widget_realize", long.class).invoke(null, widget);
            long window = (Long) Class.forName("org.eclipse.swt.internal.gtk3.GTK3", true, loader)
                    .getMethod("gtk_widget_get_window", long.class).invoke(null, widget);
            long xid = window == 0 ? 0 : (Long) Class.forName("org.eclipse.swt.internal.gtk.GDK", true, loader)
                    .getMethod("gdk_x11_window_get_xid", long.class).invoke(null, window);
            if (xid == 0) throw new IllegalStateException("Failed to obtain X11 window ID for SWT control");
            return xid;
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Failed to resolve X11 window ID with this SWT version", error);
        }
    }
}
