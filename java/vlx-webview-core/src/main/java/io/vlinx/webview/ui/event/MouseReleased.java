package io.vlinx.webview.ui.event;

import io.vlinx.webview.ui.KeyModifiers;
import io.vlinx.webview.ui.MouseButton;
import io.vlinx.webview.ui.MouseModifiers;
import io.vlinx.webview.ui.Point;

import java.util.Objects;

/** A mouse-button release event dispatched via {@code Browser.dispatch(MouseReleased)}, aligned with JxBrowser's {@code ui.event.MouseReleased}. */
public final class MouseReleased implements MouseEvent {

    private final Point location;
    private final Point locationOnScreen;
    private final KeyModifiers keyModifiers;
    private final MouseButton button;
    private final MouseModifiers mouseModifiers;
    private final int clickCount;

    private MouseReleased(Builder builder) {
        this.location = builder.location;
        this.locationOnScreen = builder.locationOnScreen;
        this.keyModifiers = builder.keyModifiers;
        this.button = builder.button;
        this.mouseModifiers = builder.mouseModifiers;
        this.clickCount = builder.clickCount;
    }

    /** @param location position relative to the top-left corner of the browser viewport, in DIP */
    public static Builder newBuilder(Point location) {
        return new Builder(location);
    }

    @Override
    public Point location() {
        return location;
    }

    /** Defaults to {@link #location()} if unset. */
    @Override
    public Point locationOnScreen() {
        return locationOnScreen;
    }

    /** Defaults to {@link KeyModifiers#NONE} if unset. */
    public KeyModifiers keyModifiers() {
        return keyModifiers;
    }

    /** Defaults to {@link MouseButton#PRIMARY} if unset. */
    public MouseButton button() {
        return button;
    }

    /** Active mouse button modifiers; defaults to none pressed if unset. */
    public MouseModifiers mouseModifiers() {
        return mouseModifiers;
    }

    /** Click count; defaults to {@code 1} if unset. */
    public int clickCount() {
        return clickCount;
    }

    /** Mutable builder whose setters modify and return {@code this}; not thread-safe. */
    public static final class Builder {

        private final Point location;
        private Point locationOnScreen;
        private KeyModifiers keyModifiers = KeyModifiers.NONE;
        private MouseButton button = MouseButton.PRIMARY;
        private MouseModifiers mouseModifiers = MouseModifiers.newBuilder().build();
        private int clickCount = 1;

        private Builder(Point location) {
            this.location = Objects.requireNonNull(location, "location");
            this.locationOnScreen = location;
        }

        public Builder locationOnScreen(Point value) {
            this.locationOnScreen = Objects.requireNonNull(value, "locationOnScreen");
            return this;
        }

        public Builder keyModifiers(KeyModifiers value) {
            this.keyModifiers = Objects.requireNonNull(value, "keyModifiers");
            return this;
        }

        public Builder button(MouseButton value) {
            this.button = Objects.requireNonNull(value, "button");
            return this;
        }

        public Builder mouseModifiers(MouseModifiers value) {
            this.mouseModifiers = Objects.requireNonNull(value, "mouseModifiers");
            return this;
        }

        /** @throws IllegalArgumentException if {@code value} is negative */
        public Builder clickCount(int value) {
            if (value < 0) throw new IllegalArgumentException("Click count must not be negative: " + value);
            this.clickCount = value;
            return this;
        }

        public MouseReleased build() {
            return new MouseReleased(this);
        }
    }
}
