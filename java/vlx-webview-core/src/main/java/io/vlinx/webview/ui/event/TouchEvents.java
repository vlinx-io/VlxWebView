package io.vlinx.webview.ui.event;

import io.vlinx.webview.ui.KeyModifiers;
import io.vlinx.webview.ui.TouchPoint;

import java.util.List;
import java.util.Objects;

/** Shared implementation and builder support for the four concrete {@link TouchEvent} types. */
final class TouchEvents {

    static final class Base implements TouchEvent {

        private final Kind kind;
        private final List<TouchPoint> touches;
        private final List<TouchPoint> changedTouches;
        private final List<TouchPoint> targetTouches;
        private final KeyModifiers keyModifiers;

        Base(Kind kind, List<TouchPoint> touches, List<TouchPoint> changedTouches,
             List<TouchPoint> targetTouches, KeyModifiers keyModifiers) {
            this.kind = kind;
            this.touches = List.copyOf(touches);
            this.changedTouches = List.copyOf(changedTouches);
            this.targetTouches = List.copyOf(targetTouches);
            this.keyModifiers = keyModifiers;
        }

        @Override
        public Kind kind() {
            return kind;
        }

        @Override
        public List<TouchPoint> touches() {
            return touches;
        }

        @Override
        public List<TouchPoint> changedTouches() {
            return changedTouches;
        }

        @Override
        public List<TouchPoint> targetTouches() {
            return targetTouches;
        }

        @Override
        public KeyModifiers keyModifiers() {
            return keyModifiers;
        }

        @Override
        public String toString() {
            return "Touch " + kind + " " + changedTouches;
        }
    }

    /** Shared builder fields; {@code changedTouches} and {@code targetTouches} default to {@code touches} when unset. */
    static final class Fields {

        final List<TouchPoint> touches;
        List<TouchPoint> changedTouches;
        List<TouchPoint> targetTouches;
        KeyModifiers keyModifiers = KeyModifiers.NONE;

        Fields(List<TouchPoint> touches) {
            this.touches = List.copyOf(Objects.requireNonNull(touches));
        }

        Base build(TouchEvent.Kind kind) {
            return new Base(kind, touches,
                    changedTouches == null ? touches : changedTouches,
                    targetTouches == null ? touches : targetTouches, keyModifiers);
        }
    }

    private TouchEvents() {
    }
}
