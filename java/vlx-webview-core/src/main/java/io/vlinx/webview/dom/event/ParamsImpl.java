package io.vlinx.webview.dom.event;

import io.vlinx.webview.ui.KeyModifiers;
import io.vlinx.webview.ui.Point;
import io.vlinx.webview.ui.TouchPoint;

import java.util.List;

/** Package-private event parameter implementations created through each interface's {@code Builder}. */
final class ParamsImpl {

    static class Plain implements EventParams {

        private final boolean bubbles;
        private final boolean cancelable;

        Plain(boolean bubbles, boolean cancelable) {
            this.bubbles = bubbles;
            this.cancelable = cancelable;
        }

        @Override
        public boolean isBubbles() {
            return bubbles;
        }

        @Override
        public boolean isCancelable() {
            return cancelable;
        }
    }

    static class Ui extends Plain implements UiEventModifierParams {

        private final KeyModifiers keyModifiers;

        Ui(boolean bubbles, boolean cancelable, KeyModifiers keyModifiers) {
            super(bubbles, cancelable);
            this.keyModifiers = keyModifiers;
        }

        @Override
        public KeyModifiers keyModifiers() {
            return keyModifiers;
        }
    }

    static class Mouse extends Ui implements MouseEventParams {

        private final Point clientLocation;
        private final Point screenLocation;
        private final MouseEvent.Button button;
        private final int clickCount;

        Mouse(boolean bubbles, boolean cancelable, KeyModifiers keyModifiers,
              Point clientLocation, Point screenLocation, MouseEvent.Button button,
              int clickCount) {
            super(bubbles, cancelable, keyModifiers);
            this.clientLocation = clientLocation;
            this.screenLocation = screenLocation;
            this.button = button;
            this.clickCount = clickCount;
        }

        @Override
        public Point clientLocation() {
            return clientLocation;
        }

        @Override
        public Point screenLocation() {
            return screenLocation;
        }

        @Override
        public MouseEvent.Button button() {
            return button;
        }

        @Override
        public int clickCount() {
            return clickCount;
        }
    }

    static final class Wheel extends Mouse implements WheelEventParams {

        private final double deltaX;
        private final double deltaY;
        private final WheelEvent.DeltaMode deltaMode;

        Wheel(boolean bubbles, boolean cancelable, KeyModifiers keyModifiers,
              Point clientLocation, Point screenLocation, MouseEvent.Button button,
              int clickCount, double deltaX, double deltaY, WheelEvent.DeltaMode deltaMode) {
            super(bubbles, cancelable, keyModifiers, clientLocation, screenLocation, button,
                    clickCount);
            this.deltaX = deltaX;
            this.deltaY = deltaY;
            this.deltaMode = deltaMode;
        }

        @Override
        public double deltaX() {
            return deltaX;
        }

        @Override
        public double deltaY() {
            return deltaY;
        }

        @Override
        public WheelEvent.DeltaMode deltaMode() {
            return deltaMode;
        }
    }

    static final class Key extends Ui implements KeyEventParams {

        private final String code;
        private final String character;

        Key(boolean bubbles, boolean cancelable, KeyModifiers keyModifiers,
            String code, String character) {
            super(bubbles, cancelable, keyModifiers);
            this.code = code;
            this.character = character;
        }

        @Override
        public String code() {
            return code;
        }

        @Override
        public String character() {
            return character;
        }
    }

    static final class Custom extends Plain implements CustomEventParams {

        private final Object detail;

        Custom(boolean bubbles, boolean cancelable, Object detail) {
            super(bubbles, cancelable);
            this.detail = detail;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T detail() {
            return (T) detail;
        }
    }

    static final class Touch extends Ui implements TouchEventParams {

        private final List<TouchPoint> touches;
        private final List<TouchPoint> changedTouches;
        private final List<TouchPoint> targetTouches;

        Touch(boolean bubbles, boolean cancelable, KeyModifiers keyModifiers,
              List<TouchPoint> touches, List<TouchPoint> changedTouches,
              List<TouchPoint> targetTouches) {
            super(bubbles, cancelable, keyModifiers);
            this.touches = List.copyOf(touches);
            this.changedTouches = List.copyOf(changedTouches);
            this.targetTouches = List.copyOf(targetTouches);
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
    }

    private ParamsImpl() {
    }
}
