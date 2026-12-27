package io.vlinx.webview.permission;

import java.util.EnumSet;
import java.util.Set;

/**
 * Types of permissions that a web page can request.
 * Enum constants and declaration order match JxBrowser 9.5.0's {@code com.teamdev.jxbrowser.permission.PermissionType}.
 *
 * <p>Internally, the engine (CEF) uses two separate bitmask tables: media access
 * ({@code getUserMedia} / {@code getDisplayMedia}) and permission prompts (notifications, geolocation, etc.).
 * Their bits map to this enum as follows:
 *
 * <ul>
 *   <li>Microphone: both media access device audio and permission prompt mic stream map to {@link #AUDIO_CAPTURE};</li>
 *   <li>Camera: both media access device video and permission prompt camera stream map to {@link #VIDEO_CAPTURE};</li>
 *   <li>Desktop video and desktop audio capture are combined into {@link #DISPLAY_CAPTURE};</li>
 *   <li>Clipboard maps to {@link #CLIPBOARD_READ_WRITE}, disk quota to {@link #PERSISTENT_STORAGE},
 *       storage access to {@link #STORAGE_ACCESS_GRANT}, and VR session to {@link #VR};</li>
 *   <li>AR session, identity provider, multiple downloads, protocol handler registration, web app installation,
 *       and file system access have no counterpart in JxBrowser and report {@link #UNKNOWN}.</li>
 * </ul>
 *
 * <p>Remaining constants (such as {@link #MIDI}, {@link #BACKGROUND_SYNC}, and {@link #WAKE_LOCK_SCREEN}) have no
 * corresponding bit in either CEF 151 table; Chromium resolves those permissions directly via its built-in policy
 * without invoking a permission prompt.
 */
public enum PermissionType {
    UNKNOWN,
    MIDI_SYSEX,
    NOTIFICATIONS,
    GEOLOCATION,
    PROTECTED_MEDIA_IDENTIFIER,
    MIDI,
    PERSISTENT_STORAGE,
    AUDIO_CAPTURE,
    VIDEO_CAPTURE,
    BACKGROUND_SYNC,
    SENSORS,
    PAYMENT_HANDLER,
    BACKGROUND_FETCH,
    IDLE_DETECTION,
    PERIODIC_BACKGROUND_SYNC,
    WAKE_LOCK_SCREEN,
    WAKE_LOCK_SYSTEM,
    CLIPBOARD_READ_WRITE,
    CLIPBOARD_SANITIZED_WRITE,
    VR,
    STORAGE_ACCESS_GRANT,
    CAMERA_PAN_TILT_ZOOM,
    WINDOW_MANAGEMENT,
    LOCAL_FONTS,
    DISPLAY_CAPTURE,
    TOP_LEVEL_STORAGE_ACCESS,
    CAPTURED_SURFACE_CONTROL,
    SPEAKER_SELECTION,
    KEYBOARD_LOCK,
    POINTER_LOCK,
    AUTOMATIC_FULLSCREEN,
    HAND_TRACKING,
    LOCAL_NETWORK_ACCESS,
    LOCAL_NETWORK,
    LOOPBACK_NETWORK,
    GEOLOCATION_APPROXIMATE;

    /** Bits of cef_media_access_permission_types_t, in bit order. */
    private static final PermissionType[] MEDIA_BITS = {
            AUDIO_CAPTURE,      // DEVICE_AUDIO_CAPTURE
            VIDEO_CAPTURE,      // DEVICE_VIDEO_CAPTURE
            DISPLAY_CAPTURE,    // DESKTOP_AUDIO_CAPTURE
            DISPLAY_CAPTURE,    // DESKTOP_VIDEO_CAPTURE
    };

    /** Bits of cef_permission_request_types_t, in bit order. */
    private static final PermissionType[] PROMPT_BITS = {
            UNKNOWN,                    // AR_SESSION
            CAMERA_PAN_TILT_ZOOM,
            VIDEO_CAPTURE,              // CAMERA_STREAM
            CAPTURED_SURFACE_CONTROL,
            CLIPBOARD_READ_WRITE,       // CLIPBOARD
            TOP_LEVEL_STORAGE_ACCESS,
            PERSISTENT_STORAGE,         // DISK_QUOTA
            LOCAL_FONTS,
            GEOLOCATION,
            HAND_TRACKING,
            UNKNOWN,                    // IDENTITY_PROVIDER
            IDLE_DETECTION,
            AUDIO_CAPTURE,              // MIC_STREAM
            MIDI_SYSEX,
            UNKNOWN,                    // MULTIPLE_DOWNLOADS
            NOTIFICATIONS,
            KEYBOARD_LOCK,
            POINTER_LOCK,
            PROTECTED_MEDIA_IDENTIFIER,
            UNKNOWN,                    // REGISTER_PROTOCOL_HANDLER
            STORAGE_ACCESS_GRANT,       // STORAGE_ACCESS
            VR,                         // VR_SESSION
            UNKNOWN,                    // WEB_APP_INSTALLATION
            WINDOW_MANAGEMENT,
            UNKNOWN,                    // FILE_SYSTEM_ACCESS
            LOCAL_NETWORK_ACCESS,
            LOCAL_NETWORK,
            LOOPBACK_NETWORK,
            SENSORS,
    };

    /** Decodes an engine bitmask into a set of permission types; {@code media} selects which bit table to use. */
    static Set<PermissionType> fromMask(int mask, boolean media) {
        PermissionType[] table = media ? MEDIA_BITS : PROMPT_BITS;
        Set<PermissionType> types = EnumSet.noneOf(PermissionType.class);
        for (int bit = 0; bit < table.length; bit++) {
            if ((mask & (1 << bit)) != 0) types.add(table[bit]);
        }
        if ((mask & ~((1 << table.length) - 1)) != 0) types.add(UNKNOWN);
        return types;
    }

    /** Extracts the bits in {@code requestMask} matching {@code types}; out-of-table bits map to {@link #UNKNOWN}. */
    static int bitsOf(Set<PermissionType> types, int requestMask, boolean media) {
        PermissionType[] table = media ? MEDIA_BITS : PROMPT_BITS;
        int bits = 0;
        for (int bit = 0; bit < table.length; bit++) {
            if ((requestMask & (1 << bit)) != 0 && types.contains(table[bit])) bits |= 1 << bit;
        }
        if (types.contains(UNKNOWN)) bits |= requestMask & ~((1 << table.length) - 1);
        return bits;
    }
}
