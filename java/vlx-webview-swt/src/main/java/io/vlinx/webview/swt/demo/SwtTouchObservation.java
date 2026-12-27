package io.vlinx.webview.swt.demo;

import org.eclipse.swt.SWT;
import org.eclipse.swt.events.TouchEvent;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Monitor;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.TouchSource;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.IdentityHashMap;

/** Manual Windows hardware touch diagnostic tool; logs public SWT touch fields without synthesizing input or asserting coordinate conversion. */
public final class SwtTouchObservation {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int MAX_TOUCH_RECORDS = 2_000;

    private SwtTouchObservation() {}

    public static void main(String[] args) {
        int seconds = duration(args);
        if (!"win32".equals(SWT.getPlatform())) {
            log("event=not_applicable platform=%s reason=windows_direct_touch_required", SWT.getPlatform());
            return;
        }
        Display display = new Display();
        IdentityHashMap<TouchSource, Integer> sources = new IdentityHashMap<>();
        int[] eventCount = {0};
        try {
            Shell window = new Shell(display);
            window.setText("SWT Touch Coordinate Observation");
            GridLayout layout = new GridLayout(1, false);
            layout.marginWidth = 16;
            layout.marginHeight = 16;
            layout.verticalSpacing = 12;
            window.setLayout(layout);

            Label instructions = new Label(window, SWT.WRAP);
            instructions.setText("Press, move, and release one or two fingers in the canvas below, then move the window. "
                    + "This diagnostic only logs public SWT event fields; it does not synthesize input, forward to a Browser, "
                    + "or assert coordinate conversion. Test OS display scale changes only during scheduled manual sessions.");
            instructions.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
            Canvas canvas = new Canvas(window, SWT.BORDER);
            canvas.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
            Label status = new Label(window, SWT.WRAP);
            status.setText("Waiting for hardware touch events; mouse events are logged separately. Window closes automatically on timeout.");
            status.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

            canvas.addPaintListener(event -> {
                Rectangle area = canvas.getClientArea();
                event.gc.drawLine(area.width / 2, 12, area.width / 2, Math.max(12, area.height - 12));
                event.gc.drawLine(12, area.height / 2, Math.max(12, area.width - 12), area.height / 2);
                event.gc.drawText("Use a physical touchscreen; center crosshair is for visual reference only", 12, 12, true);
            });
            canvas.setTouchEnabled(true);
            canvas.addTouchListener(event -> {
                int sequence = ++eventCount[0];
                if (sequence > MAX_TOUCH_RECORDS) {
                    if (sequence == MAX_TOUCH_RECORDS + 1) {
                        log("event=record_limit limit=%d subsequent_touch_records_suppressed=true", MAX_TOUCH_RECORDS);
                    }
                    return;
                }
                recordTouch(display, canvas, event, sources, sequence);
                status.setText(String.format("Observed %d touch events across %d sources; see console for details.", sequence, sources.size()));
            });
            canvas.addListener(SWT.MouseDown, event -> {
                Point origin = canvas.toDisplay(0, 0);
                log("event=mouse_down widget_x=%d widget_y=%d button=%d modifiers=%d logical_origin_x=%d logical_origin_y=%d",
                        event.x, event.y, event.button, event.stateMask, origin.x, origin.y);
            });
            window.addListener(SWT.Move, event -> environment(display, canvas));
            window.addListener(SWT.Resize, event -> environment(display, canvas));
            window.setSize(760, 500);
            Monitor primary = display.getPrimaryMonitor();
            Monitor target = java.util.Arrays.stream(display.getMonitors())
                    .filter(monitor -> !monitor.equals(primary)).findFirst().orElse(primary);
            Rectangle bounds = target.getClientArea();
            window.setLocation(bounds.x + 40, bounds.y + 40);
            window.open();
            log("event=started swt_version=%d maximum_seconds=%d touch_enabled=%s auto_scale=%s auto_scale_update_on_runtime=%s",
                    SWT.getVersion(), seconds, canvas.getTouchEnabled(), property("swt.autoScale"),
                    property("swt.autoScale.updateOnRuntime"));
            environment(display, canvas);
            display.timerExec(seconds * 1_000, () -> {
                if (!window.isDisposed()) {
                    log("event=time_limit seconds=%d", seconds);
                    window.close();
                }
            });
            while (!window.isDisposed()) {
                if (!display.readAndDispatch()) display.sleep();
            }
            log("event=closed touch_event_count=%d source_count=%d automated_assertion_count=0", eventCount[0], sources.size());
        } finally {
            sources.clear();
            if (!display.isDisposed()) display.dispose();
        }
    }

    private static int duration(String[] args) {
        if (args.length == 0) return 180;
        if (args.length != 2 || !"--seconds".equals(args[0])) {
            throw new IllegalArgumentException("Expected arguments: --seconds 1-600");
        }
        int value = Integer.parseInt(args[1]);
        if (value < 1 || value > 600) throw new IllegalArgumentException("Observation duration must be 1-600 seconds");
        return value;
    }

    private static void recordTouch(Display display, Canvas canvas, TouchEvent event,
                                    IdentityHashMap<TouchSource, Integer> sources, int sequence) {
        Point origin = canvas.toDisplay(0, 0);
        Point cursor = display.getCursorLocation();
        log("event=touch sequence=%d point_count=%d event_pointer_x=%d event_pointer_y=%d modifiers=%d logical_origin_x=%d logical_origin_y=%d logical_cursor_x=%d logical_cursor_y=%d",
                sequence, event.touches.length, event.x, event.y, event.stateMask,
                origin.x, origin.y, cursor.x, cursor.y);
        for (var touch : event.touches) {
            int source = sources.computeIfAbsent(touch.source, ignored -> sources.size() + 1);
            Rectangle bounds = touch.source.getBounds();
            log("event=touch_point sequence=%d source_id=%d source_direct=%s touch_id=%d state=%d primary=%s raw_x=%d raw_y=%d source_bounds_x=%d source_bounds_y=%d source_bounds_width=%d source_bounds_height=%d",
                    sequence, source, touch.source.isDirect(), touch.id, touch.state, touch.primary,
                    touch.x, touch.y, bounds.x, bounds.y, bounds.width, bounds.height);
        }
    }

    private static void environment(Display display, Canvas canvas) {
        if (canvas.isDisposed()) return;
        Point dpi = display.getDPI();
        Point origin = canvas.toDisplay(0, 0);
        Monitor primary = display.getPrimaryMonitor();
        Monitor current = canvas.getMonitor();
        log("event=environment logical_dpi_x=%d logical_dpi_y=%d runtime_rescaling=%s logical_origin_x=%d logical_origin_y=%d",
                dpi.x, dpi.y, display.isRescalingAtRuntime(), origin.x, origin.y);
        Monitor[] monitors = display.getMonitors();
        for (int index = 0; index < monitors.length; index++) {
            Monitor monitor = monitors[index];
            Rectangle bounds = monitor.getBounds();
            log("event=monitor index=%d primary=%s canvas_monitor=%s native_zoom=%d bounds_x=%d bounds_y=%d bounds_width=%d bounds_height=%d",
                    index, monitor.equals(primary), monitor.equals(current), monitor.getZoom(),
                    bounds.x, bounds.y, bounds.width, bounds.height);
        }
    }

    private static String property(String name) {
        String value = System.getProperty(name);
        if (value == null) return "unset";
        return value.matches("[A-Za-z0-9._-]{1,32}") ? value : "invalid_or_redacted";
    }

    private static void log(String format, Object... arguments) {
        System.out.printf("%s [INFO ] [system] %s%n", LocalDateTime.now().format(TIME), String.format(format, arguments));
    }
}
