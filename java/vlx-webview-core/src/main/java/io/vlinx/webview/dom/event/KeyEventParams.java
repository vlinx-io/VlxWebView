package io.vlinx.webview.dom.event;

import java.util.Objects;

/**
 * Parameters for constructing a synthetic DOM keyboard event on the Java side.
 *
 * <p>The physical key can be specified via {@link io.vlinx.webview.dom.DomKeyCode} (matching
 * JxBrowser) or a raw DOM {@code code} string ({@code KeyA}, {@code Enter}), which becomes
 * {@code event.code} in the page.
 */
public interface KeyEventParams extends UiEventModifierParams {

    static Builder newBuilder() {
        return new Builder();
    }

    /** Returns the physical DOM key code name, such as {@code KeyA}. */
    String code();

    /** Returns the character or key string produced, corresponding to {@code event.key} in the page. */
    String character();

    /**
     * Returns the physical key code, or {@link io.vlinx.webview.dom.DomKeyCode#NONE} if unspecified
     * or unrecognized.
     */
    default io.vlinx.webview.dom.DomKeyCode domKeyCode() {
        return io.vlinx.webview.dom.DomKeyCode.ofCode(code());
    }

    final class Builder {

        private UiEventModifierParams modifierParams = UiEventModifierParams.newBuilder().build();
        private String code = "";
        private String character = "";

        Builder() {
        }

        public Builder uiEventModifierParams(UiEventModifierParams value) {
            this.modifierParams = Objects.requireNonNull(value);
            return this;
        }

        public Builder code(String value) {
            this.code = Objects.requireNonNull(value);
            return this;
        }

        /** Specifies the key via {@link io.vlinx.webview.dom.DomKeyCode}; keys without a string code yield an empty code. */
        public Builder domKeyCode(io.vlinx.webview.dom.DomKeyCode value) {
            String text = Objects.requireNonNull(value).code();
            this.code = text == null ? "" : text;
            return this;
        }

        public Builder character(String value) {
            this.character = Objects.requireNonNull(value);
            return this;
        }

        public KeyEventParams build() {
            return new ParamsImpl.Key(modifierParams.isBubbles(), modifierParams.isCancelable(),
                    modifierParams.keyModifiers(), code, character);
        }
    }
}
