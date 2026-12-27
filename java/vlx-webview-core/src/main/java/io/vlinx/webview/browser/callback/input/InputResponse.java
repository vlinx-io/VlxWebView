package io.vlinx.webview.browser.callback.input;

/** Shared implementation of all input callback {@code Response} interfaces: proceed or suppress. */
enum InputResponse implements PressKeyCallback.Response, ReleaseKeyCallback.Response, TypeKeyCallback.Response, PressMouseCallback.Response, ReleaseMouseCallback.Response, MoveMouseCallback.Response, MoveMouseWheelCallback.Response, EnterMouseCallback.Response, ExitMouseCallback.Response, StartTouchCallback.Response, MoveTouchCallback.Response, EndTouchCallback.Response, CancelTouchCallback.Response {
    PROCEED,
    SUPPRESS
}
