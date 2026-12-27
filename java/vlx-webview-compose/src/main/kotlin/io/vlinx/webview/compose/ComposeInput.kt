package io.vlinx.webview.compose

import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import io.vlinx.webview.EventModifiers
import io.vlinx.webview.MouseButton
import java.awt.event.MouseEvent

/**
 * Translates Compose Desktop pointer and keyboard event attributes into CEF input flags.
 *
 * Key codes do not need a custom table here because Compose Desktop's `Key.nativeKeyCode`
 * exposes the AWT virtual key code directly, which `KeyTranslation` in `vlx-webview-core`
 * already handles. Only modifier masks and mouse buttons are translated here.
 */
internal object ComposeInput {

    /** Converts keyboard modifiers and pressed mouse buttons on a pointer event to [EventModifiers] flags. */
    fun modifiersOf(event: PointerEvent): Int {
        val keyboard = event.keyboardModifiers
        var modifiers = EventModifiers.NONE
        if (keyboard.isShiftPressed) {
            modifiers = modifiers or EventModifiers.SHIFT
        }
        if (keyboard.isCtrlPressed) {
            modifiers = modifiers or EventModifiers.CONTROL
        }
        if (keyboard.isAltPressed) {
            modifiers = modifiers or EventModifiers.ALT
        }
        if (keyboard.isMetaPressed) {
            modifiers = modifiers or EventModifiers.COMMAND
        }
        if (event.buttons.isPrimaryPressed) {
            modifiers = modifiers or EventModifiers.LEFT_BUTTON_DOWN
        }
        if (event.buttons.isTertiaryPressed) {
            modifiers = modifiers or EventModifiers.MIDDLE_BUTTON_DOWN
        }
        if (event.buttons.isSecondaryPressed) {
            modifiers = modifiers or EventModifiers.RIGHT_BUTTON_DOWN
        }
        return modifiers
    }

    /** Converts keyboard modifier flags on a key event to [EventModifiers] flags. */
    fun modifiersOf(event: KeyEvent): Int {
        var modifiers = EventModifiers.NONE
        if (event.isShiftPressed) {
            modifiers = modifiers or EventModifiers.SHIFT
        }
        if (event.isCtrlPressed) {
            modifiers = modifiers or EventModifiers.CONTROL
        }
        if (event.isAltPressed) {
            modifiers = modifiers or EventModifiers.ALT
        }
        if (event.isMetaPressed) {
            modifiers = modifiers or EventModifiers.COMMAND
        }
        return modifiers
    }

    /** Returns the specific button pressed or released in this event, rather than the aggregate held-buttons mask. */
    fun changedButtonOf(event: PointerEvent): MouseButton? = when (event.awtEventOrNull?.button) {
        MouseEvent.BUTTON1 -> MouseButton.LEFT
        MouseEvent.BUTTON2 -> MouseButton.MIDDLE
        MouseEvent.BUTTON3 -> MouseButton.RIGHT
        else -> null
    }

    /** Prefers the native AWT event's changed button, falling back to single-button state when absent. */
    fun buttonOf(event: PointerEvent): MouseButton = changedButtonOf(event) ?: when {
        event.buttons.isSecondaryPressed -> MouseButton.RIGHT
        event.buttons.isTertiaryPressed -> MouseButton.MIDDLE
        else -> MouseButton.LEFT
    }
}
