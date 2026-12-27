package io.vlinx.webview.net;

/**
 * A username and password pair. Returning an instance from {@link AuthHandler} authenticates with
 * these credentials; returning {@code null} cancels authentication and lets the browser display the
 * 401 response page.
 */
public record AuthCredentials(String username, String password) {

    public static AuthCredentials of(String username, String password) {
        return new AuthCredentials(username, password);
    }
}
