package io.vlinx.webview.browser.event;

import io.vlinx.webview.js.ConsoleMessage;

/** Indicates that the page logged a message to the console. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.browser.event.ConsoleMessageReceived}. */
public interface ConsoleMessageReceived extends BrowserEvent {
    /** Returns the received console message. */
    ConsoleMessage consoleMessage();
}
