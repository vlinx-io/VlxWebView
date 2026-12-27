package io.vlinx.webview.ui.event;

import io.vlinx.webview.ui.Point;

/**
 * Common interface for mouse events injected into a page from Java. Press, release, move, and
 * wheel events also accept direct parameters via {@code Browser.sendMouse*}, alongside structured
 * event types such as enter and exit.
 */
public interface MouseEvent {

    /** Returns the position relative to the top-left corner of the viewport, in DIP. */
    Point location();

    /** Returns the position on screen, defaulting to {@link #location()} when not specified separately. */
    Point locationOnScreen();
}
