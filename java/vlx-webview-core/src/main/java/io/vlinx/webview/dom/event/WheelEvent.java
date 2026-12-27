package io.vlinx.webview.dom.event;

import io.vlinx.webview.dom.Node;
import io.vlinx.webview.ui.KeyModifiers;
import io.vlinx.webview.ui.Point;

/**
 * A DOM wheel event. Extends {@link MouseEvent}, so all mouse coordinate accessors remain available.
 */
public class WheelEvent extends MouseEvent {

    /** Unit of the wheel scroll delta values. */
    public enum DeltaMode {
        /** Pixels; used by trackpads and most modern mice. */
        PIXEL(0),
        /** Lines. */
        LINE(1),
        /** Pages. */
        PAGE(2);

        private final int mode;

        DeltaMode(int mode) {
            this.mode = mode;
        }

        public int mode() {
            return mode;
        }

        /** @throws IllegalArgumentException if {@code mode} is not 0, 1, or 2 */
        public static DeltaMode of(int mode) {
            for (DeltaMode value : values()) {
                if (value.mode == mode) {
                    return value;
                }
            }
            throw new IllegalArgumentException("Unknown wheel delta mode: " + mode);
        }

        /** Maps a delta mode reported by the page; falls back to {@link #PIXEL} if unrecognized. */
        static DeltaMode fromPage(int mode) {
            for (DeltaMode value : values()) {
                if (value.mode == mode) {
                    return value;
                }
            }
            return PIXEL;
        }
    }

    private final double deltaX;
    private final double deltaY;
    private final DeltaMode deltaMode;

    WheelEvent(EventType type, Node target, Node currentTarget, EventPhase phase,
               boolean bubbles, boolean cancelable, boolean trusted, KeyModifiers keyModifiers,
               Point clientLocation, Point screenLocation, Point offsetLocation,
               Point pageLocation, Button button, int clickCount,
               double deltaX, double deltaY, DeltaMode deltaMode) {
        super(type, target, currentTarget, phase, bubbles, cancelable, trusted, keyModifiers,
                clientLocation, screenLocation, offsetLocation, pageLocation, button, clickCount);
        this.deltaX = deltaX;
        this.deltaY = deltaY;
        this.deltaMode = deltaMode;
    }

    /** Horizontal scroll amount, measured in {@link #deltaMode()} units. */
    public double deltaX() {
        return deltaX;
    }

    /** Vertical scroll amount; scrolling downward produces a positive value. */
    public double deltaY() {
        return deltaY;
    }

    public DeltaMode deltaMode() {
        return deltaMode;
    }
}
