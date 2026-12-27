package io.vlinx.webview.ui.event;

import io.vlinx.webview.ui.KeyCode;
import io.vlinx.webview.ui.KeyLocation;
import io.vlinx.webview.ui.KeyModifiers;

import java.util.Objects;

/** A key-press event dispatched via {@code Browser.dispatch(KeyPressed)}, aligned with JxBrowser's {@code ui.event.KeyPressed}. */
public final class KeyPressed implements KeyEvent {

    private final KeyCode keyCode;
    private final KeyModifiers keyModifiers;
    private final KeyLocation keyLocation;
    private final char keyChar;

    private KeyPressed(Builder builder) {
        this.keyCode = builder.keyCode;
        this.keyModifiers = builder.keyModifiers;
        this.keyLocation = builder.keyLocation;
        this.keyChar = builder.keyChar;
    }

    public static Builder newBuilder(KeyCode keyCode) {
        return new Builder(keyCode);
    }

    @Override
    public KeyCode keyCode() {
        return keyCode;
    }

    /** Defaults to {@link KeyModifiers#NONE} if unset. */
    @Override
    public KeyModifiers keyModifiers() {
        return keyModifiers;
    }

    /** Defaults to {@link KeyLocation#STANDARD} if unset. */
    @Override
    public KeyLocation keyLocation() {
        return keyLocation;
    }

    /** Returns the character associated with the pressed key, or {@code 0} when pressing a modifier key alone. */
    public char keyChar() {
        return keyChar;
    }

    /** Mutable builder whose setters modify and return {@code this}; not thread-safe. */
    public static final class Builder {

        private final KeyCode keyCode;
        private KeyModifiers keyModifiers = KeyModifiers.NONE;
        private KeyLocation keyLocation = KeyLocation.STANDARD;
        private char keyChar;

        private Builder(KeyCode keyCode) {
            this.keyCode = Objects.requireNonNull(keyCode, "keyCode");
        }

        public Builder keyModifiers(KeyModifiers value) {
            this.keyModifiers = Objects.requireNonNull(value, "keyModifiers");
            return this;
        }

        public Builder keyLocation(KeyLocation value) {
            this.keyLocation = Objects.requireNonNull(value, "keyLocation");
            return this;
        }

        public Builder keyChar(char value) {
            this.keyChar = value;
            return this;
        }

        public KeyPressed build() {
            return new KeyPressed(this);
        }
    }
}
