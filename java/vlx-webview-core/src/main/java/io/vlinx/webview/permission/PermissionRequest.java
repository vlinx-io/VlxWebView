package io.vlinx.webview.permission;

import java.util.Set;

/**
 * Represents a permission request initiated by a web page.
 * Corresponds to JxBrowser's {@code RequestPermissionCallback.Params}.
 *
 * @param id          unique request identifier echoed back when sending the response
 * @param origin      requesting origin (for example, {@code https://example.com})
 * @param types       requested permission types; media access requests may bundle multiple types (audio and video)
 * @param mediaAccess {@code true} for the {@code getUserMedia} / {@code getDisplayMedia} path,
 *                    {@code false} for the general permission prompt path
 * @param frame       the frame that initiated the request, or {@code null} if unavailable
 * @param engineMask  raw engine bitmask used to compute allowed bits when responding. <b>Internal use only.</b>
 */
public record PermissionRequest(long id, String origin, Set<PermissionType> types,
                                boolean mediaAccess, io.vlinx.webview.frame.Frame frame, int engineMask) {

    public PermissionRequest {
        types = Set.copyOf(types);
    }

    /** Constructs a request from raw parameters pushed by the host. <b>Internal use only.</b> */
    public static PermissionRequest fromEngine(long id, String origin, int mask, boolean mediaAccess,
                                               io.vlinx.webview.frame.Frame frame) {
        return new PermissionRequest(id, origin, PermissionType.fromMask(mask, mediaAccess), mediaAccess, frame, mask);
    }

    /**
     * Returns the requesting frame, if known. Media access requests receive the exact frame from the engine;
     * general permission prompts resolve the main frame or the first same-origin frame matching the origin.
     */
    public java.util.Optional<io.vlinx.webview.frame.Frame> frameOf() {
        return java.util.Optional.ofNullable(frame);
    }
}
