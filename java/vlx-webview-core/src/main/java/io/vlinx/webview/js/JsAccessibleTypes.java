package io.vlinx.webview.js;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.lang.reflect.Modifier;
import java.util.Objects;

/**
 * Runtime registry for granting JavaScript access to public Java types. Registration, removal, and
 * lookup operate strictly on explicitly registered classes and do not inspect or revoke access
 * granted via the {@link JsAccessible} annotation.
 */
public final class JsAccessibleTypes {

    private static final Set<Class<?>> accessible = Collections.synchronizedSet(new HashSet<>());

    public static synchronized void makeAccessible(Class<?>... types) {
        Objects.requireNonNull(types, "types");
        for (Class<?> type : types) validate(type);
        for (Class<?> type : types) {
            accessible.add(type);
        }
    }

    public static synchronized void makeInaccessible(Class<?>... types) {
        Objects.requireNonNull(types, "types");
        for (Class<?> type : types) Objects.requireNonNull(type, "type");
        for (Class<?> type : types) {
            accessible.remove(type);
        }
    }

    /** Checks only whether {@code type} was explicitly registered here; annotations and ancestor registrations are not considered. */
    public static synchronized boolean isAccessible(Class<?> type) {
        return accessible.contains(Objects.requireNonNull(type, "type"));
    }

    private static void validate(Class<?> type) {
        Objects.requireNonNull(type, "type");
        if (type.isEnum() || type.isAnnotation() || type.isPrimitive() || type.isArray()) {
            throw new NotSupportedTypeException(type.getName());
        }
        for (Class<?> c = type; c != null; c = c.getEnclosingClass()) {
            if (!Modifier.isPublic(c.getModifiers())) throw new TypeNotPublicException(type.getName());
        }
        if (type.isMemberClass() && !Modifier.isStatic(type.getModifiers())) {
            throw new NotSupportedTypeException(type.getName());
        }
    }

    private JsAccessibleTypes() {
    }
}
