package io.vlinx.webview.compose.dnd

/**
 * Drag-and-drop configuration for the Compose browser view.
 *
 * Both options default to `true`, providing standard Kotlin data class `copy`, `equals`,
 * `hashCode`, and `toString` semantics.
 *
 * @property dragAndDropEnabled whether drag-and-drop within the view (including in-page drags) is enabled
 * @property externalDragEnabled whether dragging content from external applications into the page is enabled
 */
data class DragAndDropOptions(
    val dragAndDropEnabled: Boolean = true,
    val externalDragEnabled: Boolean = true,
)
