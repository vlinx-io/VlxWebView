package io.vlinx.webview.permission.callback;

import io.vlinx.webview.callback.AsyncCallbackAction;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.permission.PermissionResponse;
import io.vlinx.webview.permission.PermissionType;

import java.util.function.Consumer;

/**
 * Callback invoked when a web page requests a permission such as geolocation, notifications, or camera access.
 * Register via {@code browser.permissions().set(RequestPermissionCallback.class, ...)}; corresponds to
 * JxBrowser's {@code com.teamdev.jxbrowser.permission.callback.RequestPermissionCallback}.
 *
 * <p>Queried one permission type at a time: when a page requests multiple permissions in a single call
 * (for example, {@code getUserMedia} requesting both microphone and camera), this callback is invoked once per type.
 * The request is granted only if every type is granted; denying any single type rejects the entire request
 * (the engine requires an all-or-nothing response). Throwing an exception from the callback is treated as {@code deny()}.
 * Runs on a dedicated callback thread pool, and the action may be completed asynchronously from any thread.
 */
public interface RequestPermissionCallback
        extends PermissionsAsyncCallback<RequestPermissionCallback.Params, RequestPermissionCallback.Action> {

    /** Parameters of the permission request. */
    interface Params {

        /**
         * Returns the frame that initiated the request. For media access requests, the engine supplies the exact frame;
         * for general prompts (such as notifications or geolocation), the engine provides only the origin, so the main
         * frame or the first same-origin child frame is resolved. Returns {@code null} if the frame no longer exists.
         */
        Frame frame();

        /** Returns the URL of the currently loaded page. */
        String url();

        /** Returns the requested permission type. */
        PermissionType permissionType();
    }

    /** Response action; can be invoked at most once. */
    final class Action extends AsyncCallbackAction<PermissionResponse> {

        public Action(Consumer<PermissionResponse> consumer) {
            super(consumer);
        }

        /** Grants the requested permission. */
        public void grant() {
            respond(PermissionResponse.grant());
        }

        /** Denies the requested permission, delivering a rejection to the page. */
        public void deny() {
            respond(PermissionResponse.deny());
        }
    }
}
