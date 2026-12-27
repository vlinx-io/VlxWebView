package io.vlinx.webview.ui.event;

import io.vlinx.webview.ui.KeyModifiers;
import io.vlinx.webview.ui.TouchPoint;

import java.util.List;

/**
 * A touch event injected into a page from Java. The four concrete implementations ({@link TouchStarted},
 * {@link TouchMoved}, {@link TouchEnded}, and {@link TouchCanceled}) are dispatched via
 * {@code Browser.dispatch(TouchEvent)}.
 *
 * <p>A complete single-finger sequence consists of one {@code TouchStarted}, zero or more
 * {@code TouchMoved} events, and a final {@code TouchEnded} or {@code TouchCanceled}, using the
 * same touch point ID throughout. The engine updates touch state from {@link #changedTouches()};
 * {@link #touches()} and {@link #targetTouches()} are exposed for page-level inspection and are
 * not used during host injection.
 */
public interface TouchEvent {

    /** Indicates how this event transitions the touch points in {@link #changedTouches()}. */
    enum Kind {
        STARTED(TouchPoint.State.PRESSED),
        MOVED(TouchPoint.State.MOVED),
        ENDED(TouchPoint.State.RELEASED),
        CANCELED(TouchPoint.State.CANCELLED);

        private final TouchPoint.State state;

        Kind(TouchPoint.State state) {
            this.state = state;
        }

        /** Returns the expected {@link TouchPoint.State} of each point in {@code changedTouches} during injection. */
        public TouchPoint.State state() {
            return state;
        }
    }

    Kind kind();

    /** Returns all touch points currently active on the screen. */
    List<TouchPoint> touches();

    /** Returns the touch points whose state changed in this event; only this list is read by the engine during injection. */
    List<TouchPoint> changedTouches();

    /** Returns the touch points located on the target element. */
    List<TouchPoint> targetTouches();

    KeyModifiers keyModifiers();
}
