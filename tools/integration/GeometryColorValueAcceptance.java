package io.vlinx.webview.integration;

import io.vlinx.webview.ui.Color;
import io.vlinx.webview.ui.Point;
import io.vlinx.webview.ui.Rect;
import io.vlinx.webview.ui.Size;

/** Remaining documented geometry and color value contracts; no browser or GUI. */
public final class GeometryColorValueAcceptance {
    private static int checks;

    private static void check(String label, boolean condition) {
        if (!condition) throw new AssertionError(label);
        checks++;
        System.out.println("PASS " + label);
    }

    private static void rect(String label, Rect value, int x, int y, int width, int height) {
        check(label + " x", value.x() == x);
        check(label + " y", value.y() == y);
        check(label + " width", value.width() == width);
        check(label + " height", value.height() == height);
        check(label + " origin", value.origin().equals(Point.of(x, y)));
        check(label + " size", value.size().equals(Size.of(width, height)));
        check(label + " integer center", value.center().equals(Point.of(x + width / 2, y + height / 2)));
    }

    private static void channels(String label, Color value, float red, float green, float blue, float alpha) {
        check(label + " red", value.red() == red);
        check(label + " green", value.green() == green);
        check(label + " blue", value.blue() == blue);
        check(label + " alpha", value.alpha() == alpha);
        check(label + " valid", value.isValid());
    }

    public static void main(String[] args) {
        Size empty = Size.empty();
        check("empty width", empty.width() == 0);
        check("empty height", empty.height() == 0);
        check("empty size", empty.isEmpty());
        Size size = Size.of(5, 7);
        check("size width", size.width() == 5);
        check("size height", size.height() == 7);
        check("positive size not empty", !size.isEmpty());
        check("zero width alone not empty", !Size.of(0, 7).isEmpty());
        check("zero height alone not empty", !Size.of(5, 0).isEmpty());
        rect("empty rect", Rect.empty(), 0, 0, 0, 0);
        rect("size integers", Rect.of(5, 7), 0, 0, 5, 7);
        rect("four integers", Rect.of(-8, -6, 5, 7), -8, -6, 5, 7);
        rect("size object", Rect.of(size), 0, 0, 5, 7);
        Point origin = Point.of(-8, -6);
        rect("point and size", Rect.of(origin, size), -8, -6, 5, 7);

        channels("rgba", Color.rgba(0.25f, 0.5f, 0.75f, 0.125f), 0.25f, 0.5f, 0.75f, 0.125f);
        channels("rgb", Color.rgb(0.25f, 0.5f, 0.75f), 0.25f, 0.5f, 0.75f, 1f);
        Color.Builder first = Color.newBuilder();
        Color.Builder other = Color.newBuilder();
        check("new builder identity", first != other);
        check("red returns same builder", first.red(0.25f) == first);
        check("green returns same builder", first.green(0.5f) == first);
        check("blue returns same builder", first.blue(0.75f) == first);
        check("alpha returns same builder", first.alpha(0.125f) == first);
        Color snapshot = first.build();
        channels("builder current values", snapshot, 0.25f, 0.5f, 0.75f, 0.125f);
        other.red(1f).green(1f).blue(1f).alpha(1f);
        channels("independent builder", other.build(), 1f, 1f, 1f, 1f);
        channels("first builder unaffected", first.build(), 0.25f, 0.5f, 0.75f, 0.125f);
        first.red(0f).green(0f).blue(0f).alpha(0f);
        channels("new builder state", first.build(), 0f, 0f, 0f, 0f);
        channels("old snapshot unchanged", snapshot, 0.25f, 0.5f, 0.75f, 0.125f);
        check("RGB component order", Color.rgb(1f, 0f, 0.5f).toHexRGB().equals("#ff0080"));
        check("RGBA component order", Color.rgba(1f, 0f, 0.5f, 0.25f).toHexRGBA().equals("#ff008040"));
        System.out.println("RESULT " + checks + "/0");
    }
}
