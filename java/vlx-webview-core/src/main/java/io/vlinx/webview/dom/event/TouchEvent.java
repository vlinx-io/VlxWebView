package io.vlinx.webview.dom.event;

import io.vlinx.webview.dom.Node;
import io.vlinx.webview.ui.KeyModifiers;
import io.vlinx.webview.ui.TouchPoint;

import java.util.List;

/** A DOM touch event: {@code touchstart}, {@code touchmove}, {@code touchend}, or {@code touchcancel}. */
public class TouchEvent extends UiEventModifier {

    private final List<TouchPoint> touches;
    private final List<TouchPoint> changedTouches;
    private final List<TouchPoint> targetTouches;

    TouchEvent(EventType type, Node target, Node currentTarget, EventPhase phase,
               boolean bubbles, boolean cancelable, boolean trusted, KeyModifiers keyModifiers,
               List<TouchPoint> touches, List<TouchPoint> changedTouches,
               List<TouchPoint> targetTouches) {
        super(type, target, currentTarget, phase, bubbles, cancelable, trusted, keyModifiers);
        this.touches = List.copyOf(touches);
        this.changedTouches = List.copyOf(changedTouches);
        this.targetTouches = List.copyOf(targetTouches);
    }

    /** All touch points currently in contact with the touch surface. */
    public List<TouchPoint> touches() {
        return touches;
    }

    /**
     * Touch points whose state changed in this event. On {@code touchend}, the lifted finger
     * appears only here and is no longer present in {@link #touches()}.
     */
    public List<TouchPoint> changedTouches() {
        return changedTouches;
    }

    /** Touch points currently on the target element. */
    public List<TouchPoint> targetTouches() {
        return targetTouches;
    }
}
