package io.vlinx.webview;

import io.vlinx.webview.js.JsAccessible;
import io.vlinx.webview.js.JsAccessibleTypes;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Access boundary for methods and fields on injected Java objects; preserves asynchronous control-channel return semantics. */
final class JavaMembers {
    private record Signature(String name, List<Class<?>> parameters) { }
    private record Members(List<Method> methods, List<Field> fields) { }
    private record Invocation(Method method, Object[] arguments) { }

    static boolean canInject(Class<?> type) {
        if (approvedType(type, new HashSet<>())) return true;
        Members members = members(type);
        return !members.methods().isEmpty() || !members.fields().isEmpty();
    }

    private static boolean approvedType(Class<?> type, Set<Class<?>> visited) {
        if (type == null || !visited.add(type)) return false;
        if (publicType(type) && !type.isEnum() && !type.isAnnotation()
                && (type.isAnnotationPresent(JsAccessible.class) || JsAccessibleTypes.isAccessible(type))) return true;
        if (approvedType(type.getSuperclass(), visited)) return true;
        for (Class<?> iface : type.getInterfaces()) if (approvedType(iface, visited)) return true;
        return false;
    }

    static Object invoke(Object target, String name, List<Object> arguments) throws Exception {
        Members members = members(target.getClass());
        List<Method> named = members.methods().stream()
                .filter(method -> method.getName().equals(name)).toList();
        boolean field = members.fields().stream().anyMatch(member -> member.getName().equals(name));
        if (field && !named.isEmpty()) throw new IllegalArgumentException("Java member name is ambiguous: " + name);
        List<Invocation> candidates = candidates(named, arguments, false);
        if (candidates.isEmpty()) candidates = candidates(named, arguments, true);
        if (candidates.size() > 1) throw new IllegalArgumentException("Java method call is ambiguous: " + name);
        if (candidates.isEmpty()) throw new NoSuchMethodException("No accessible Java method accepts these arguments: " + name);
        Invocation call = candidates.get(0);
        try {
            // Invoke through the approved public declaration so public interfaces can back non-public implementation classes.
            return call.method().invoke(target, call.arguments());
        } catch (InvocationTargetException error) {
            if (error.getCause() instanceof Exception cause) throw cause;
            if (error.getCause() instanceof Error cause) throw cause;
            throw error;
        }
    }

    private static Members members(Class<?> type) {
        Map<Signature, Method> methods = new LinkedHashMap<>();
        List<Field> fields = new ArrayList<>();
        collect(type, new HashSet<>(), methods, fields);
        return new Members(List.copyOf(methods.values()), List.copyOf(fields));
    }

    private static void collect(Class<?> type, Set<Class<?>> visited,
                                Map<Signature, Method> methods, List<Field> fields) {
        if (type == null || !visited.add(type)) return;
        if (publicType(type) && !type.isEnum() && !type.isAnnotation()) {
            boolean all = type.isAnnotationPresent(JsAccessible.class) || JsAccessibleTypes.isAccessible(type);
            for (Method method : type.getDeclaredMethods()) {
                if (publicInstance(method.getModifiers()) && !method.isBridge() && !method.isSynthetic()
                        && (all || method.isAnnotationPresent(JsAccessible.class))) {
                    methods.putIfAbsent(new Signature(method.getName(), Arrays.asList(method.getParameterTypes())), method);
                }
            }
            for (Field field : type.getDeclaredFields()) {
                if (publicInstance(field.getModifiers()) && !field.isSynthetic()
                        && (all || field.isAnnotationPresent(JsAccessible.class))) fields.add(field);
            }
        }
        collect(type.getSuperclass(), visited, methods, fields);
        for (Class<?> iface : type.getInterfaces()) collect(iface, visited, methods, fields);
    }

    private static boolean publicType(Class<?> type) {
        if (type.isMemberClass() && !Modifier.isStatic(type.getModifiers())) return false;
        for (Class<?> owner = type; owner != null; owner = owner.getEnclosingClass()) {
            if (!Modifier.isPublic(owner.getModifiers())) return false;
        }
        return true;
    }

    private static boolean publicInstance(int modifiers) {
        return Modifier.isPublic(modifiers) && !Modifier.isStatic(modifiers);
    }

    private static List<Invocation> candidates(List<Method> methods, List<Object> values, boolean numeric) {
        List<Invocation> result = new ArrayList<>();
        for (Method method : methods) {
            if (method.getParameterCount() != values.size()) continue;
            Object[] converted = new Object[values.size()];
            boolean accepted = true;
            for (int i = 0; i < converted.length; i++) {
                try {
                    converted[i] = convert(values.get(i), method.getParameterTypes()[i], numeric);
                } catch (IllegalArgumentException error) {
                    accepted = false;
                    break;
                }
            }
            if (accepted) result.add(new Invocation(method, converted));
        }
        return result;
    }

    private static Object convert(Object value, Class<?> type, boolean numeric) {
        // Both INT and DOUBLE on the control channel represent JavaScript Number; method dispatch uses Double as the canonical mapping.
        if (value instanceof Number number) value = number.doubleValue();
        if (value == null && !type.isPrimitive()) return null;
        if (value != null && type.isInstance(value)) return value;
        if (type == boolean.class && value instanceof Boolean) return value;
        if (type == double.class && value instanceof Double) return value;
        if (numeric && type.isPrimitive() && value instanceof Double number) {
            double d = number;
            if (type == float.class) {
                float f = (float) d;
                if ((double) f == d || Double.isNaN(d)) return f;
            }
            if (Double.isFinite(d) && Math.rint(d) == d) {
                if (type == byte.class && d >= Byte.MIN_VALUE && d <= Byte.MAX_VALUE) return (byte) d;
                if (type == short.class && d >= Short.MIN_VALUE && d <= Short.MAX_VALUE) return (short) d;
                if (type == int.class && d >= Integer.MIN_VALUE && d <= Integer.MAX_VALUE) return (int) d;
                if (type == long.class && d >= -0x1p63 && d < 0x1p63) return (long) d;
            }
        }
        throw new IllegalArgumentException("Java argument type mismatch");
    }

    private JavaMembers() { }
}
