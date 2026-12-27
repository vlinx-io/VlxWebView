package io.vlinx.webview.media;

/** Type of media element targeted by a context menu click. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.media.MediaType}, matching CEF's ordinal order. */
public enum MediaType {
    NONE,
    IMAGE,
    VIDEO,
    AUDIO,
    CANVAS,
    FILE,
    PLUGIN;

    private static final MediaType[] VALUES = values();

    /** Maps a CEF {@code cef_context_menu_media_type_t} ordinal value, falling back to {@link #NONE} if unrecognized. */
    public static MediaType fromCode(int code) {
        return code >= 0 && code < VALUES.length ? VALUES[code] : NONE;
    }
}
