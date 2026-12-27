package io.vlinx.webview.ui;

/**
 * Keyboard modifier states active when an input event occurs, aligned with JxBrowser's
 * {@code com.teamdev.jxbrowser.ui.KeyModifiers}.
 */
public record KeyModifiers(boolean altDown,
                           boolean altGraphDown,
                           boolean shiftDown,
                           boolean controlDown,
                           boolean metaDown) {

    /** No modifier keys pressed. */
    public static final KeyModifiers NONE =
            new KeyModifiers(false, false, false, false, false);

    public static Builder newBuilder() { return new Builder(); }

    public static final class Builder {
        private boolean alt, altGraph, shift, control, meta;
        private Builder() { }
        public Builder altDown(boolean value) { alt = value; return this; }
        public Builder altGraphDown(boolean value) { altGraph = value; return this; }
        public Builder shiftDown(boolean value) { shift = value; return this; }
        public Builder controlDown(boolean value) { control = value; return this; }
        public Builder metaDown(boolean value) { meta = value; return this; }
        public KeyModifiers build() { return new KeyModifiers(alt, altGraph, shift, control, meta); }
    }

    public boolean isAltDown() {
        return altDown;
    }

    public boolean isAltGraphDown() {
        return altGraphDown;
    }

    public boolean isShiftDown() {
        return shiftDown;
    }

    public boolean isControlDown() {
        return controlDown;
    }

    public boolean isMetaDown() {
        return metaDown;
    }
}
