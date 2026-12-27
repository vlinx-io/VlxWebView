package io.vlinx.webview.menu;

import io.vlinx.webview.ui.Point;
import java.util.Objects;

/** Bundles the context menu model, target configuration generation, and logical widget position for a single host menu request. */
public record ContextMenuRequest(ContextMenu menu, long targetGeneration, Point positionInWidget) {
    public ContextMenuRequest {
        Objects.requireNonNull(menu, "menu");
        Objects.requireNonNull(positionInWidget, "positionInWidget");
        if (menu.id() <= 0 || targetGeneration <= 0) {
            throw new IllegalArgumentException("Menu request ID and target generation must be positive");
        }
    }
}
