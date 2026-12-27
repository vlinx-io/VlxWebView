@file:Suppress("DEPRECATION")

package io.vlinx.webview.compose

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.CommitTextCommand
import androidx.compose.ui.text.input.EditCommand
import androidx.compose.ui.text.input.FinishComposingTextCommand
import androidx.compose.ui.text.input.ImeOptions
import androidx.compose.ui.text.input.SetComposingRegionCommand
import androidx.compose.ui.text.input.SetComposingTextCommand
import androidx.compose.ui.text.input.SetSelectionCommand
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TextInputService
import androidx.compose.ui.text.input.TextInputSession
import io.vlinx.webview.Browser
import io.vlinx.webview.ime.CompositionUnderline
import io.vlinx.webview.ime.TextRange as HostTextRange

/** Bridges Compose 1.7's public TextInputService to CEF IME composition, keeping only uncommitted preedit text in local state. */
internal class ComposeIme(private val browser: Browser) {
    private var session: TextInputSession? = null
    private var registration: Any? = null
    private var value = TextFieldValue()

    val composing: Boolean get() = value.composition != null

    fun start(service: TextInputService?) {
        if (registration != null || service == null) return
        val current = Any()
        registration = current
        try {
            val started = service.startInput(value, ImeOptions.Default,
                { commands -> edit(commands, current) }) { }
            if (registration === current) session = started else started.dispose()
        } catch (error: Throwable) {
            if (registration === current) registration = null
            throw error
        }
    }

    fun stop() {
        // Revoke callback eligibility first so synchronous or queued late callbacks during dispose are ignored.
        registration = null
        val previousSession = session
        session = null
        try {
            previousSession?.dispose()
        } finally {
            try {
                if (composing && browser.isAlive) browser.imeFinishComposing(false)
            } finally {
                value = TextFieldValue()
            }
        }
    }

    fun locate(rect: Rect) {
        session?.notifyFocusedRect(rect)
    }

    private fun edit(commands: List<EditCommand>, expectedRegistration: Any) {
        if (registration !== expectedRegistration || !browser.isAlive) return
        val previous = value
        for (command in commands) {
            when (command) {
                is CommitTextCommand -> {
                    if (command.text.isNotEmpty()) {
                        browser.imeCommitText(command.text, HostTextRange.NONE, 0)
                    } else if (composing) {
                        browser.imeCancelComposition()
                    }
                    value = TextFieldValue()
                }
                is SetComposingTextCommand -> {
                    val text = command.text
                    if (text.isEmpty()) {
                        browser.imeCancelComposition()
                        value = TextFieldValue()
                    } else {
                        val caret = if (command.newCursorPosition > 0) {
                            text.length + command.newCursorPosition - 1
                        } else command.newCursorPosition
                        val offset = caret.coerceIn(0, text.length)
                        value = TextFieldValue(text, TextRange(offset), TextRange(0, text.length))
                        publishComposition()
                    }
                }
                is SetSelectionCommand -> {
                    if (composing) {
                        value = value.copy(selection = TextRange(
                            command.start.coerceIn(0, value.text.length),
                            command.end.coerceIn(0, value.text.length),
                        ))
                        publishComposition()
                    }
                }
                is SetComposingRegionCommand -> {
                    if (value.text.isNotEmpty()) {
                        value = value.copy(composition = TextRange(
                            command.start.coerceIn(0, value.text.length),
                            command.end.coerceIn(0, value.text.length),
                        ))
                        publishComposition()
                    }
                }
                is FinishComposingTextCommand -> {
                    if (composing) browser.imeFinishComposing(false)
                    value = TextFieldValue()
                }
                // Surrounding text is owned by the host; delete/reconversion commands require versioned input snapshots.
                else -> Unit
            }
        }
        session?.updateState(previous, value)
    }

    private fun publishComposition() {
        browser.imeSetComposition(
            value.text,
            listOf(CompositionUnderline.plain(0, value.text.length, false)),
            HostTextRange.NONE,
            HostTextRange(value.selection.start, value.selection.end),
        )
    }
}
