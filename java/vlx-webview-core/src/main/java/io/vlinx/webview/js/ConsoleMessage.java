package io.vlinx.webview.js;

/** A JavaScript console message emitted by a page. */
public interface ConsoleMessage {

    ConsoleMessageLevel level();

    /** The console message text. */
    String message();

    /** 1-based line number in the originating script. */
    int lineNumber();

    /** Source URL or identifier of the script that emitted the message. */
    String source();
}
