package io.vlinx.webview.integration;

import io.vlinx.webview.ui.*;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;

/** Acceptance tests for value types and standalone pixel vectors without launching a browser or window. */
public final class ValueAcceptance {
    private static int passed;
    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError(name);
        passed++; System.out.println("PASS " + name);
    }
    private static boolean invalid(Runnable task) {
        try { task.run(); return false; } catch (IllegalArgumentException expected) { return true; }
    }
    private static boolean nullRejected(Runnable task) {
        try { task.run(); return false; } catch (NullPointerException expected) { return true; }
    }
    public static void main(String[] args) {
        check("Size rejects negative width", invalid(() -> Size.of(-1, 3)));
        check("Size rejects negative height", invalid(() -> Size.of(3, -1)));
        check("Size preserves valid boundaries", Size.of(Integer.MAX_VALUE, 0).width() == Integer.MAX_VALUE);
        check("Size.isEmpty is true only for 0x0", Size.empty().isEmpty() && !Size.of(0, 3).isEmpty() && !Size.of(3, 0).isEmpty());
        check("Rect rejects negative dimensions", invalid(() -> Rect.of(0, 0, -1, 1)) && invalid(() -> Rect.of(1, -1)));
        check("Rect allows negative origin and preserves integer center rule", Rect.of(-3, -5, 3, 3).center().equals(Point.of(-2, -4)));
        check("Rect rejects null size", nullRejected(() -> Rect.of((Size) null)));
        check("FontSizeInPixels rejects negative value", invalid(() -> FontSizeInPixels.of(-1)));
        check("FontSizeInPixels allows zero and Integer.MAX_VALUE", FontSizeInPixels.of(0).value() == 0 && FontSizeInPixels.of(Integer.MAX_VALUE).value() == Integer.MAX_VALUE);
        check("FontName rejects null", nullRejected(() -> FontName.of(null)));
        check("FontName rejects empty and blank strings", invalid(() -> FontName.of("")) && invalid(() -> FontName.of(" \t\n")));
        check("FontName preserves valid name unchanged", FontName.of("Synthetic Font").value().equals("Synthetic Font"));
        check("Color valid boundaries and hex formatting", Color.rgba(1, 0, 0, 0.5f).toHexRGBA().equals("#ff000080") && Color.rgb(0, 1, 0).toHexRGB().equals("#00ff00"));
        check("Color factory rejects out-of-range channels", invalid(() -> Color.rgb(-0.1f, 0, 0)) && invalid(() -> Color.rgba(0, 0, 0, 1.1f)));
        check("Color rejects non-finite inputs", invalid(() -> Color.rgb(Float.NaN, 0, 0)) && invalid(() -> Color.rgb(0, Float.POSITIVE_INFINITY, 0)));
        check("Color builder rejects out-of-range values on all four channels", invalid(() -> Color.newBuilder().red(-1)) && invalid(() -> Color.newBuilder().green(2))
                && invalid(() -> Color.newBuilder().blue(Float.NaN)) && invalid(() -> Color.newBuilder().alpha(Float.NEGATIVE_INFINITY)));
        var builder = Color.newBuilder().red(1);
        Color snapshot = builder.build(); builder.red(0);
        check("Color builder mutations do not affect previously built values", snapshot.red() == 1 && builder.build().red() == 0);
        var modifiers = KeyModifiers.newBuilder().altDown(true).altGraphDown(true).shiftDown(true).controlDown(true).metaDown(true).build();
        check("KeyModifiers builder covers all five channels", modifiers.isAltDown() && modifiers.isAltGraphDown() && modifiers.isShiftDown()
                && modifiers.isControlDown() && modifiers.isMetaDown());
        check("KeyModifiers builder defaults to no modifiers", KeyModifiers.newBuilder().build().equals(KeyModifiers.NONE));
        BufferedImage image = Bitmap.of(3, 1, new byte[]{0, 0, (byte)255, (byte)255,
                (byte)255, 0, 0, (byte)255, 0, 0, (byte)128, (byte)128}).toImage();
        check("BGRA red conversion preserves channel order", image.getRGB(0, 0) == 0xffff0000);
        check("BGRA blue conversion preserves channel order", image.getRGB(1, 0) == 0xff0000ff);
        check("BGRA translucent pixel preserves premultiplication and renders accurately", image.isAlphaPremultiplied() && image.getRGB(2, 0) == 0x80ff0000
                && ((DataBufferInt) image.getRaster().getDataBuffer()).getData()[2] == 0x80800000);
        check("Empty Bitmap conversion returns null", Bitmap.empty().toImage() == null);
        System.out.println("RESULT passed=" + passed + " failed=0");
    }
}
