package io.vlinx.webview.dom;

import io.vlinx.webview.ui.Point;

import java.util.Optional;

/**
 * Hit-test inspection result for a point in a frame, returned by {@code Frame.inspect(Point)}:
 * identifies the deepest node at the point, any enclosing hyperlink, and resolved link or image
 * URLs (commonly used for context menus and drag-and-drop handling).
 *
 * @param localPoint       inspected point in frame viewport coordinates
 * @param node             deepest DOM node at {@code localPoint}, or empty if outside the document
 * @param urlElement       nearest ancestor link element carrying an {@code href}, if any
 * @param absoluteLinkUrl  resolved absolute URL of the enclosing link, or {@code ""} if none
 * @param absoluteImageUrl resolved absolute URL of the image at {@code localPoint}, or {@code ""} if not an image
 */
public record PointInspection(Point localPoint,
                              Optional<Node> node,
                              Optional<Element> urlElement,
                              String absoluteLinkUrl,
                              String absoluteImageUrl) {
}
