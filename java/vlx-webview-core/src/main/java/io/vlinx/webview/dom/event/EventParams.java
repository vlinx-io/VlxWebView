package io.vlinx.webview.dom.event;

/**
 * Parameters for constructing a basic synthetic DOM event on the Java side via
 * {@link io.vlinx.webview.dom.Document#createEvent} for dispatch through
 * {@link EventTarget#dispatch}.
 *
 * <p>Events synthesized from Java always report {@link #isTrusted()} as {@code false}, per standard
 * browser rules for script-created events.
 */
public interface EventParams {

    static Builder newBuilder() {
        return new Builder();
    }

    boolean isBubbles();

    boolean isCancelable();

    default boolean isTrusted() {
        return false;
    }

    final class Builder {

        private boolean bubbles;
        private boolean cancelable;

        Builder() {
        }

        public Builder bubbles(boolean value) {
            this.bubbles = value;
            return this;
        }

        public Builder cancelable(boolean value) {
            this.cancelable = value;
            return this;
        }

        public EventParams build() {
            return new ParamsImpl.Plain(bubbles, cancelable);
        }
    }
}
