package io.vlinx.webview.ui;

import java.util.Objects;

/**
 * A single touch contact point on the screen from a finger or stylus. A touch event carries a list
 * of touch points.
 *
 * <p>Difference from JxBrowser: its {@code newBuilder} takes an internal RPC state enum as the
 * third argument, whereas this class uses {@link State} with equivalent semantics.
 */
public final class TouchPoint {

    /** Phase of a touch point, corresponding one-to-one with CEF's {@code cef_touch_event_type_t}. */
    public enum State {
        RELEASED(0), PRESSED(1), MOVED(2), CANCELLED(3);

        private final int code;

        State(int code) {
            this.code = code;
        }

        public int code() {
            return code;
        }
    }

    private final int id;
    private final Point positionInWidget;
    private final Point positionInScreen;
    private final State state;
    private final double radiusX;
    private final double radiusY;
    private final double rotationAngle;
    private final double force;

    private TouchPoint(Builder builder) {
        this.id = builder.id;
        this.positionInWidget = builder.positionInWidget;
        this.positionInScreen = builder.positionInScreen;
        this.state = builder.state;
        this.radiusX = builder.radiusX;
        this.radiusY = builder.radiusY;
        this.rotationAngle = builder.rotationAngle;
        this.force = builder.force;
    }

    /**
     * @param id               touch point identifier, preserved from press through release for the same finger
     * @param positionInScreen position on screen (matching JxBrowser 9.5.0). The engine dispatches
     *                         using viewport coordinates provided via {@link Builder#positionInWidget};
     *                         defaults to {@link Point#empty()} if unset
     */
    public static Builder newBuilder(int id, Point positionInScreen, State state) {
        return new Builder(id, positionInScreen, state);
    }

    public int id() {
        return id;
    }

    public State state() {
        return state;
    }

    public Point positionInWidget() {
        return positionInWidget;
    }

    /** Returns the position on screen passed to {@link #newBuilder}. */
    public Point positionInScreen() {
        return positionInScreen;
    }

    /** Returns the horizontal radius of the touch contact ellipse, in pixels. */
    public double radiusX() {
        return radiusX;
    }

    public double radiusY() {
        return radiusY;
    }

    /** Returns the rotation angle of the touch contact ellipse, in degrees. */
    public double rotationAngle() {
        return rotationAngle;
    }

    /** Returns the normalized pressure in the range {@code [0, 1]}. */
    public double force() {
        return force;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof TouchPoint that && id == that.id
                && positionInWidget.equals(that.positionInWidget)
                && positionInScreen.equals(that.positionInScreen) && state == that.state
                && radiusX == that.radiusX && radiusY == that.radiusY
                && rotationAngle == that.rotationAngle && force == that.force;
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, positionInWidget, state);
    }

    @Override
    public String toString() {
        return "TouchPoint " + id + " " + state + " @" + positionInWidget;
    }

    public static final class Builder {

        private final int id;
        private final State state;
        private Point positionInWidget;
        private Point positionInScreen;
        private double radiusX;
        private double radiusY;
        private double rotationAngle;
        private double force;

        private Builder(int id, Point positionInScreen, State state) {
            this.id = id;
            this.positionInScreen = Objects.requireNonNull(positionInScreen);
            this.positionInWidget = Point.empty();
            this.state = Objects.requireNonNull(state);
        }

        public Builder positionInScreen(Point value) {
            this.positionInScreen = Objects.requireNonNull(value);
            return this;
        }

        public Builder positionInWidget(Point value) {
            this.positionInWidget = Objects.requireNonNull(value);
            return this;
        }

        public Builder radiusX(float value) {
            this.radiusX = value;
            return this;
        }

        public Builder radiusY(float value) {
            this.radiusY = value;
            return this;
        }

        public Builder rotationAngle(float value) {
            this.rotationAngle = value;
            return this;
        }

        public Builder force(float value) {
            this.force = value;
            return this;
        }

        public TouchPoint build() {
            return new TouchPoint(this);
        }
    }
}
