package io.vlinx.webview.dom.event;

import java.util.Objects;

/**
 * Type of a DOM event, such as {@code click} or {@code keydown}.
 *
 * <p>Twenty-four common event types are provided as constants below; for any other event,
 * create an instance on demand via {@link #of(String)} using the DOM event name.
 * Like JxBrowser, this is an open value type rather than an enum.
 */
public final class EventType {

    public static final EventType CLICK = of("click");
    public static final EventType DOUBLE_CLICK = of("dblclick");
    public static final EventType MOUSE_DOWN = of("mousedown");
    public static final EventType MOUSE_UP = of("mouseup");
    public static final EventType MOUSE_OVER = of("mouseover");
    public static final EventType MOUSE_MOVE = of("mousemove");
    public static final EventType MOUSE_ENTER = of("mouseenter");
    public static final EventType MOUSE_OUT = of("mouseout");
    public static final EventType WHEEL = of("wheel");
    public static final EventType KEY_DOWN = of("keydown");
    public static final EventType KEY_UP = of("keyup");
    public static final EventType KEY_PRESS = of("keypress");
    public static final EventType LOAD = of("load");
    public static final EventType UNLOAD = of("unload");
    public static final EventType ABORT = of("abort");
    public static final EventType ERROR = of("error");
    public static final EventType RESIZE = of("resize");
    public static final EventType SCROLL = of("scroll");
    public static final EventType SELECT = of("select");
    public static final EventType CHANGE = of("change");
    public static final EventType SUBMIT = of("submit");
    public static final EventType RESET = of("reset");
    public static final EventType FOCUS = of("focus");
    public static final EventType BLUR = of("blur");

    private final String value;

    private EventType(String value) {
        this.value = value;
    }

    /**
     * Creates an event type for the given DOM event name, e.g. {@code EventType.of("input")}.
     *
     * @throws IllegalArgumentException if the event name is null or blank
     */
    public static EventType of(String eventName) {
        if (eventName == null || eventName.isBlank()) {
            throw new IllegalArgumentException("Event name must not be blank");
        }
        return new EventType(eventName);
    }

    /** Returns the DOM event name. */
    public String value() {
        return value;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof EventType type && value.equals(type.value);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(value);
    }

    @Override
    public String toString() {
        return value;
    }
}
