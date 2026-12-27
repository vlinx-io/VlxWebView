package io.vlinx.webview.integration;

import io.vlinx.webview.zoom.ZoomLevel;
import java.util.HashSet;
import java.util.List;

/** ZoomLevel values/value/equals/hashCode/toString; pure value checks, no browser. */
public final class ZoomLevelValueAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    public static void main(String[] args) {
        List<ZoomLevel> values = ZoomLevel.values();
        ZoomLevel[] expected = {ZoomLevel.P_25, ZoomLevel.P_33, ZoomLevel.P_50, ZoomLevel.P_67, ZoomLevel.P_75,
                ZoomLevel.P_80, ZoomLevel.P_90, ZoomLevel.P_100, ZoomLevel.P_110, ZoomLevel.P_125, ZoomLevel.P_150,
                ZoomLevel.P_175, ZoomLevel.P_200, ZoomLevel.P_250, ZoomLevel.P_300, ZoomLevel.P_400, ZoomLevel.P_500};
        check("values has the 17 predefined levels in order", values.equals(List.of(expected)));
        try {
            values.add(ZoomLevel.P_100);
            throw new AssertionError("values must be immutable");
        } catch (UnsupportedOperationException ok) {
            check("values is immutable (add)", true);
        }
        try {
            values.set(0, ZoomLevel.P_500);
            throw new AssertionError("values must be immutable");
        } catch (UnsupportedOperationException ok) {
            check("values is immutable (set)", true);
        }
        check("values returns the same content each call", ZoomLevel.values().equals(values));

        int[] percents = {25, 33, 50, 67, 75, 80, 90, 100, 110, 125, 150, 175, 200, 250, 300, 400, 500};
        for (int i = 0; i < expected.length; i++) {
            check("P_" + percents[i] + " value is its fraction",
                    Math.round(expected[i].value() * 100) == percents[i]);
            check("P_" + percents[i] + " toString names its percentage",
                    expected[i].toString().contains(String.valueOf(percents[i])));
        }
        check("P_100 value is exactly 1.0", ZoomLevel.P_100.value() == 1.0);
        check("P_25 value is exactly 0.25", ZoomLevel.P_25.value() == 0.25);
        check("custom value kept", ZoomLevel.of(1.37).value() == 1.37);
        check("zero allowed and kept", ZoomLevel.of(0.0).value() == 0.0);

        // equals / hashCode contract.
        ZoomLevel a = ZoomLevel.of(1.37), b = ZoomLevel.of(1.37), c = ZoomLevel.of(1.37);
        check("equals reflexive", a.equals(a));
        check("equals symmetric", a.equals(b) && b.equals(a));
        check("equals transitive", a.equals(b) && b.equals(c) && a.equals(c));
        check("equal values have equal hashCode", a.hashCode() == b.hashCode());
        check("of(constant value) equals the constant", ZoomLevel.of(1.25).equals(ZoomLevel.P_125)
                && ZoomLevel.of(1.25).hashCode() == ZoomLevel.P_125.hashCode());
        check("different levels not equal", !ZoomLevel.P_100.equals(ZoomLevel.P_110));
        check("not equal to null", !ZoomLevel.P_100.equals(null));
        check("not equal to another type", !ZoomLevel.P_100.equals(1.0));
        check("all predefined levels distinct", new HashSet<>(values).size() == 17);
        check("hashCode stable", ZoomLevel.P_150.hashCode() == ZoomLevel.P_150.hashCode());

        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
