package io.vlinx.webview.dom.event;

import io.vlinx.webview.ui.KeyModifiers;

import java.util.Objects;

/**
 * Event parameters carrying keyboard modifier state; base interface for mouse, keyboard, wheel,
 * and touch event parameters.
 */
public interface UiEventModifierParams extends EventParams {

    static Builder newBuilder() {
        return new Builder();
    }

    KeyModifiers keyModifiers();

    final class Builder {

        private EventParams eventParams = EventParams.newBuilder().build();
        private KeyModifiers keyModifiers = KeyModifiers.NONE;

        Builder() {
        }

        public Builder eventParams(EventParams value) {
            this.eventParams = Objects.requireNonNull(value);
            return this;
        }

        public Builder keyModifiers(KeyModifiers value) {
            this.keyModifiers = Objects.requireNonNull(value);
            return this;
        }

        public UiEventModifierParams build() {
            return new ParamsImpl.Ui(eventParams.isBubbles(), eventParams.isCancelable(),
                    keyModifiers);
        }
    }
}
