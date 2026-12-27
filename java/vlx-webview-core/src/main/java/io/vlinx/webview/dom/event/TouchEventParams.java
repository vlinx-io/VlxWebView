package io.vlinx.webview.dom.event;

import io.vlinx.webview.ui.KeyModifiers;
import io.vlinx.webview.ui.TouchPoint;

import java.util.List;
import java.util.Objects;

/**
 * Parameters for constructing a synthetic DOM touch event on the Java side. JxBrowser provides
 * a read-only interface without a builder; we additionally expose a {@link Builder} for use with
 * {@link io.vlinx.webview.dom.Document#createTouchEvent}.
 */
public interface TouchEventParams extends UiEventModifierParams {

    static Builder newBuilder(List<TouchPoint> touches) {
        return new Builder(touches);
    }

    /** All touch points currently in contact with the touch surface. */
    List<TouchPoint> touches();

    /** Touch points whose state changed in this event. */
    List<TouchPoint> changedTouches();

    /** Touch points currently on the target element. */
    List<TouchPoint> targetTouches();

    final class Builder {

        private UiEventModifierParams modifierParams = UiEventModifierParams.newBuilder().build();
        private final List<TouchPoint> touches;
        private List<TouchPoint> changedTouches;
        private List<TouchPoint> targetTouches;

        Builder(List<TouchPoint> touches) {
            this.touches = List.copyOf(touches);
        }

        public Builder uiEventModifierParams(UiEventModifierParams value) {
            this.modifierParams = Objects.requireNonNull(value);
            return this;
        }

        public Builder keyModifiers(KeyModifiers value) {
            this.modifierParams = UiEventModifierParams.newBuilder()
                    .eventParams(modifierParams).keyModifiers(value).build();
            return this;
        }

        /** Defaults to {@code touches} when omitted. */
        public Builder changedTouches(List<TouchPoint> value) {
            this.changedTouches = List.copyOf(value);
            return this;
        }

        /** Defaults to {@code touches} when omitted. */
        public Builder targetTouches(List<TouchPoint> value) {
            this.targetTouches = List.copyOf(value);
            return this;
        }

        public TouchEventParams build() {
            return new ParamsImpl.Touch(modifierParams.isBubbles(), modifierParams.isCancelable(),
                    modifierParams.keyModifiers(), touches,
                    changedTouches == null ? touches : changedTouches,
                    targetTouches == null ? touches : targetTouches);
        }
    }
}
