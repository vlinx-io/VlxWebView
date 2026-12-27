package io.vlinx.webview.dom.event;

/**
 * Options applied when registering a DOM event listener.
 *
 * <p><b>Why this class exists:</b> Browser DOM event dispatch is synchronous: when a user clicks an
 * element, the renderer runs registered listeners in order and immediately decides whether to
 * execute the default browser action (navigating a link, submitting a form, toggling a checkbox).
 * Because Java listeners execute out-of-process across IPC, the renderer does not block DOM event
 * dispatch waiting for a round trip to Java, so calling {@code preventDefault()} inside a Java
 * callback cannot take effect in time.
 *
 * <p><b>How {@code EventOptions} addresses this:</b> Callers declare {@link #preventDefault()} or
 * {@link #stopPropagation()} at listener registration time so the renderer-side stub applies them
 * synchronously as soon as the event fires, covering common cases such as intercepting link
 * navigation, taking over form submission, or suppressing default context menus.
 *
 * <p><b>Limitation:</b> Conditional cancellation that depends on inspecting dynamic event fields
 * (for example, allowing letter keys while blocking digit keys) must be implemented directly via
 * page JavaScript in the renderer rather than an out-of-process Java listener.
 */
public final class EventOptions {

    private final boolean useCapture;
    private final boolean preventDefault;
    private final boolean stopPropagation;

    private EventOptions(Builder builder) {
        this.useCapture = builder.useCapture;
        this.preventDefault = builder.preventDefault;
        this.stopPropagation = builder.stopPropagation;
    }

    /** Default options: listen during the bubbling phase without cancelling or stopping propagation. */
    public static EventOptions defaults() {
        return builder().build();
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Returns {@code true} if the listener triggers during the capturing phase rather than bubbling. */
    public boolean useCapture() {
        return useCapture;
    }

    public boolean preventDefault() {
        return preventDefault;
    }

    public boolean stopPropagation() {
        return stopPropagation;
    }

    public static final class Builder {

        private boolean useCapture;
        private boolean preventDefault;
        private boolean stopPropagation;

        public Builder useCapture(boolean value) {
            this.useCapture = value;
            return this;
        }

        /** Calls {@code preventDefault()} synchronously in the renderer when the event fires (effective on cancelable events). */
        public Builder preventDefault(boolean value) {
            this.preventDefault = value;
            return this;
        }

        /** Calls {@code stopPropagation()} synchronously in the renderer when the event fires. */
        public Builder stopPropagation(boolean value) {
            this.stopPropagation = value;
            return this;
        }

        public EventOptions build() {
            return new EventOptions(this);
        }
    }
}
