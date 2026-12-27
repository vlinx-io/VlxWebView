package io.vlinx.webview.dom.event;

import io.vlinx.webview.ui.Point;

import java.util.Objects;

/**
 * Parameters for constructing a synthetic DOM mouse event on the Java side.
 *
 * <p>Only viewport ({@code clientLocation}) and screen ({@code screenLocation}) coordinates
 * can be set. {@link #offsetLocation()} and {@link #pageLocation()} are computed by the browser
 * at dispatch time from the target element and scroll offset, so they return an empty point here
 * (matching JxBrowser 9.5.0); read the actual values from {@link MouseEvent} after dispatch.
 * Unspecified coordinates default to an empty point, and click count defaults to 0 (matching 9.5.0).
 */
public interface MouseEventParams extends UiEventModifierParams {

    static Builder newBuilder() {
        return new Builder();
    }

    Point clientLocation();

    Point screenLocation();

    default Point offsetLocation() {
        return Point.empty();
    }

    default Point pageLocation() {
        return Point.empty();
    }

    MouseEvent.Button button();

    int clickCount();

    final class Builder {

        private UiEventModifierParams modifierParams = UiEventModifierParams.newBuilder().build();
        private Point clientLocation = Point.empty();
        private Point screenLocation = Point.empty();
        private MouseEvent.Button button = MouseEvent.Button.MAIN;
        private int clickCount;

        Builder() {
        }

        public Builder uiEventModifierParams(UiEventModifierParams value) {
            this.modifierParams = Objects.requireNonNull(value);
            return this;
        }

        public Builder clientLocation(Point value) {
            this.clientLocation = Objects.requireNonNull(value);
            return this;
        }

        /** Defaults to an empty point when omitted (matching 9.5.0). */
        public Builder screenLocation(Point value) {
            this.screenLocation = Objects.requireNonNull(value);
            return this;
        }

        public Builder button(MouseEvent.Button value) {
            this.button = Objects.requireNonNull(value);
            return this;
        }

        public Builder clickCount(int value) {
            this.clickCount = value;
            return this;
        }

        public MouseEventParams build() {
            return new ParamsImpl.Mouse(modifierParams.isBubbles(), modifierParams.isCancelable(),
                    modifierParams.keyModifiers(), clientLocation,
                    screenLocation, button, clickCount);
        }
    }
}
