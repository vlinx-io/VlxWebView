package io.vlinx.webview.menu;

/** Content categories of the element targeted by a context menu click. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.menu.ContextMenuContentType} with identical constant names and order. */
public enum ContextMenuContentType {
    CUSTOM,
    PAGE,
    FRAME,
    LINK,
    SMART_SELECTION,
    MEDIA_IMAGE,
    SEARCH_WEB_FOR_IMAGE,
    MEDIA_VIDEO,
    MEDIA_AUDIO,
    MEDIA_CANVAS,
    MEDIA_PLUGIN,
    MEDIA_FILE,
    EDITABLE,
    COPY,
    PARTIAL_TRANSLATE,
    SEARCH_PROVIDER,
    PRINT,
    ALL_EXTENSION,
    CURRENT_EXTENSION,
    DEVELOPER,
    DEVTOOLS_UNPACKED_EXT,
    PRINT_PREVIEW,
    EXISTING_LINK_TO_TEXT,
    AUTOFILL
}
