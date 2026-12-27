package io.vlinx.webview.dom.event;

import io.vlinx.webview.Json;
import io.vlinx.webview.dom.Node;
import io.vlinx.webview.ui.KeyModifiers;
import io.vlinx.webview.ui.Point;
import io.vlinx.webview.ui.TouchPoint;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Factory for DOM event instances. <b>Internal use only</b> -- callers receive event instances
 * exclusively through event listener parameters.
 *
 * <p>This helper exists because event constructors are package-private while the code that
 * materializes them lives in the parent {@code io.vlinx.webview.dom} package.
 */
public final class Events {

    public static Event plain(EventType type, Node target, Node currentTarget, EventPhase phase,
                              boolean bubbles, boolean cancelable, boolean trusted) {
        return new Event(type, target, currentTarget, phase, bubbles, cancelable, trusted);
    }

    public static MouseEvent mouse(EventType type, Node target, Node currentTarget,
                                   EventPhase phase, boolean bubbles, boolean cancelable,
                                   boolean trusted, KeyModifiers modifiers,
                                   int clientX, int clientY, int screenX, int screenY,
                                   int offsetX, int offsetY, int pageX, int pageY,
                                   int button, int clickCount) {
        return new MouseEvent(type, target, currentTarget, phase, bubbles, cancelable, trusted,
                modifiers, Point.of(clientX, clientY), Point.of(screenX, screenY),
                Point.of(offsetX, offsetY), Point.of(pageX, pageY),
                MouseEvent.Button.fromPage(button), clickCount);
    }

    public static WheelEvent wheel(EventType type, Node target, Node currentTarget,
                                   EventPhase phase, boolean bubbles, boolean cancelable,
                                   boolean trusted, KeyModifiers modifiers,
                                   int clientX, int clientY, int screenX, int screenY,
                                   int offsetX, int offsetY, int pageX, int pageY,
                                   int button, int clickCount,
                                   double deltaX, double deltaY, int deltaMode) {
        return new WheelEvent(type, target, currentTarget, phase, bubbles, cancelable, trusted,
                modifiers, Point.of(clientX, clientY), Point.of(screenX, screenY),
                Point.of(offsetX, offsetY), Point.of(pageX, pageY),
                MouseEvent.Button.fromPage(button), clickCount,
                deltaX, deltaY, WheelEvent.DeltaMode.fromPage(deltaMode));
    }

    public static KeyEvent key(EventType type, Node target, Node currentTarget, EventPhase phase,
                               boolean bubbles, boolean cancelable, boolean trusted,
                               KeyModifiers modifiers, String character, String code,
                               boolean repeat) {
        return new KeyEvent(type, target, currentTarget, phase, bubbles, cancelable, trusted,
                modifiers, character, code, repeat);
    }

    public static CustomEvent custom(EventType type, Node target, Node currentTarget,
                                     EventPhase phase, boolean bubbles, boolean cancelable,
                                     boolean trusted, Object detail) {
        return new CustomEvent(type, target, currentTarget, phase, bubbles, cancelable, trusted,
                detail);
    }

    public static TouchEvent touch(EventType type, Node target, Node currentTarget,
                                   EventPhase phase, boolean bubbles, boolean cancelable,
                                   boolean trusted, KeyModifiers modifiers,
                                   List<TouchPoint> touches, List<TouchPoint> changedTouches,
                                   List<TouchPoint> targetTouches) {
        return new TouchEvent(type, target, currentTarget, phase, bubbles, cancelable, trusted,
                modifiers, touches, changedTouches, targetTouches);
    }

    /**
     * Reconstructs the touch-point lists sent from the renderer process (JSON array of three
     * arrays, where each touch point is encoded as nine numbers).
     * Field order: identifier, clientX, clientY, screenX, screenY, radiusX, radiusY,
     * rotationAngle, force.
     */
    public static List<List<TouchPoint>> touchLists(String json, int stateCode) {
        List<List<TouchPoint>> result = new ArrayList<>();
        Object parsed = json == null || json.isEmpty() ? null : Json.parse(json);
        for (int i = 0; i < 3; i++) {
            List<TouchPoint> points = new ArrayList<>();
            if (parsed instanceof List<?> lists && lists.size() > i
                    && lists.get(i) instanceof List<?> items) {
                for (Object item : items) {
                    if (item instanceof List<?> fields && fields.size() >= 9) {
                        points.add(TouchPoint.newBuilder(num(fields.get(0)).intValue(),
                                        Point.of(num(fields.get(3)).intValue(),
                                                num(fields.get(4)).intValue()),
                                        touchState(stateCode))
                                .positionInWidget(Point.of(num(fields.get(1)).intValue(),
                                        num(fields.get(2)).intValue()))
                                .radiusX(num(fields.get(5)).floatValue())
                                .radiusY(num(fields.get(6)).floatValue())
                                .rotationAngle(num(fields.get(7)).floatValue())
                                .force(num(fields.get(8)).floatValue())
                                .build());
                    }
                }
            }
            result.add(points);
        }
        return result;
    }

    private static Number num(Object value) {
        return value instanceof Number number ? number : 0;
    }

    private static TouchPoint.State touchState(int code) {
        for (TouchPoint.State state : TouchPoint.State.values()) {
            if (state.code() == code) {
                return state;
            }
        }
        return TouchPoint.State.MOVED;
    }

    // ---- Event creation on the Java side for dispatching ----

    /** Dispatch kind codes aligned with the dispatchEvent helper in the renderer process. */
    public static final int KIND_PLAIN = 0;
    public static final int KIND_MOUSE = 1;
    public static final int KIND_KEY = 2;
    public static final int KIND_WHEEL = 3;
    public static final int KIND_CUSTOM = 4;
    public static final int KIND_TOUCH = 5;

    /**
     * Creates an untrusted event ready for dispatch based on the parameter subtype.
     * The resulting event has no target, phase {@link EventPhase#NONE}, and
     * {@code isTrusted == false}; it enters the page once passed to {@link EventTarget#dispatch}.
     */
    public static Event create(EventType type, EventParams params) {
        Map<String, Object> init = new LinkedHashMap<>();
        init.put("bubbles", params.isBubbles());
        init.put("cancelable", params.isCancelable());
        if (params instanceof UiEventModifierParams ui) {
            KeyModifiers m = ui.keyModifiers();
            init.put("altKey", m.isAltDown());
            init.put("ctrlKey", m.isControlDown());
            init.put("shiftKey", m.isShiftDown());
            init.put("metaKey", m.isMetaDown());
            init.put("modifierAltGraph", m.isAltGraphDown());
        }
        if (params instanceof WheelEventParams wheel) {
            putMouse(init, wheel);
            init.put("deltaX", wheel.deltaX());
            init.put("deltaY", wheel.deltaY());
            init.put("deltaMode", wheel.deltaMode().mode());
            return new WheelEvent(type, null, null, EventPhase.NONE, wheel.isBubbles(),
                    wheel.isCancelable(), false, wheel.keyModifiers(), wheel.clientLocation(),
                    wheel.screenLocation(), wheel.clientLocation(), wheel.clientLocation(),
                    wheel.button(), wheel.clickCount(), wheel.deltaX(), wheel.deltaY(),
                    wheel.deltaMode()).forDispatch(KIND_WHEEL, Json.stringify(init));
        }
        if (params instanceof MouseEventParams mouse) {
            putMouse(init, mouse);
            return new MouseEvent(type, null, null, EventPhase.NONE, mouse.isBubbles(),
                    mouse.isCancelable(), false, mouse.keyModifiers(), mouse.clientLocation(),
                    mouse.screenLocation(), mouse.clientLocation(), mouse.clientLocation(),
                    mouse.button(), mouse.clickCount()).forDispatch(KIND_MOUSE, Json.stringify(init));
        }
        if (params instanceof KeyEventParams key) {
            init.put("key", key.character());
            init.put("code", key.code());
            return new KeyEvent(type, null, null, EventPhase.NONE, key.isBubbles(),
                    key.isCancelable(), false, key.keyModifiers(), key.character(), key.code(),
                    false).forDispatch(KIND_KEY, Json.stringify(init));
        }
        if (params instanceof TouchEventParams touch) {
            init.put("touches", touchList(touch.touches()));
            init.put("changedTouches", touchList(touch.changedTouches()));
            init.put("targetTouches", touchList(touch.targetTouches()));
            return new TouchEvent(type, null, null, EventPhase.NONE, touch.isBubbles(),
                    touch.isCancelable(), false, touch.keyModifiers(), touch.touches(),
                    touch.changedTouches(), touch.targetTouches())
                    .forDispatch(KIND_TOUCH, Json.stringify(init));
        }
        if (params instanceof CustomEventParams custom) {
            init.put("detail", custom.detail());
            return new CustomEvent(type, null, null, EventPhase.NONE, custom.isBubbles(),
                    custom.isCancelable(), false, custom.detail())
                    .forDispatch(KIND_CUSTOM, Json.stringify(init));
        }
        return new Event(type, null, null, EventPhase.NONE, params.isBubbles(),
                params.isCancelable(), false).forDispatch(KIND_PLAIN, Json.stringify(init));
    }

    private static void putMouse(Map<String, Object> init, MouseEventParams mouse) {
        init.put("clientX", mouse.clientLocation().x());
        init.put("clientY", mouse.clientLocation().y());
        init.put("screenX", mouse.screenLocation().x());
        init.put("screenY", mouse.screenLocation().y());
        init.put("button", mouse.button().number());
        init.put("detail", mouse.clickCount());
    }

    private static List<Object> touchList(List<TouchPoint> points) {
        List<Object> out = new ArrayList<>();
        for (TouchPoint point : points) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("identifier", point.id());
            item.put("clientX", point.positionInWidget().x());
            item.put("clientY", point.positionInWidget().y());
            item.put("screenX", point.positionInScreen().x());
            item.put("screenY", point.positionInScreen().y());
            item.put("radiusX", point.radiusX());
            item.put("radiusY", point.radiusY());
            item.put("rotationAngle", point.rotationAngle());
            item.put("force", point.force());
            out.add(item);
        }
        return out;
    }

    /** Returns the dispatch kind code of a synthetic event, or -1 for events originating from the page. */
    public static int dispatchKind(Event event) {
        return event.dispatchKind();
    }

    /** Returns the JSON initialization dictionary of a synthetic event, or null for events originating from the page. */
    public static String dispatchInit(Event event) {
        return event.dispatchInit();
    }

    private Events() {
    }
}
