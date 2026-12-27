package io.vlinx.webview.extensions;

/**
 * An installed Chrome extension.
 *
 * @param id      32-character lowercase extension ID
 * @param name    extension name from the manifest
 * @param version extension version from the manifest
 * @param path    installation directory on disk
 * @param enabled whether the extension is currently enabled
 */
public record Extension(String id, String name, String version, String path, boolean enabled,
                        Extensions extensions) {

    public Extension(String id, String name, String version, String path, boolean enabled) {
        this(id, name, version, path, enabled, null);
    }

    /** Attaches a back-reference to the owning {@link Extensions} service. <b>Internal use only.</b> */
    public Extension withOwner(Extensions owner) {
        return new Extension(id, name, version, path, enabled, owner);
    }
}
