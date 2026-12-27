package io.vlinx.webview;

import java.awt.Rectangle;

/**
 * Snapshot of the transient popup overlay (shared-memory pixel buffer, viewport bounds, and visibility).
 *
 * <h2>Why popups use a separate layer</h2>
 *
 * <p>Chromium renders native widgets such as {@code <select>} dropdown menus and date pickers into an
 * independent overlay layer rather than compositing them into the main page frame. In off-screen mode,
 * CEF delivers popup bounds via {@code OnPopupSize} and popup pixels via the {@code PET_POPUP} branch of
 * {@code OnPaint}.
 *
 * <p>The host therefore allocates a <b>dedicated shared-memory region</b> alongside the main frame buffer.
 * On every repaint, UI components must paint the main frame first and then composite any visible popup layer
 * on top; otherwise, the next main-frame refresh overwrites an open dropdown immediately.
 *
 * <p>Mouse events require no special hit-testing: coordinates are forwarded to CEF as usual, and CEF routes
 * them to either the popup or the underlying page.
 *
 * <p>Instances are immutable snapshots replaced on state changes. The referenced {@link FrameBuffer} in
 * {@link #frames()} is stateful and must only be accessed on the frame-polling thread.
 *
 * @param frames  popup pixel buffer, or {@code null} before the first popup frame arrives
 * @param bounds  position and size within the viewport in <b>logical pixels</b> relative to the top-left origin, or {@code null} if unset
 * @param visible whether the popup should currently be painted
 */
public record PopupLayer(FrameBuffer frames, Rectangle bounds, boolean visible) {

    /** Initial state when no popup is active. */
    public static final PopupLayer HIDDEN = new PopupLayer(null, null, false);

    /** Returns {@code true} once the popup is marked visible and both bounds and pixel buffer are available. */
    public boolean readyToPaint() {
        return visible && frames != null && bounds != null;
    }
}
