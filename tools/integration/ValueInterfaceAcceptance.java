package io.vlinx.webview.integration;

import io.vlinx.webview.ui.Color;
import io.vlinx.webview.ui.Point;
import io.vlinx.webview.ui.Rect;
import io.vlinx.webview.ui.Size;
import java.lang.reflect.Modifier;

/** Customer implementations and public default dispatch; no browser or GUI. */
public final class ValueInterfaceAcceptance {
    private static int checks;

    private static void check(String label, boolean condition) {
        if (!condition) throw new AssertionError(label);
        checks++;
        System.out.println("PASS " + label);
    }

    private static void rejects(String label, Class<? extends RuntimeException> expected, Runnable action) {
        try {
            action.run();
            throw new AssertionError(label + " did not reject");
        } catch (RuntimeException error) {
            check(label, expected.isInstance(error));
        }
    }

    private static boolean defaults(Class<?> type, String... methods) throws ReflectiveOperationException {
        for (String method : methods) if (!type.getMethod(method).isDefault()) return false;
        return true;
    }

    private record ClientPoint(int x, int y) implements Point {}
    private record ClientSize(int width, int height) implements Size {}
    private record ClientRect(Point origin, Size size) implements Rect {}
    private record ClientColor(float red, float green, float blue, float alpha) implements Color {}

    public static void main(String[] args) throws Exception {
        check("public Point interface", Point.class.isInterface());
        check("public Size interface", Size.class.isInterface());
        check("public Rect interface", Rect.class.isInterface());
        check("public Color interface", Color.class.isInterface());
        check("Builder remains public final class", !Color.Builder.class.isInterface()
                && Modifier.isPublic(Color.Builder.class.getModifiers())
                && Modifier.isFinal(Color.Builder.class.getModifiers()));
        check("Point public default getters", defaults(Point.class, "x", "y"));
        check("Size public default members", defaults(Size.class, "width", "height", "isEmpty"));
        check("Rect public default members", defaults(Rect.class, "origin", "size", "x", "y", "width", "height", "center"));
        check("Color public default members", defaults(Color.class, "red", "green", "blue", "alpha", "isValid", "toHexRGB", "toHexRGBA"));

        Point point = new ClientPoint(-8, -6);
        Size size = new ClientSize(5, 7);
        Rect rect = new ClientRect(point, size);
        Color color = new ClientColor(1f, 0f, 0.5f, 0.25f);
        check("customer Point getters", point.x() == -8 && point.y() == -6);
        check("customer Size empty default", new ClientSize(0, 0).isEmpty());
        check("customer Size single zero not empty", !new ClientSize(0, 7).isEmpty());
        check("customer Rect derived defaults", rect.x() == -8 && rect.y() == -6
                && rect.width() == 5 && rect.height() == 7 && rect.center().equals(Point.of(-6, -3)));
        check("customer Color RGB default", color.toHexRGB().equals("#ff0080"));
        check("customer Color RGBA default", color.toHexRGBA().equals("#ff008040"));
        check("customer Color valid default", color.isValid());
        Color invalid = new ClientColor(1f, 0f, 0f, Float.NaN);
        check("customer Color invalid default", !invalid.isValid());
        rejects("invalid customer RGB rejects", IllegalArgumentException.class, invalid::toHexRGB);
        rejects("invalid customer RGBA rejects", IllegalArgumentException.class, invalid::toHexRGBA);

        // Same-version defaults cast to an internal value implementation; clients override base getters.
        rejects("empty Point implementation cast", ClassCastException.class, () -> new Point() {}.x());
        rejects("empty Size implementation cast", ClassCastException.class, () -> new Size() {}.width());
        rejects("empty Rect implementation cast", ClassCastException.class, () -> new Rect() {}.origin());
        rejects("empty Color implementation cast", ClassCastException.class, () -> new Color() {}.red());
        check("Point factory implementation", Point.of(-3, 4).x() == -3 && Point.of(-3, 4).y() == 4);
        check("Size factory implementation", Size.of(5, 7).width() == 5 && Size.of(5, 7).height() == 7);
        Rect factoryRect = Rect.of(-8, -6, 5, 7);
        check("Rect factory implementation", factoryRect.origin().equals(Point.of(-8, -6))
                && factoryRect.size().equals(Size.of(5, 7)) && factoryRect.center().equals(Point.of(-6, -3)));
        Color factoryColor = Color.rgba(1f, 0f, 0.5f, 0.25f);
        check("Color factory implementation", factoryColor.red() == 1f && factoryColor.green() == 0f
                && factoryColor.blue() == 0.5f && factoryColor.alpha() == 0.25f);
        check("ARGB extension retained", Color.ofArgb(0x40ff0080).toArgb() == 0x40ff0080);
        check("Builder returns interface value", Color.newBuilder().red(1f).green(0f).blue(0.5f).alpha(0.25f)
                .build().toHexRGBA().equals("#ff008040"));
        check("factory accepts customer values", Rect.of(point, size).center().equals(rect.center()));
        Rect override = new Rect() {
            public Point origin() { return point; }
            public Size size() { return size; }
            public int x() { return 100; }
        };
        check("Rect center uses public override", override.center().equals(Point.of(102, -3)));
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
