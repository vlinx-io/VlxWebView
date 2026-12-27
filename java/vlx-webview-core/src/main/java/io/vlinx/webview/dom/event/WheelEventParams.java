package io.vlinx.webview.dom.event;

import java.util.Objects;

/** Parameters for constructing a synthetic DOM wheel event on the Java side. */
public interface WheelEventParams extends MouseEventParams {

    static Builder newBuilder() {
        return new Builder();
    }

    double deltaX();

    double deltaY();

    WheelEvent.DeltaMode deltaMode();

    final class Builder {

        private MouseEventParams mouseParams = MouseEventParams.newBuilder().build();
        private double deltaX;
        private double deltaY;
        private WheelEvent.DeltaMode deltaMode = WheelEvent.DeltaMode.PIXEL;

        Builder() {
        }

        public Builder mouseEventParams(MouseEventParams value) {
            this.mouseParams = Objects.requireNonNull(value);
            return this;
        }

        public Builder deltaX(double value) {
            this.deltaX = value;
            return this;
        }

        public Builder deltaY(double value) {
            this.deltaY = value;
            return this;
        }

        public Builder deltaMode(WheelEvent.DeltaMode value) {
            this.deltaMode = Objects.requireNonNull(value);
            return this;
        }

        public WheelEventParams build() {
            return new ParamsImpl.Wheel(mouseParams.isBubbles(), mouseParams.isCancelable(),
                    mouseParams.keyModifiers(), mouseParams.clientLocation(),
                    mouseParams.screenLocation(), mouseParams.button(), mouseParams.clickCount(),
                    deltaX, deltaY, deltaMode);
        }
    }
}
