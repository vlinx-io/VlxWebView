package io.vlinx.webview.ui;

/** The pressed state of the primary, middle and secondary mouse buttons. */
public interface MouseModifiers {
    static Builder newBuilder() {
        return new Builder();
    }

    default boolean isPrimaryButtonDown() {
        return ((MouseModifiersValue) this).primaryButtonDown();
    }

    default boolean isMiddleButtonDown() {
        return ((MouseModifiersValue) this).middleButtonDown();
    }

    default boolean isSecondaryButtonDown() {
        return ((MouseModifiersValue) this).secondaryButtonDown();
    }

    final class Builder {
        private boolean primary;
        private boolean middle;
        private boolean secondary;

        private Builder() {}

        public Builder primaryButtonDown(boolean value) {
            primary = value;
            return this;
        }

        public Builder middleButtonDown(boolean value) {
            middle = value;
            return this;
        }

        public Builder secondaryButtonDown(boolean value) {
            secondary = value;
            return this;
        }

        public MouseModifiers build() {
            return new MouseModifiersValue(primary, middle, secondary);
        }
    }
}

final class MouseModifiersValue implements MouseModifiers {
    private final boolean primary;
    private final boolean middle;
    private final boolean secondary;

    MouseModifiersValue(boolean primary, boolean middle, boolean secondary) {
        this.primary = primary;
        this.middle = middle;
        this.secondary = secondary;
    }

    boolean primaryButtonDown() { return primary; }
    boolean middleButtonDown() { return middle; }
    boolean secondaryButtonDown() { return secondary; }
}
