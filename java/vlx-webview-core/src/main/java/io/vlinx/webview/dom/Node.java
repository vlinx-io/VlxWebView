package io.vlinx.webview.dom;

import io.vlinx.webview.ObjectClosedException;
import io.vlinx.webview.dom.event.Event;
import io.vlinx.webview.dom.event.EventOptions;
import io.vlinx.webview.dom.event.EventTarget;
import io.vlinx.webview.dom.event.EventType;
import io.vlinx.webview.event.Observer;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;

/**
 * A node in the DOM tree (element, text node, comment, attribute, or document).
 *
 * <p><b>Methods are synchronous:</b> {@code node.textContent()} returns a {@link String} directly,
 * just like a local object call. Note that each call crosses two process boundaries (Java to host
 * to renderer and back), so traversing 1,000 nodes performs roughly 1,000 IPC round trips.
 *
 * <p><b>Thread safety:</b> Methods may be called from any thread with a single exception; see
 * {@link DomThreadException}. Because synchronous calls block the calling thread, running a series
 * of DOM calls directly on a UI thread (such as the Swing EDT) can cause UI stutter; use
 * {@link #async(Callable)} to offload multi-step DOM work onto the dedicated DOM worker thread.
 *
 * <p><b>Node lifecycle:</b> The underlying DOM node lives in the renderer process while Java holds
 * a handle. A handle becomes closed either when {@link #close()} is called explicitly or when its
 * page navigates, reloads, or its enclosing iframe is destroyed. Once closed, all operations throw
 * {@link ObjectClosedException} rather than returning stale data.
 *
 * <p>The same DOM node always maps to the exact same Java {@code Node} instance within a page
 * lifetime, so reference equality ({@code ==}) is reliable.
 */
public class Node implements SearchContext, EventTarget, AutoCloseable {

    final Dom dom;
    final DomContext context;
    final long handle;
    private final NodeType type;
    private final String nodeName;
    private volatile boolean closed;

    Node(Dom dom, DomContext context, long handle, NodeType type, String nodeName) {
        this.dom = dom;
        this.context = context;
        this.handle = handle;
        this.type = type;
        this.nodeName = nodeName;
    }

    /**
     * Returns the {@link Document} that owns this node.
     *
     * <p>Every node belongs to a document (a {@link Document} returns itself).
     */
    public Document document() {
        Node node = dom.materialize(call(DomOps.NODE_DOCUMENT).node);
        if (node instanceof Document document) {
            return document;
        }
        throw new DomException("Unable to retrieve the owner document of this node");
    }

    /**
     * Returns the DOM node name: tag name for elements (uppercase in HTML, case-preserved in XML),
     * {@code #text} for text nodes, {@code #comment} for comments, and {@code #document} for
     * documents.
     *
     * <p>Cached when the node handle is materialized; reading it does not incur an IPC round trip.
     */
    public String nodeName() {
        checkAlive();
        return nodeName;
    }

    /** Returns the node type. Cached locally; reading it does not incur an IPC round trip. */
    public NodeType type() {
        checkAlive();
        return type;
    }

    /**
     * Returns the node value for text, comment, and attribute nodes, or {@code null} for elements,
     * documents, document types, and document fragments.
     */
    public String nodeValue() {
        checkAlive();
        if (type == NodeType.ELEMENT_NODE || type == NodeType.DOCUMENT_NODE
                || type == NodeType.DOCUMENT_TYPE_NODE || type == NodeType.DOCUMENT_FRAGMENT_NODE) {
            return null;
        }
        return call(DomOps.NODE_VALUE).asString();
    }

    public void nodeValue(String value) {
        call(DomOps.SET_NODE_VALUE, DomValue.of(value));
    }

    /** Returns the parent node, or empty for document roots and detached nodes. */
    public Optional<Node> parent() {
        return Optional.ofNullable(dom.materialize(call(DomOps.PARENT).node));
    }

    /**
     * Returns all child nodes, including text and comment nodes.
     *
     * <p><b>Returns an immutable snapshot, not a live list.</b> Subsequent DOM mutations in the
     * page are not reflected in the returned list; call {@code children()} again to refresh.
     */
    public List<Node> children() {
        return dom.materializeAll(call(DomOps.CHILDREN));
    }

    public Optional<Node> nextSibling() {
        return Optional.ofNullable(dom.materialize(call(DomOps.NEXT_SIBLING).node));
    }

    public Optional<Node> previousSibling() {
        return Optional.ofNullable(dom.materialize(call(DomOps.PREVIOUS_SIBLING).node));
    }

    /** Returns the concatenated text content of this node and all its descendants, excluding markup tags. */
    public String textContent() {
        return call(DomOps.TEXT_CONTENT).asString();
    }

    /**
     * Replaces the text content of this node. <b>All existing child nodes are removed and replaced</b>
     * per the standard DOM {@code Node.textContent} specification.
     */
    public void textContent(String textContent) {
        call(DomOps.SET_TEXT_CONTENT, DomValue.of(textContent));
    }

    /**
     * Compares the document position of {@code otherNode} relative to this node.
     *
     * <p>Returns a set of flags because multiple relationships can hold simultaneously (for
     * example, an ancestor both {@link DocumentPosition#CONTAINS} and is
     * {@link DocumentPosition#PRECEDING} its descendants).
     */
    public Set<DocumentPosition> compareDocumentPosition(Node otherNode) {
        otherNode.checkAlive();
        return DocumentPosition.fromMask(call(DomOps.COMPARE_POSITION, otherNode.asValue()).asInt());
    }

    /**
     * Returns the absolute XPath of this node in the document (e.g. {@code /html[1]/body[1]/div[2]}),
     * or an empty string for a {@code Document} node itself.
     *
     * <p>Same-named siblings use 1-based XPath predicates.
     */
    public String xPath() {
        // Aligned with JxBrowser: Document itself has no XPath and returns an empty string.
        if (type() == NodeType.DOCUMENT_NODE) {
            checkAlive();
            return "";
        }
        return call(DomOps.XPATH).asString();
    }

    // ---------------------------------------------------------------- Events

    @Override
    public void addEventListener(EventType eventType, Observer<Event> listener,
                                 boolean useCapture) {
        addEventListener(eventType, listener,
                EventOptions.builder().useCapture(useCapture).build());
    }

    @Override
    public void addEventListener(EventType eventType, Observer<Event> listener,
                                 EventOptions options) {
        checkAlive();
        dom.addEventListener(this, eventType, listener, options);
    }

    @Override
    public void removeEventListener(EventType eventType, Observer<Event> listener,
                                    boolean useCapture) {
        checkAlive();
        dom.removeEventListener(this, eventType, listener, useCapture);
    }

    @Override
    public List<Observer<Event>> eventListeners(EventType eventType, boolean useCapture) {
        return dom.eventListeners(this, eventType, useCapture);
    }

    @Override
    public boolean dispatch(Event event) {
        return dom.dispatch(this, event);
    }

    // ---------------------------------------------------------------- Tree mutation

    /**
     * Appends {@code childNode} as the last child of this node.
     *
     * <p>If {@code childNode} is already attached elsewhere in the tree, it is detached from its
     * previous parent first per standard DOM rules.
     *
     * @return {@code true} if appended; {@code false} if the hierarchy operation is invalid (e.g.
     *         appending an ancestor to its own descendant)
     */
    public boolean appendChild(Node childNode) {
        childNode.checkAlive();
        return call(DomOps.APPEND_CHILD, childNode.asValue()).asBoolean();
    }

    /**
     * Inserts {@code node} immediately before an existing child {@code beforeNode}.
     *
     * @param node       the node to insert
     * @param beforeNode the reference child before which to insert (must be a child of this node)
     * @return {@code true} if inserted successfully
     */
    public boolean insertChild(Node node, Node beforeNode) {
        node.checkAlive();
        beforeNode.checkAlive();
        return call(DomOps.INSERT_CHILD, node.asValue(), beforeNode.asValue()).asBoolean();
    }

    /**
     * Detaches {@code childNode} from this node. The removed node remains valid and can be
     * re-inserted elsewhere.
     *
     * @return {@code true} if removed; {@code false} if {@code childNode} is not a child of this node
     */
    public boolean removeChild(Node childNode) {
        childNode.checkAlive();
        return call(DomOps.REMOVE_CHILD, childNode.asValue()).asBoolean();
    }

    /**
     * Replaces an existing child {@code oldNode} with {@code newNode}.
     *
     * @return {@code true} if replaced; {@code false} if {@code oldNode} is not a child of this node
     */
    public boolean replaceChild(Node newNode, Node oldNode) {
        newNode.checkAlive();
        oldNode.checkAlive();
        return call(DomOps.REPLACE_CHILD, newNode.asValue(), oldNode.asValue()).asBoolean();
    }

    /**
     * Programmatically clicks this node, equivalent to calling {@code element.click()} in page JS.
     *
     * <p><b>This does not simulate physical mouse input.</b> It dispatches a synthetic click event
     * (so click handlers fire and links navigate), without mouse movement, press/release transitions,
     * hover state changes, or {@code isTrusted == true}. Use {@code browser.sendMousePress*} to
     * simulate real user mouse input.
     *
     * @throws DomException if this node does not support {@code click()}
     */
    public void click() {
        call(DomOps.CLICK);
    }

    // ---------------------------------------------------------------- Search

    @Override
    public List<Element> findElementsById(String id) {
        requireSearchTerm(id);
        return elements(call(DomOps.FIND_ELEMENTS_BY_ID, DomValue.of(id)));
    }

    @Override
    public List<Element> findElementsByName(String name) {
        requireSearchTerm(name);
        return elements(call(DomOps.FIND_ELEMENTS_BY_NAME, DomValue.of(name)));
    }

    @Override
    public List<Element> findElementsByTagName(String tagName) {
        requireSearchTerm(tagName);
        return elements(call(DomOps.FIND_ELEMENTS_BY_TAG_NAME, DomValue.of(tagName)));
    }

    @Override
    public List<Element> findElementsByClassName(String className) {
        requireSearchTerm(className);
        return elements(call(DomOps.FIND_ELEMENTS_BY_CLASS_NAME, DomValue.of(className)));
    }

    @Override
    public List<Element> findElementsByCssSelector(String cssSelector) {
        requireSearchTerm(cssSelector);
        return elements(call(DomOps.FIND_ELEMENTS_BY_CSS, DomValue.of(cssSelector)));
    }

    private void requireSearchTerm(String value) {
        checkAlive();
        if (value != null && value.isEmpty()) {
            throw new IllegalArgumentException("Search parameter must not be an empty string");
        }
    }

    @Override
    public Optional<Element> findElementById(String id) {
        requireSearchTerm(id);
        return element(call(DomOps.FIND_ELEMENT_BY_ID, DomValue.of(id)));
    }

    @Override
    public Optional<Element> findElementByName(String name) {
        requireSearchTerm(name);
        return element(call(DomOps.FIND_ELEMENT_BY_NAME, DomValue.of(name)));
    }

    @Override
    public Optional<Element> findElementByTagName(String tagName) {
        requireSearchTerm(tagName);
        return element(call(DomOps.FIND_ELEMENT_BY_TAG_NAME, DomValue.of(tagName)));
    }

    @Override
    public Optional<Element> findElementByClassName(String className) {
        requireSearchTerm(className);
        return element(call(DomOps.FIND_ELEMENT_BY_CLASS_NAME, DomValue.of(className)));
    }

    @Override
    public Optional<Element> findElementByCssSelector(String cssSelector) {
        requireSearchTerm(cssSelector);
        return element(call(DomOps.FIND_ELEMENT_BY_CSS, DomValue.of(cssSelector)));
    }

    /**
     * Evaluates an XPath expression using this node as the context node, with result type
     * determined automatically ({@link XPathResultType#ANY}).
     *
     * <p>Relative XPath paths resolve from this node; absolute paths starting with {@code /}
     * resolve from the document root.
     */
    public XPathResult evaluate(String expression) {
        return evaluate(expression, XPathResultType.ANY);
    }

    /**
     * Evaluates an XPath expression using this node as the context node and requests the specified
     * result type.
     *
     * @throws XPathException if the expression is invalid or cannot be converted to {@code type}
     */
    public XPathResult evaluate(String expression, XPathResultType type) {
        if (expression == null || expression.isBlank()) {
            throw new IllegalArgumentException("XPath expression must not be empty or blank");
        }
        DomValue result;
        try {
            result = call(DomOps.EVALUATE, DomValue.of(expression), DomValue.of(type.code()));
        } catch (DomException e) {
            throw new XPathException("XPath evaluation failed: " + e.getMessage());
        }
        return new XPathResult(document(), XPathResultType.fromCode(result.intValue), result.doubleValue,
                result.stringValue == null ? "" : result.stringValue, result.boolValue,
                dom.materializeAll(result));
    }

    /**
     * Runs a synchronous DOM task on the dedicated DOM worker thread and returns a future.
     *
     * <p>Useful when performing DOM operations from UI or callback threads while still writing
     * synchronous DOM calls inside {@code task}.
     */
    public <T> CompletableFuture<T> async(Callable<T> task) {
        return dom.async(task);
    }

    /**
     * Releases this node handle.
     *
     * <p>Releasing drops the renderer-side handle reference so the underlying DOM object may be
     * garbage-collected once detached from the document. Nodes still attached to the live document
     * remain in the page and can be queried again.
     *
     * <p><b>When to close explicitly:</b> When creating, attaching, and detaching large numbers of
     * transient nodes within a single long-lived page. Routine queries generally do not require
     * manual closing because all handles are automatically invalidated on page navigation.
     *
     * <p>Idempotent: calling {@code close()} more than once has no effect.
     */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        dom.forget(context, handle);
        if (context.isValid()) {
            dom.release(handle);
        }
    }

    /** Returns {@code true} if this handle has been closed or its page context is no longer valid. */
    public boolean isClosed() {
        return closed || !context.isValid();
    }

    @Override
    public String toString() {
        return type + " " + nodeName + "#" + handle + (isClosed() ? " (closed)" : "");
    }

    // ---------------------------------------------------------------- Internal

    DomValue call(int op, DomValue... args) {
        checkAlive();
        return dom.call(handle, op, args);
    }

    /** Filters materialized search results down to {@link Element} instances. */
    private List<Element> elements(DomValue value) {
        List<Node> found = dom.materializeAll(value);
        List<Element> result = new ArrayList<>(found.size());
        for (Node node : found) {
            if (node instanceof Element element) {
                result.add(element);
            }
        }
        return List.copyOf(result);
    }

    private Optional<Element> element(DomValue value) {
        Node node = dom.materialize(value.node);
        return node instanceof Element found ? Optional.of(found) : Optional.empty();
    }

    DomValue asValue() {
        return DomValue.of(new DomValue.NodeRef(handle, type.code(), nodeName, context.id));
    }

    /**
     * Verifies that this node handle is still alive before performing an operation. Failing fast
     * with {@link ObjectClosedException} prevents callers from silently operating on stale data
     * from a previous page.
     */
    void checkAlive() {
        if (closed) {
            throw new ObjectClosedException(
                    "Node is already closed: " + type + " " + nodeName + "#" + handle);
        }
        if (!context.isValid()) {
            throw new ObjectClosedException(
                    "The page has navigated or reloaded; all nodes obtained before navigation are invalidated ("
                            + type + " " + nodeName + "#" + handle
                            + "). Re-query from document after navigation.");
        }
    }
}
