package io.vlinx.webview.js;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Exposes all public instance members declared on an annotated public type, or an individually
 * annotated public instance member, to JavaScript running in a web page. Overridden methods remain
 * accessible when inherited from an accessible supertype or interface, without exposing additional
 * unannotated members introduced by the subclass.
 *
 * <p>Unannotated public classes can also be registered dynamically at runtime via
 * {@link JsAccessibleTypes#makeAccessible}. Passing an unapproved Java object to JavaScript is
 * rejected rather than silently converted to {@code undefined}.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD, ElementType.FIELD})
public @interface JsAccessible {
}
