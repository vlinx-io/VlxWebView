package io.vlinx.webview.dom;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Live access to an element's HTML attributes, obtained via {@link Element#attributes()} and
 * corresponding to JxBrowser's {@code com.teamdev.jxbrowser.dom.ElementAttributes}.
 *
 * <p>Operations read from and write directly to the live element in the page rather than a cached
 * copy; {@link #asMap()} and {@link #asNodes()} return immutable snapshots taken at call time.
 * Passing an empty or blank attribute name throws {@link IllegalArgumentException}.
 */
public final class ElementAttributes {

    private final Element element;

    ElementAttributes(Element element) {
        this.element = element;
    }

    /** Returns the element that owns these attributes. */
    public Element element() {
        return element;
    }

    /** Returns the number of attributes on the element. */
    public int size() {
        return element.attributeNames().size() / 2;
    }

    /** Returns the attribute value, or an empty string if the attribute is absent or has an empty value. */
    public String get(String name) {
        return element.attributeValue(requireName(name));
    }

    /** Sets or overwrites an attribute. Boolean attributes may use an empty string value. */
    public void put(String name, String value) {
        element.putAttribute(requireName(name), Objects.requireNonNull(value, "value"));
    }

    /** Removes an attribute if present; does nothing if absent. */
    public void remove(String name) {
        element.removeAttribute(requireName(name));
    }

    /** Returns {@code true} if the element has an attribute with the given name. */
    public boolean contains(String name) {
        return element.hasAttribute(requireName(name));
    }

    /** Returns an unmodifiable name-to-value map of all attributes in document order. */
    public Map<String, String> asMap() {
        List<String> pairs = element.attributeNames();
        Map<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.size(); i += 2) {
            result.put(pairs.get(i), pairs.get(i + 1));
        }
        return Collections.unmodifiableMap(result);
    }

    /** Returns an unmodifiable list of all attribute nodes. */
    public List<Attribute> asNodes() {
        return List.copyOf(element.attributeNodes());
    }

    private static String requireName(String name) {
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) throw new IllegalArgumentException("Attribute name must not be empty or blank");
        return name;
    }
}
