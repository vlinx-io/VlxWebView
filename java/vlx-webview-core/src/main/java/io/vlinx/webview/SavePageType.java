package io.vlinx.webview;

/** Output format used by {@code Browser.saveWebPage}. */
public enum SavePageType {
    /** Saves only the serialized HTML of the current DOM without external images or stylesheets. */
    ONLY_HTML,
    /** Saves the complete page as a single MHTML archive (same output as {@link #MHTML}; CEF does not export HTML + resource directory). */
    COMPLETE_HTML,
    /** Saves the complete page and embedded resources as a single MHTML archive. */
    MHTML
}
