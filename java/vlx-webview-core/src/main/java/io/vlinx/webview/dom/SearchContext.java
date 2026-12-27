package io.vlinx.webview.dom;

import java.util.List;
import java.util.Optional;

/**
 * A DOM subtree root within which descendant elements can be queried. Implemented by {@link Node},
 * allowing queries across an entire {@link Document} or scoped to any specific element's subtree.
 *
 * <p>Each of the five query strategies offers both singular and plural forms: the singular form
 * returns the first matching element (or {@link Optional#empty()} if none match), while the plural
 * form returns all matching elements (or an empty list). <b>Both forms perform a single IPC round
 * trip</b>: the singular form queries only the first match in the renderer rather than fetching all
 * matches first.
 *
 * <p>Queries search <b>strict descendants only</b>, excluding the context node itself. Calling
 * {@code findElementById("x")} on an element whose own {@code id} is {@code "x"} will not match
 * that element.
 */
public interface SearchContext {

    /**
     * Finds all descendant elements with the given {@code id}.
     *
     * <p>Returns a list because real-world HTML pages frequently contain duplicate IDs despite the
     * HTML specification, matching JxBrowser's API contract.
     */
    List<Element> findElementsById(String id);

    /** Finds all descendant elements with the given {@code name} attribute. */
    List<Element> findElementsByName(String name);

    /** Finds all descendant elements with the given tag name (pass {@code "*"} to match all elements). */
    List<Element> findElementsByTagName(String tagName);

    /** Finds all descendant elements whose {@code class} list includes {@code className}. */
    List<Element> findElementsByClassName(String className);

    /** Finds all descendant elements matching the given CSS selector. */
    List<Element> findElementsByCssSelector(String cssSelector);

    Optional<Element> findElementById(String id);

    Optional<Element> findElementByName(String name);

    Optional<Element> findElementByTagName(String tagName);

    Optional<Element> findElementByClassName(String className);

    Optional<Element> findElementByCssSelector(String cssSelector);
}
