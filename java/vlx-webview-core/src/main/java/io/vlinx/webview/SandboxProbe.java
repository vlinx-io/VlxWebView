package io.vlinx.webview;

/**
 * Result of a renderer sandbox probe returned by {@link Browser#probeSandbox(java.nio.file.Path)}.
 * Diagnostic API specific to VlxWebView (no JxBrowser counterpart).
 *
 * @param rendererProcessId PID of the renderer process hosting the current main frame; on Linux with PID namespaces
 *                          enabled this is the in-namespace PID, which maps uniquely to an external PID via the CEF
 *                          {@code child_id} in {@code detail}, the host process tree, and {@code /proc/<pid>/status} {@code NSpid}
 * @param state             process isolation state; on Linux reflects PID namespace isolation, to be combined with external kernel
 *                          status and file-access checks for full sandbox verification
 * @param fileReadable      whether the renderer process could read the specified local file
 * @param detail            diagnostic isolation evidence and system probe status (never includes file contents)
 */
public record SandboxProbe(long rendererProcessId, State state, boolean fileReadable,
                           String detail) {

    /** Sandbox isolation state of the probed renderer process. */
    public enum State {
        /** Running inside an active sandbox. */
        SANDBOXED,
        /** Running without sandbox isolation. */
        NOT_SANDBOXED,
        /** OS query failed or evidence was inconclusive; must not be treated as sandboxed. */
        UNKNOWN
    }
}
