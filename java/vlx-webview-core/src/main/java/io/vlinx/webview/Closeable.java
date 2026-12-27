package io.vlinx.webview;

/**
 * An object that holds resources and can be closed. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.Closeable}.
 */
public interface Closeable extends AutoCloseable {

    /** Closes this resource; idempotent when called multiple times. */
    @Override
    void close();

    /** Returns {@code true} if this resource has been closed (including when its underlying process has exited). */
    boolean isClosed();
}
