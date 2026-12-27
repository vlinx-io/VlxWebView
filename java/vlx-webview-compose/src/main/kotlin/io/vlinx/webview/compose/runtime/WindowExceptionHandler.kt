package io.vlinx.webview.compose.runtime

import androidx.compose.runtime.ProvidedValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.LocalWindowExceptionHandlerFactory
import androidx.compose.ui.window.WindowExceptionHandlerFactory
import java.awt.Window

/** Application-defined handler for uncaught exceptions in a Compose window; invoked synchronously on the UI thread. */
fun interface WindowExceptionHandler {
    fun on(error: Throwable, window: Window)
}

/** Provides a window exception handler for `CompositionLocalProvider`, preserving both the original exception and its owning window. */
@OptIn(ExperimentalComposeUiApi::class)
fun windowExceptionHandler(handler: WindowExceptionHandler): ProvidedValue<WindowExceptionHandlerFactory> =
    LocalWindowExceptionHandlerFactory provides WindowExceptionHandlerFactory { window ->
        androidx.compose.ui.window.WindowExceptionHandler { error -> handler.on(error, window) }
    }
