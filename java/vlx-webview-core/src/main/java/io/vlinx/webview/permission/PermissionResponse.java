package io.vlinx.webview.permission;

import java.util.Set;

/**
 * Decision returned for a {@link PermissionRequest}.
 * Corresponds to JxBrowser's {@code RequestPermissionCallback.Action}, extended with {@link #dismiss()} and {@link #ignore()}.
 *
 * <p>The four outcomes align with CEF's {@code cef_permission_request_result_t}:
 *
 * <ul>
 *   <li>{@link #grant()} - grants the permission;</li>
 *   <li>{@link #deny()} - denies the permission, rejecting the Promise on the page;</li>
 *   <li>{@link #dismiss()} - treats the prompt as dismissed by the user (unlike denial, the browser does not persist the decision);</li>
 *   <li>{@link #ignore()} - ignores the request. <b>Leaves the Promise on the page pending indefinitely</b>;
 *       avoid unless you specifically need that behavior.</li>
 * </ul>
 *
 * <p>The media access path only distinguishes between grant and deny; both {@code dismiss} and {@code ignore}
 * are treated as denial for media access requests.
 */
public final class PermissionResponse {

    /** Aligned with CEF's cef_permission_request_result_t. */
    private static final int ACCEPT = 0;
    private static final int DENY = 1;
    private static final int DISMISS = 2;
    private static final int IGNORE = 3;

    private static final PermissionResponse DENY_ALL = new PermissionResponse(DENY, null);
    private static final PermissionResponse DISMISS_ALL = new PermissionResponse(DISMISS, null);
    private static final PermissionResponse IGNORE_ALL = new PermissionResponse(IGNORE, null);
    private static final PermissionResponse GRANT_ALL = new PermissionResponse(ACCEPT, null);

    private final int result;
    /** Meaningful only on the media access path: subset of granted types, or {@code null} to grant all requested types. */
    private final Set<PermissionType> granted;

    private PermissionResponse(int result, Set<PermissionType> granted) {
        this.result = result;
        this.granted = granted;
    }

    /** Grants all requested permissions. */
    public static PermissionResponse grant() {
        return GRANT_ALL;
    }

    /**
     * Grants only the specified permission types. <b>Meaningful only on the media access path</b>;
     * on the general permission prompt path it behaves identically to {@link #grant()}.
     *
     * <p><b>Granting fewer types than requested causes the request to fail</b> rather than partially succeeding.
     * This is a hard CEF constraint: {@code CefMediaAccessCallback::Continue} requires {@code allowed_permissions}
     * to match {@code required_permissions} for {@code getUserMedia} requests. For example, if a page requests
     * both camera and microphone and only microphone is granted, the page receives an {@code AbortError}.
     *
     * <p>In practice, use this overload when a request bundles multiple permissions and you want to explicitly
     * enumerate all granted types in code. To grant only one device, the page must issue separate requests.
     */
    public static PermissionResponse grant(Set<PermissionType> types) {
        return new PermissionResponse(ACCEPT, Set.copyOf(types));
    }

    public static PermissionResponse deny() {
        return DENY_ALL;
    }

    public static PermissionResponse dismiss() {
        return DISMISS_ALL;
    }

    public static PermissionResponse ignore() {
        return IGNORE_ALL;
    }

    public int code() {
        return result;
    }

    /** Computes the bitmask of allowed permissions, returning the original request mask when unrestricted. */
    public int allowedMask(PermissionRequest request) {
        if (result != ACCEPT) {
            return 0;
        }
        if (granted == null) {
            return request.engineMask();
        }
        return PermissionType.bitsOf(granted, request.engineMask(), request.mediaAccess());
    }
}
