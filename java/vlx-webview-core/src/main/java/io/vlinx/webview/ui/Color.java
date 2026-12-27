package io.vlinx.webview.ui;

/**
 * An RGBA color whose four channels are floating-point values in the range {@code [0, 1]}.
 *
 * <p>{@link #toHexRGB()} formats {@code #rrggbb} for foreground and background editor commands;
 * {@link #toArgb()} packs {@code 0xAARRGGBB} as accepted by {@code BrowserSettings.backgroundColor(int)}.
 */
public interface Color {

    public static Builder newBuilder() {
        return new Builder();
    }

    public static Color rgba(float red, float green, float blue, float alpha) {
        requireChannel(red); requireChannel(green); requireChannel(blue); requireChannel(alpha);
        return new ColorValue(red, green, blue, alpha);
    }

    /** Creates an opaque RGB color ({@code alpha = 1.0f}). */
    public static Color rgb(float red, float green, float blue) {
        return rgba(red, green, blue, 1f);
    }

    /** Creates a color from a {@code 0xAARRGGBB} integer. */
    public static Color ofArgb(int argb) {
        return rgba(((argb >> 16) & 0xFF) / 255f, ((argb >> 8) & 0xFF) / 255f,
                (argb & 0xFF) / 255f, ((argb >>> 24) & 0xFF) / 255f);
    }

    /** Returns {@code true} if all four channels are within {@code [0, 1]}. */
    default boolean isValid() {
        return inRange(red()) && inRange(green()) && inRange(blue()) && inRange(alpha());
    }

    private static boolean inRange(float value) {
        return value >= 0f && value <= 1f && !Float.isNaN(value);
    }

    private static void requireChannel(float value) {
        if (!inRange(value)) throw new IllegalArgumentException("Color channel must be between 0 and 1");
    }

    default float red() {
        return ((ColorValue) this).red();
    }

    default float green() {
        return ((ColorValue) this).green();
    }

    default float blue() {
        return ((ColorValue) this).blue();
    }

    default float alpha() {
        return ((ColorValue) this).alpha();
    }

    /** {@code #rrggbbaa} */
    default String toHexRGBA() {
        return toHexRGB() + hex(alpha());
    }

    /** {@code #rrggbb} */
    default String toHexRGB() {
        if (!isValid()) throw new IllegalArgumentException("Invalid color channel value");
        return "#" + hex(red()) + hex(green()) + hex(blue());
    }

    /** {@code 0xAARRGGBB} */
    default int toArgb() {
        return (byteOf(alpha()) << 24) | (byteOf(red()) << 16) | (byteOf(green()) << 8) | byteOf(blue());
    }

    private static int byteOf(float value) {
        return (int) Math.round((double) value * 255.0);
    }

    private static String hex(float value) {
        return String.format("%02x", byteOf(value));
    }

    public static final class Builder {

        private float red;
        private float green;
        private float blue;
        private float alpha = 1f;

        private Builder() {
        }

        public Builder red(float value) {
            requireChannel(value);
            this.red = value;
            return this;
        }

        public Builder green(float value) {
            requireChannel(value);
            this.green = value;
            return this;
        }

        public Builder blue(float value) {
            requireChannel(value);
            this.blue = value;
            return this;
        }

        public Builder alpha(float value) {
            requireChannel(value);
            this.alpha = value;
            return this;
        }

        public Color build() {
            return Color.rgba(red, green, blue, alpha);
        }
    }
}

record ColorValue(float red, float green, float blue, float alpha) implements Color {
    @Override
    public boolean equals(Object other) {
        return other instanceof Color that && toArgb() == that.toArgb();
    }

    @Override
    public int hashCode() {
        return toArgb();
    }

    @Override
    public String toString() {
        return toHexRGBA();
    }
}
