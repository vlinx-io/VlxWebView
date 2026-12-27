package io.vlinx.webview.browser.callback.input;

/** <b>Internal use only:</b> checks whether an input callback response suppresses the event. */
public final class InputResponses {

    private InputResponses() {
    }

    /** Returns {@code true} only for the response returned by {@code suppress()}; {@code null} and other implementations are treated as {@code proceed()}. */
    public static boolean isSuppress(Object response) {
        return response == InputResponse.SUPPRESS;
    }
}
