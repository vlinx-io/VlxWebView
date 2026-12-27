package io.vlinx.webview.dom.event;

import io.vlinx.webview.dom.Node;
import io.vlinx.webview.ui.KeyModifiers;
import io.vlinx.webview.ui.Point;

/**
 * A DOM mouse event. Each of the four coordinate accessors uses a different origin.
 */
public class MouseEvent extends UiEventModifier {

    /** Mouse button identifier. Note that the primary button is named {@link #MAIN} rather than LEFT, matching JxBrowser. */
    public enum Button {
        MAIN(0), MIDDLE(1), RIGHT(2), BACK(3), FORWARD(4);

        private final int number;

        Button(int number) {
            this.number = number;
        }

        public int number() {
            return number;
        }

        /** @throws IllegalArgumentException if {@code number} is not in {@code 0..4} */
        public static Button of(int number) {
            for (Button button : values()) {
                if (button.number == number) {
                    return button;
                }
            }
            throw new IllegalArgumentException("Unknown mouse button number: " + number);
        }

        /** Maps a button value sent from the page; falls back to {@link #MAIN} when no button or an unknown code (e.g. -1 for pointer events) is reported. */
        static Button fromPage(int number) {
            for (Button button : values()) {
                if (button.number == number) {
                    return button;
                }
            }
            return MAIN;
        }
    }

    private final Point clientLocation;
    private final Point screenLocation;
    private final Point offsetLocation;
    private final Point pageLocation;
    private final Button button;
    private final int clickCount;

    MouseEvent(EventType type, Node target, Node currentTarget, EventPhase phase,
               boolean bubbles, boolean cancelable, boolean trusted, KeyModifiers keyModifiers,
               Point clientLocation, Point screenLocation, Point offsetLocation,
               Point pageLocation, Button button, int clickCount) {
        super(type, target, currentTarget, phase, bubbles, cancelable, trusted, keyModifiers);
        this.clientLocation = clientLocation;
        this.screenLocation = screenLocation;
        this.offsetLocation = offsetLocation;
        this.pageLocation = pageLocation;
        this.button = button;
        this.clickCount = clickCount;
    }

    /** Position relative to the top-left corner of the viewport; changes as the page scrolls. */
    public Point clientLocation() {
        return clientLocation;
    }

    /**
     * Position relative to the top-left corner of the screen.
     *
     * <p>In off-screen rendering there is no native window, so the viewport is treated as the
     * screen and this value matches {@link #clientLocation()}.
     */
    public Point screenLocation() {
        return screenLocation;
    }

    /** Position relative to the top-left corner of the target element itself. */
    public Point offsetLocation() {
        return offsetLocation;
    }

    /** Position relative to the top-left corner of the entire document, including scroll offset. */
    public Point pageLocation() {
        return pageLocation;
    }

    public Button button() {
        return button;
    }

    /** Consecutive click count: 1 for a single click, 2 for a double click. */
    public int clickCount() {
        return clickCount;
    }
}
