package io.vlinx.webview;

import io.vlinx.webview.js.JsAccessible;
import io.vlinx.webview.js.JsAccessibleTypes;
import io.vlinx.webview.js.NotSupportedTypeException;
import io.vlinx.webview.js.TypeNotPublicException;
import io.vlinx.webview.protocol.BodyWriter;

import java.util.Arrays;
import java.util.List;

/** Synthetic Java object access boundary acceptance test; does not prove page field access or synchronous IPC return support. */
public final class JavaAccessAcceptance {
    private static int checks;
    private interface Action { void run() throws Exception; }

    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        checks++;
        System.out.println("PASS " + name);
    }

    private static void rejects(String name, Class<? extends Throwable> type, Action action) throws Exception {
        try { action.run(); }
        catch (Throwable error) {
            if (!type.isInstance(error)) throw new AssertionError(name, error);
            check(name, true);
            return;
        }
        throw new AssertionError(name);
    }

    private static Object invoke(Object value, String method, Object... arguments) throws Exception {
        return JavaMembers.invoke(value, method, Arrays.asList(arguments));
    }

    @JsAccessible public static class ApprovedBase {
        public String allowed() { return "base"; }
        public static String staticMember() { return "static"; }
        private String privateMember() { return "private"; }
    }
    public static final class Child extends ApprovedBase {
        @Override public String allowed() { return "override"; }
        public String extra() { return "extra"; }
    }
    public static class ClosedBase { public String inherited() { return "closed"; } }
    @JsAccessible public static final class ApprovedChild extends ClosedBase {
        public String own() { return "own"; }
    }
    @JsAccessible public interface ApprovedInterface { String allowed(); }
    private static final class PrivateImplementation implements ApprovedInterface {
        @Override public String allowed() { return "interface"; }
        public String extra() { return "extra"; }
    }
    public static final class Selected {
        @JsAccessible public String allowed() { return "selected"; }
        public String hidden() { return "hidden"; }
        @JsAccessible public static String staticMember() { return "static"; }
    }
    @JsAccessible public static final class Empty { }
    public static final class Explicit { public String allowed() { return "explicit"; } }
    public enum InvalidEnum { VALUE }
    public @interface InvalidAnnotation { }
    public class NonStaticNested { }
    @JsAccessible public record ApprovedRecord(String text) { }
    @JsAccessible public static final class Numeric {
        public int integer(int value) { return value; }
        public long longInteger(long value) { return value; }
        public float floating(float value) { return value; }
        public String preferred(double value) { return "double"; }
        public String preferred(int value) { return "int"; }
        public String ambiguous(int value) { return "int"; }
        public String ambiguous(long value) { return "long"; }
        public String string(String value) { return value; }
        public String nullable(String value) { return value == null ? "null" : value; }
        public void failure() { throw new IllegalStateException("Synthetic Java access failure"); }
    }
    @JsAccessible public static final class Collision {
        public String item = "field";
        public String item() { return "method"; }
    }

    public static void main(String[] args) throws Exception {
        check("annotation permission is not counted in runtime registry queries", !JsAccessibleTypes.isAccessible(ApprovedBase.class));
        check("approved empty type can be injected", JavaMembers.canInject(Empty.class));
        check("approved method on subclass preserves dynamic override", "override".equals(invoke(new Child(), "allowed")));
        rejects("ancestor approval does not expose newly added subclass methods", NoSuchMethodException.class, () -> invoke(new Child(), "extra"));
        rejects("static methods are not exported", NoSuchMethodException.class, () -> invoke(new Child(), "staticMember"));
        rejects("private methods are not exported", NoSuchMethodException.class, () -> invoke(new Child(), "privateMember"));
        check("method declared on approved subclass can be invoked", "own".equals(invoke(new ApprovedChild(), "own")));
        rejects("subclass annotation does not expose unapproved inherited methods", NoSuchMethodException.class, () -> invoke(new ApprovedChild(), "inherited"));
        check("approved public interface allows non-public implementation", "interface".equals(invoke(new PrivateImplementation(), "allowed")));
        rejects("interface approval does not expose extra implementation methods", NoSuchMethodException.class, () -> invoke(new PrivateImplementation(), "extra"));
        check("method-level annotation allows type injection", JavaMembers.canInject(Selected.class));
        check("individually approved method can be invoked", "selected".equals(invoke(new Selected(), "allowed")));
        rejects("method annotation does not expose sibling members", NoSuchMethodException.class, () -> invoke(new Selected(), "hidden"));
        rejects("annotated static method is not exported", NoSuchMethodException.class, () -> invoke(new Selected(), "staticMember"));
        check("record accessor is approved", "record".equals(invoke(new ApprovedRecord("record"), "text")));
        check("record generated method is approved", invoke(new ApprovedRecord("record"), "hashCode") instanceof Integer);

        JsAccessibleTypes.makeAccessible(Explicit.class);
        try {
            check("explicit type registered accurately", JsAccessibleTypes.isAccessible(Explicit.class));
            check("explicit registration exposes declared instance methods", "explicit".equals(invoke(new Explicit(), "allowed")));
        } finally { JsAccessibleTypes.makeInaccessible(Explicit.class); }
        check("explicit removal takes effect", !JsAccessibleTypes.isAccessible(Explicit.class) && !JavaMembers.canInject(Explicit.class));
        JsAccessibleTypes.makeInaccessible(ApprovedBase.class);
        check("removing registration does not revoke annotation permission", JavaMembers.canInject(ApprovedBase.class));
        rejects("enum registration rejected", NotSupportedTypeException.class, () -> JsAccessibleTypes.makeAccessible(InvalidEnum.class));
        rejects("annotation type registration rejected", NotSupportedTypeException.class, () -> JsAccessibleTypes.makeAccessible(InvalidAnnotation.class));
        rejects("non-public type registration rejected", TypeNotPublicException.class, () -> JsAccessibleTypes.makeAccessible(PrivateImplementation.class));
        rejects("non-static inner class registration rejected", NotSupportedTypeException.class, () -> JsAccessibleTypes.makeAccessible(NonStaticNested.class));
        rejects("null type registration rejected", NullPointerException.class, () -> JsAccessibleTypes.makeAccessible((Class<?>) null));
        rejects("invalid batch does not partially register", NotSupportedTypeException.class, () -> JsAccessibleTypes.makeAccessible(Explicit.class, InvalidEnum.class));
        check("invalid batch leaves registry unchanged", !JsAccessibleTypes.isAccessible(Explicit.class));

        Numeric numeric = new Numeric();
        check("lossless integer conversion to primitive int", Integer.valueOf(7).equals(invoke(numeric, "integer", 7)));
        rejects("fractional number is not truncated to integer", NoSuchMethodException.class, () -> invoke(numeric, "integer", 1.5));
        rejects("out-of-range integer is not narrowed", NoSuchMethodException.class, () -> invoke(numeric, "integer", 0x1p31));
        rejects("NaN is not converted to integer", NoSuchMethodException.class, () -> invoke(numeric, "integer", Double.NaN));
        check("lossless conversion of long lower bound", Long.valueOf(Long.MIN_VALUE).equals(invoke(numeric, "longInteger", -0x1p63)));
        rejects("long upper bound does not overflow", NoSuchMethodException.class, () -> invoke(numeric, "longInteger", 0x1p63));
        check("exact float conversion", Float.valueOf(0.5f).equals(invoke(numeric, "floating", 0.5)));
        rejects("float conversion does not lose precision", NoSuchMethodException.class, () -> invoke(numeric, "floating", 0.1));
        check("primary Number mapping takes precedence over integer fallback", "double".equals(invoke(numeric, "preferred", 7)));
        rejects("multiple lossless overloads explicitly rejected", IllegalArgumentException.class, () -> invoke(numeric, "ambiguous", 7));
        rejects("number is not coerced to string", NoSuchMethodException.class, () -> invoke(numeric, "string", 7));
        check("null matches reference parameter", "null".equals(invoke(numeric, "nullable", (Object) null)));
        rejects("null does not match primitive parameter", NoSuchMethodException.class, () -> invoke(numeric, "integer", (Object) null));
        rejects("method and field with same name explicitly rejected", IllegalArgumentException.class, () -> invoke(new Collision(), "item"));
        rejects("business exception preserved instead of reflection wrapper", IllegalStateException.class, () -> invoke(numeric, "failure"));
        rejects("Long.MIN_VALUE cannot bypass JS Number boundary", IllegalArgumentException.class,
                () -> JsValues.write(new BodyWriter(), Long.MIN_VALUE));
        System.out.println("RESULT " + checks + " PASS / 0 FAIL");
    }
}
