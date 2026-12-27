package io.vlinx.webview.integration;

import io.vlinx.webview.compose.dnd.DragAndDropOptions;

/**
 * compose.dnd.DragAndDropOptions, pure values checked against the JxBrowser 9.5.0 compose jar on this machine: defaults
 * both true; getters and component1/2; copy and copy$default (mask keeps the current values); toString, hashCode and
 * equals exactly as the jar's data class (e.g. (true,false) hashes to 39398).
 */
public final class DragAndDropOptionsAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    public static void main(String[] args) throws Exception {
        DragAndDropOptions defaults = new DragAndDropOptions();
        check("defaults: both enabled, toString as 9.5.0", defaults.getDragAndDropEnabled() && defaults.getExternalDragEnabled()
                && defaults.toString().equals("DragAndDropOptions(dragAndDropEnabled=true, externalDragEnabled=true)"));
        DragAndDropOptions x = new DragAndDropOptions(true, false);
        check("getters and component1/2", x.getDragAndDropEnabled() && !x.getExternalDragEnabled() && x.component1() && !x.component2());
        check("toString and hashCode as 9.5.0 ((true,false) -> 39398)",
                x.toString().equals("DragAndDropOptions(dragAndDropEnabled=true, externalDragEnabled=false)") && x.hashCode() == 39398);
        DragAndDropOptions y = x.copy(false, true);
        check("copy(false,true): equal to a new (false,true), hash 39578 as 9.5.0", y.equals(new DragAndDropOptions(false, true))
                && y.hashCode() == 39578 && !y.equals(x));
        check("hash of (true,true) 39392 and (false,false) 39584 as 9.5.0",
                new DragAndDropOptions(true, true).hashCode() == 39392 && new DragAndDropOptions(false, false).hashCode() == 39584);
        // copy$default is compiler-generated (synthetic): Java source cannot name it, call it the way Kotlin callers do
        java.lang.reflect.Method copyDefault = DragAndDropOptions.class.getMethod("copy$default",
                DragAndDropOptions.class, boolean.class, boolean.class, int.class, Object.class);
        DragAndDropOptions kept = (DragAndDropOptions) copyDefault.invoke(null, x, false, true, 1, null);
        DragAndDropOptions keptBoth = (DragAndDropOptions) copyDefault.invoke(null, x, false, true, 3, null);
        check("copy$default: a set mask bit keeps the current value", kept.equals(new DragAndDropOptions(true, true)) && keptBoth.equals(x));
        check("equals: not equal to null or another type", !x.equals(null) && !x.equals("DragAndDropOptions"));
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
