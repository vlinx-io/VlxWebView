package io.vlinx.webview.ui.event;

import io.vlinx.webview.ui.KeyModifiers;
import io.vlinx.webview.ui.TouchPoint;

import java.util.List;
import java.util.Objects;

/** A touch-start event when a finger touches the screen (delivering {@code touchstart} to the page), dispatched via {@code Browser.dispatch(TouchEvent)}. */
public final class TouchStarted implements TouchEvent {

    private final TouchEvents.Base base;

    private TouchStarted(TouchEvents.Base base) {
        this.base = base;
    }

    /** @param touches all touch points currently active on the screen */
    public static Builder newBuilder(List<TouchPoint> touches) {
        return new Builder(touches);
    }

    @Override
    public Kind kind() {
        return Kind.STARTED;
    }

    @Override
    public List<TouchPoint> touches() {
        return base.touches();
    }

    @Override
    public List<TouchPoint> changedTouches() {
        return base.changedTouches();
    }

    @Override
    public List<TouchPoint> targetTouches() {
        return base.targetTouches();
    }

    @Override
    public KeyModifiers keyModifiers() {
        return base.keyModifiers();
    }

    @Override
    public String toString() {
        return base.toString();
    }

    public static final class Builder {

        private final TouchEvents.Fields fields;

        private Builder(List<TouchPoint> touches) {
            this.fields = new TouchEvents.Fields(touches);
        }

        /** Touch points whose state changed in this event; defaults to {@code touches} if unset. */
        public Builder changedTouches(List<TouchPoint> value) {
            fields.changedTouches = List.copyOf(Objects.requireNonNull(value));
            return this;
        }

        /** Touch points on the target element; defaults to {@code touches} if unset. */
        public Builder targetTouches(List<TouchPoint> value) {
            fields.targetTouches = List.copyOf(Objects.requireNonNull(value));
            return this;
        }

        public Builder keyModifiers(KeyModifiers value) {
            fields.keyModifiers = Objects.requireNonNull(value);
            return this;
        }

        public TouchStarted build() {
            return new TouchStarted(fields.build(Kind.STARTED));
        }
    }
}
