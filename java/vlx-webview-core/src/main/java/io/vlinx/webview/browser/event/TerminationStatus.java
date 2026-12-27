package io.vlinx.webview.browser.event;

/** Reason why a render process terminated. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.browser.event.TerminationStatus}, with identical values and ordinal order. */
public enum TerminationStatus {
    /** Exited normally with zero exit status. */
    NORMAL_TERMINATION,
    /** Exited with a non-zero exit status. */
    ABNORMAL_TERMINATION,
    /** Terminated by a signal or task manager. */
    PROCESS_WAS_KILLED,
    /** Process crashed. */
    PROCESS_CRASHED,
    /** Process is still running. */
    STILL_RUNNING,
    /** Failed to launch the process. */
    LAUNCH_FAILED,
    /** Terminated due to out-of-memory. */
    OOM
}
