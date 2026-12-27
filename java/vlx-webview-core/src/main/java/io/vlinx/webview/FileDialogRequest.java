package io.vlinx.webview;

import java.util.List;

/**
 * A file dialog request intercepted by the host. Applications can handle it via an async
 * handler or observe request events and call {@link Browser#completeFileDialog(long, List)}.
 * An empty path list indicates cancellation. The host revokes pending requests on timeout,
 * main-frame navigation, or Browser closure.
 *
 * @param dialogId    request ID, unique within the owning Browser
 * @param mode        selection mode
 * @param title       dialog title, or empty string for the toolkit default title
 * @param defaultPath default path, possibly empty
 * @param filters     immutable snapshot of file type filters
 */
public record FileDialogRequest(long dialogId,
                                Mode mode,
                                String title,
                                String defaultPath,
                                List<Filter> filters) {

    public FileDialogRequest {
        if (dialogId <= 0) throw new IllegalArgumentException("File dialog request ID must be positive");
        java.util.Objects.requireNonNull(mode, "mode");
        java.util.Objects.requireNonNull(title, "title");
        java.util.Objects.requireNonNull(defaultPath, "defaultPath");
        filters = List.copyOf(filters);
    }

    /** File dialog mode. Order matches CEF's {@code cef_file_dialog_mode_t}. */
    public enum Mode {
        /** Select a single existing file. */
        OPEN,
        /** Select multiple existing files. */
        OPEN_MULTIPLE,
        /** Select a directory. */
        OPEN_FOLDER,
        /** Save as a file. */
        SAVE;

        private static final Mode[] VALUES = values();

        public static Mode fromCode(int code) {
            return code >= 0 && code < VALUES.length ? VALUES[code] : OPEN;
        }

        /** Returns whether multiple files can be selected at once. */
        public boolean allowsMultiple() {
            return this == OPEN_MULTIPLE;
        }
    }

    /**
     * A single file-type filter rule.
     *
     * @param pattern     raw filter from the page, either a MIME type ({@code image/*}) or an extension ({@code .png})
     * @param extensions  semicolon-separated extensions expanded from a MIME type, or empty if unexpandable
     * @param description human-readable description such as {@code "Image Files"}, or empty if unknown
     */
    public record Filter(String pattern, String extensions, String description) {

        /** Splits the filter into individual extensions without leading dots. Unexpandable MIME types yield an empty list. */
        public List<String> extensionList() {
            String source = extensions.isBlank() ? (pattern.startsWith(".") ? pattern : "") : extensions;
            if (source.isBlank()) {
                return List.of();
            }
            return java.util.Arrays.stream(source.split(";"))
                    .map(String::trim)
                    .filter(item -> !item.isBlank())
                    .map(item -> item.startsWith(".") ? item.substring(1) : item)
                    .toList();
        }
    }
}
