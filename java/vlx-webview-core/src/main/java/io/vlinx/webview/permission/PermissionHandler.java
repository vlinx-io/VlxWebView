package io.vlinx.webview.permission;

/**
 * Synchronous handler invoked to decide whether to grant a permission requested by a web page.
 * Corresponds to JxBrowser's {@code RequestPermissionCallback}.
 *
 * <p>Invoked on the browser instance's event thread and <b>must return immediately</b> because that thread
 * dispatches all browser events. To prompt the user asynchronously with a dialog, either use
 * {@link Permissions#setAsyncHandler} / {@link io.vlinx.webview.permission.callback.RequestPermissionCallback},
 * or return {@link PermissionResponse#deny()} / {@link PermissionResponse#dismiss()} and let the page request again
 * after the user decides.
 */
@FunctionalInterface
public interface PermissionHandler {

    PermissionResponse onRequest(PermissionRequest request);
}
