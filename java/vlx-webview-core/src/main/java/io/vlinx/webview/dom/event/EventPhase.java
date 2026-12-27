package io.vlinx.webview.dom.event;

/**
 * Propagation phase of a DOM event.
 *
 * <p>DOM events propagate down from the document root toward the target ({@link #CAPTURING_PHASE}),
 * arrive at the target itself ({@link #AT_TARGET}), and then bubble back up toward the root
 * ({@link #BUBBLING_PHASE}). The {@code useCapture} flag passed when registering a listener selects
 * whether to listen during the capturing phase or the bubbling phase.
 */
public enum EventPhase {

    /** Not currently being dispatched (e.g. an event newly created via {@code Document.createXxxEvent} before {@code dispatch}). */
    NONE(0),
    /** Propagating from the document root down toward the target node. */
    CAPTURING_PHASE(1),
    /** Arrived at the event's target node. */
    AT_TARGET(2),
    /** Bubbling up from the target node toward the document root. */
    BUBBLING_PHASE(3),
    UNRECOGNIZED(-1);

    private final int code;

    EventPhase(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    public static EventPhase fromCode(int code) {
        for (EventPhase phase : values()) {
            if (phase.code == code) {
                return phase;
            }
        }
        return UNRECOGNIZED;
    }
}
