package io.vlinx.webview.ui.event;

import io.vlinx.webview.ui.KeyModifiers;
import io.vlinx.webview.ui.Point;
import io.vlinx.webview.ui.ScrollType;

import java.util.Objects;

/** A mouse-wheel scroll event dispatched via {@code Browser.dispatch(MouseWheel)}, aligned with JxBrowser's {@code ui.event.MouseWheel}. */
public final class MouseWheel implements MouseEvent {

    private final Point location;
    private final Point locationOnScreen;
    private final KeyModifiers keyModifiers;
    private final ScrollType scrollType;
    private final float deltaX;
    private final float deltaY;

    private MouseWheel(Builder builder) {
        this.location = builder.location;
        this.locationOnScreen = builder.locationOnScreen;
        this.keyModifiers = builder.keyModifiers;
        this.scrollType = builder.scrollType;
        this.deltaX = builder.deltaX;
        this.deltaY = builder.deltaY;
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

    /** Defaults to {@link ScrollType#UNIT_SCROLL} if unset. */
    public ScrollType scrollType() {
        return scrollType;
    }

    /** Horizontal scroll delta: in pixels for unit scrolling or pages for block scrolling. Positive values scroll left (moving content right), matching CEF. */
    public float deltaX() {
        return deltaX;
    }

    /** Vertical scroll delta: in pixels for unit scrolling or pages for block scrolling. Positive values scroll up (moving content down), matching CEF. */
    public float deltaY() {
        return deltaY;
    }

    /** Mutable builder whose setters modify and return {@code this}; not thread-safe. */
    public static final class Builder {

        private final Point location;
        private Point locationOnScreen;
        private KeyModifiers keyModifiers = KeyModifiers.NONE;
        private ScrollType scrollType = ScrollType.UNIT_SCROLL;
        private float deltaX;
        private float deltaY;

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

        public Builder scrollType(ScrollType value) {
            this.scrollType = Objects.requireNonNull(value, "scrollType");
            return this;
        }

        public Builder deltaX(float value) {
            this.deltaX = value;
            return this;
        }

        public Builder deltaY(float value) {
            this.deltaY = value;
            return this;
        }

        public MouseWheel build() {
            return new MouseWheel(this);
        }
    }
}
