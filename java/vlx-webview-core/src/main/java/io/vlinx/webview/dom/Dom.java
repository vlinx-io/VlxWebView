package io.vlinx.webview.dom;

import io.vlinx.webview.dom.event.Event;
import io.vlinx.webview.dom.event.EventOptions;
import io.vlinx.webview.dom.event.EventPhase;
import io.vlinx.webview.dom.event.EventType;
import io.vlinx.webview.dom.event.Events;
import io.vlinx.webview.event.Observer;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.protocol.BodyReader;
import io.vlinx.webview.ui.KeyModifiers;
import io.vlinx.webview.protocol.BodyWriter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Entry point and coordinator for the DOM subsystem. <b>Callers normally do not interact with
 * this class directly</b>; obtain a {@link Frame} via {@code browser.mainFrame()} and then call
 * {@code frame.document()}.
 *
 * <p>It manages three responsibilities:
 *
 * <p><b>1. Dispatching calls.</b> Every method invocation encodes a request, sends it to the
 * host, waits for the response, and decodes the result. The actual DOM tree lives in the renderer
 * process while Java holds opaque handles, so every operation crosses two process boundaries.
 *
 * <p><b>2. Maintaining a 1-to-1 mapping between handles and Java objects.</b> Regardless of how
 * many times the same DOM node is retrieved, the Java side always returns the same {@link Node}
 * instance; the renderer process remembers which handle was assigned to a node and reports the
 * existing handle on subsequent lookups. Reference equality ({@code ==}) between two {@code Node}
 * instances is therefore reliable, and traversing the same tree multiple times does not multiply
 * allocated handles.
 *
 * <p><b>3. Bulk invalidation upon page navigation.</b> When a page navigates, reloads, or an
 * iframe is destroyed, every node in that context becomes invalid. The host pushes an event and
 * Java invalidates the entire batch; subsequent operations on those {@code Node} instances throw
 * {@link io.vlinx.webview.ObjectClosedException}.
 */
public final class Dom {

    private final DomTransport transport;
    private final Frame frame;
    /** Guards both the node maps and the context map. DOM methods may be called from any thread. */
    private final Object lock = new Object();
    private final Map<Long, DomContext> contexts = new HashMap<>();

    /** Constructed by {@code Browser}; not intended for direct instantiation by callers. */
    public Dom(DomTransport transport) {
        this(transport, null, null);
    }

    /**
     * Constructed by {@code Browser}; not intended for direct instantiation by callers.
     *
     * @param transport transport channel for DOM calls
     * @param channel   control-plane channel required by {@link Frame} methods such as HTML source
     *                  and plain-text retrieval; when {@code null}, those methods throw
     *                  {@link UnsupportedOperationException}
     * @param eval      function evaluating JavaScript in the page, used for {@link Frame} selection
     *                  and web storage operations
     */
    public Dom(DomTransport transport,
               io.vlinx.webview.protocol.HostChannel channel,
               java.util.function.Function<String, CompletableFuture<Object>> eval) {
        this.transport = transport;
        this.frame = new Frame(this, channel, eval);
    }

    /** Invokes a DevTools protocol method and waits for its result. <b>Internal use only.</b> */
    String devTools(String method, String paramsJson) {
        return transport.devTools(method, paramsJson);
    }

    /** Returns the main frame. Child frames are accessed via {@code Frame.children()}. */
    public Frame mainFrame() {
        return frame;
    }

    /** OS PID of the main frame's renderer process; upper handle bits only distinguish renderer identity. */
    public int rendererPid() {
        return frame.renderProcess().pid();
    }

    /** Inspects a point in the main frame's document: hit node, enclosing link, and link/image URLs. */
    public PointInspection inspect(int x, int y) {
        Document document = document().orElse(null);
        if (document == null) {
            return new PointInspection(io.vlinx.webview.ui.Point.of(x, y), Optional.empty(),
                    Optional.empty(), "", "");
        }
        Node node = materialize(document.call(DomOps.ELEMENT_FROM_POINT,
                DomValue.of(x), DomValue.of(y)).node);
        Node urlNode = materialize(document.call(DomOps.URL_ELEMENT_FROM_POINT,
                DomValue.of(x), DomValue.of(y)).node);
        DomValue urls = document.call(DomOps.POINT_URLS, DomValue.of(x), DomValue.of(y));
        String link = "";
        String image = "";
        List<String> pairs = urls.strings;
        for (int i = 0; i + 1 < pairs.size(); i += 2) {
            if ("linkUrl".equals(pairs.get(i))) {
                link = pairs.get(i + 1);
            } else if ("imageUrl".equals(pairs.get(i))) {
                image = pairs.get(i + 1);
            }
        }
        return new PointInspection(io.vlinx.webview.ui.Point.of(x, y), Optional.ofNullable(node),
                urlNode instanceof Element element ? Optional.of(element) : Optional.empty(),
                link, image);
    }

    /**
     * Returns the current page's document, or empty if no document has been loaded yet.
     *
     * <p>Queries the host on each call, but returns the exact same Java {@link Document} instance
     * as long as the page has not navigated.
     */
    public Optional<Document> document() {
        Node node = materialize(call(0, DomOps.DOCUMENT).node);
        return node instanceof Document document ? Optional.of(document) : Optional.empty();
    }

    /**
     * Runs a synchronous DOM task on the dedicated DOM worker thread.
     *
     * <p>Use this when performing a sequence of DOM operations from a UI thread so the UI remains
     * responsive while keeping straightforward synchronous DOM calls inside {@code task}.
     */
    public <T> CompletableFuture<T> async(Callable<T> task) {
        return transport.async(task);
    }

    /**
     * Notifies that a page context has been released by the host. <b>Internal use only</b>;
     * invoked by {@code Browser} upon receiving the context-release event.
     */
    public void onContextGone(long contextId) {
        synchronized (lock) {
            // Keep the invalidated tombstone so late JS responses cannot resurrect a stale document.
            contexts.computeIfAbsent(contextId, DomContext::new).invalidate();
        }
        // Remove listeners attached to nodes in invalidated contexts so the listener map does not leak.
        listeners.values().removeIf(registration -> !registration.node().context.isValid());
    }

    /** Returns the total number of live cached nodes across all contexts (useful for leak diagnostics). */
    public int liveNodeCount() {
        synchronized (lock) {
            int total = 0;
            for (DomContext context : contexts.values()) {
                total += context.liveNodeCount();
            }
            return total;
        }
    }

    // ---------------------------------------------------------------- Internal

    DomValue call(long target, int op, DomValue... args) {
        BodyWriter writer = new BodyWriter().i64(target).u16(op).i32(args.length);
        for (DomValue argument : args) {
            argument.write(writer);
        }
        return DomValue.read(new BodyReader(transport.call(writer.toBytes())));
    }

    void release(long handle) {
        transport.release(new BodyWriter().i32(1).i64(handle).toBytes());
    }

    /** Internal JS value bridge: materializes a host-verified DOM node and its owning context. */
    public Node materializeJavaScriptNode(long handle, int nodeType, String nodeName, long contextId) {
        if (handle == 0 || contextId == 0 || nodeType < 1 || nodeType > 12) {
            throw new IllegalStateException("Invalid JavaScript DOM node reference");
        }
        return materialize(new DomValue.NodeRef(handle, nodeType, nodeName, contextId));
    }

    /** Internal JS argument bridge: serializes a live node belonging to this Browser using DOM wire layout. */
    public void writeJavaScriptNode(io.vlinx.webview.protocol.BodyWriter writer, Node node) {
        if (node.dom != this) throw new IllegalArgumentException("DOM node belongs to another Browser");
        node.checkAlive();
        DomValue.NodeRef ref = node.asValue().node;
        writer.i64(ref.handle()).i32(ref.nodeType()).string(ref.nodeName()).i64(ref.contextId());
    }

    /** Materializes a cross-process node reference into a Java {@link Node}, or {@code null} if empty. */
    Node materialize(DomValue.NodeRef ref) {
        if (ref == null || ref.handle() == 0) {
            return null;
        }
        synchronized (lock) {
            DomContext context = contexts.computeIfAbsent(ref.contextId(), DomContext::new);
            if (!context.isValid()) throw new io.vlinx.webview.ObjectClosedException(
                    "The page context of this DOM node has already been released");
            Node existing = context.node(ref.handle());
            if (existing != null) {
                return existing;
            }
            Node created = create(context, ref);
            context.put(ref.handle(), created);
            return created;
        }
    }

    List<Node> materializeAll(DomValue value) {
        List<Node> result = new ArrayList<>(value.nodes.size());
        for (DomValue.NodeRef ref : value.nodes) {
            Node node = materialize(ref);
            if (node != null) {
                result.add(node);
            }
        }
        return List.copyOf(result);
    }

    /**
     * Instantiates the appropriate Java {@link Node} subclass based on node type and tag name.
     *
     * <p>Because the tag name arrives alongside each node reference, specialized subclasses for
     * form controls, images, and frames can be instantiated immediately without an extra IPC round
     * trip, supporting direct {@code instanceof} checks.
     */
    private Node create(DomContext context, DomValue.NodeRef ref) {
        NodeType type = NodeType.fromCode(ref.nodeType());
        long handle = ref.handle();
        String name = ref.nodeName();
        return switch (type) {
            case DOCUMENT_NODE -> new Document(this, context, handle, type, name);
            case ATTRIBUTE_NODE -> new Attribute(this, context, handle, type, name);
            case ELEMENT_NODE -> switch (name) {
                case "FORM" -> new FormElement(this, context, handle, type, name);
                case "INPUT" -> new InputElement(this, context, handle, type, name);
                case "SELECT" -> new SelectElement(this, context, handle, type, name);
                case "TEXTAREA" -> new TextAreaElement(this, context, handle, type, name);
                case "BUTTON" -> new FormControlElement(this, context, handle, type, name);
                case "OPTION" -> new OptionElement(this, context, handle, type, name);
                case "IMG" -> new ImageElement(this, context, handle, type, name);
                case "IFRAME", "FRAME" -> new FrameElement(this, context, handle, type, name);
                default -> new Element(this, context, handle, type, name);
            };
            default -> new Node(this, context, handle, type, name);
        };
    }

    // ---------------------------------------------------------------- Events

    /**
     * A registered DOM event listener. The renderer process tracks listeners by numeric ID, and
     * Java maps that ID back to the observer here.
     */
    private record Registration(long id, Node node, EventType type,
                                Observer<Event> observer, boolean capture) {
    }

    private final AtomicLong nextListenerId = new AtomicLong(1);
    private final Map<Long, Registration> listeners = new ConcurrentHashMap<>();

    void addEventListener(Node node, EventType type, Observer<Event> observer,
                          EventOptions options) {
        long id = nextListenerId.getAndIncrement();
        boolean ok = node.call(DomOps.ADD_EVENT_LISTENER,
                DomValue.of(type.value()),
                DomValue.of(options.useCapture()),
                DomValue.of(options.preventDefault()),
                DomValue.of(options.stopPropagation()),
                DomValue.of(String.valueOf(id))).asBoolean();
        if (!ok) {
            throw new DomException("Failed to add " + type + " event listener");
        }
        listeners.put(id, new Registration(id, node, type, observer, options.useCapture()));
    }

    void removeEventListener(Node node, EventType type, Observer<Event> observer,
                             boolean useCapture) {
        for (Registration registration : listeners.values()) {
            if (registration.node() == node && registration.type().equals(type)
                    && registration.observer() == observer
                    && registration.capture() == useCapture) {
                listeners.remove(registration.id());
                node.call(DomOps.REMOVE_EVENT_LISTENER,
                        DomValue.of(String.valueOf(registration.id())));
                return;
            }
        }
    }

    List<Observer<Event>> eventListeners(Node node, EventType type, boolean useCapture) {
        List<Observer<Event>> result = new ArrayList<>();
        for (Registration registration : listeners.values()) {
            if (registration.node() == node && registration.type().equals(type)
                    && registration.capture() == useCapture) {
                result.add(registration.observer());
            }
        }
        return result;
    }

    boolean dispatch(Node node, Event event) {
        String init = Events.dispatchInit(event);
        if (init == null) {
            throw new DomException("Only events created via Document.createEvent* methods can be dispatched; "
                    + "events received from the page cannot be re-dispatched");
        }
        return node.call(DomOps.DISPATCH_EVENT,
                DomValue.of(Events.dispatchKind(event)),
                DomValue.of(event.type().value()),
                DomValue.of(init)).asBoolean();
    }

    /**
     * Handles a registered DOM event fired in the page. <b>Internal use only</b>; invoked by
     * {@code Browser} on the event thread when an event message arrives.
     *
     * <p>For the field layout, see the {@code DOM_EVENT} section in {@code docs/control-protocol.md}.
     */
    public void onEvent(BodyReader reader) {
        long listenerId = reader.i64();
        EventType type = EventType.of(reader.string());
        EventPhase phase = EventPhase.fromCode(reader.i32());
        boolean bubbles = reader.u8() != 0;
        boolean cancelable = reader.u8() != 0;
        boolean trusted = reader.u8() != 0;
        int kind = reader.i32();
        int modifierBits = reader.i32();
        Node target = materialize(DomValue.read(reader).node);
        int clientX = reader.i32();
        int clientY = reader.i32();
        int screenX = reader.i32();
        int screenY = reader.i32();
        int offsetX = reader.i32();
        int offsetY = reader.i32();
        int pageX = reader.i32();
        int pageY = reader.i32();
        int button = reader.i32();
        int clickCount = reader.i32();
        String character = reader.string();
        String code = reader.string();
        boolean repeat = reader.u8() != 0;
        double deltaX = reader.f64();
        double deltaY = reader.f64();
        int deltaMode = reader.i32();
        // JSON payload for CustomEvent detail or TouchEvent touch point lists; empty string for other events.
        String extra = reader.string();

        Registration registration = listeners.get(listenerId);
        if (registration == null) {
            // The listener was just removed while this event was already in flight; safely ignore.
            return;
        }

        KeyModifiers modifiers = new KeyModifiers((modifierBits & 1) != 0,
                (modifierBits & 16) != 0, (modifierBits & 4) != 0,
                (modifierBits & 2) != 0, (modifierBits & 8) != 0);
        Node current = registration.node();
        Event event = switch (kind) {
            case 1 -> Events.mouse(type, target, current, phase, bubbles, cancelable, trusted,
                    modifiers, clientX, clientY, screenX, screenY, offsetX, offsetY,
                    pageX, pageY, button, clickCount);
            case 2 -> Events.key(type, target, current, phase, bubbles, cancelable, trusted,
                    modifiers, character, code, repeat);
            case 3 -> Events.wheel(type, target, current, phase, bubbles, cancelable, trusted,
                    modifiers, clientX, clientY, screenX, screenY, offsetX, offsetY,
                    pageX, pageY, button, clickCount, deltaX, deltaY, deltaMode);
            case 4 -> Events.custom(type, target, current, phase, bubbles, cancelable, trusted,
                    parseDetail(extra));
            case 5 -> {
                List<List<io.vlinx.webview.ui.TouchPoint>> lists =
                        Events.touchLists(extra, touchStateOf(type));
                yield Events.touch(type, target, current, phase, bubbles, cancelable, trusted,
                        modifiers, lists.get(0), lists.get(1), lists.get(2));
            }
            default -> Events.plain(type, target, current, phase, bubbles, cancelable, trusted);
        };
        try {
            registration.observer().on(event);
        } catch (RuntimeException e) {
            // An exception thrown by one listener must not terminate the event thread or affect other listeners.
            System.err.println("[vlx-webview] DOM event listener threw an exception: " + e);
        }
    }

    private static Object parseDetail(String json) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        try {
            return io.vlinx.webview.Json.parse(json);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Maps touch event type names to touch point states: touchstart=PRESSED, touchend=RELEASED, touchcancel=CANCELLED, others=MOVED. */
    private static int touchStateOf(EventType type) {
        return switch (type.value()) {
            case "touchstart" -> io.vlinx.webview.ui.TouchPoint.State.PRESSED.code();
            case "touchend" -> io.vlinx.webview.ui.TouchPoint.State.RELEASED.code();
            case "touchcancel" -> io.vlinx.webview.ui.TouchPoint.State.CANCELLED.code();
            default -> io.vlinx.webview.ui.TouchPoint.State.MOVED.code();
        };
    }

    void forget(DomContext context, long handle) {
        synchronized (lock) {
            context.remove(handle);
        }
    }

    Frame frame() {
        return frame;
    }
}
