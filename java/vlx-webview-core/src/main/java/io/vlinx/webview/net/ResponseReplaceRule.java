package io.vlinx.webview.net;

import java.nio.charset.StandardCharsets;

/**
 * Declarative replacement rule for response bodies: replaces occurrences of a byte sequence with
 * another byte sequence.
 *
 * <p>Installed via {@link Network#replaceInResponses}.
 *
 * <h2>Why Declarative</h2>
 *
 * <p>CEF's response filtering API ({@code CefResponseFilter}) is a <b>synchronous streaming
 * interface</b>--given an input chunk, it must immediately produce an output chunk without
 * suspending to await a Java callback. Therefore, streaming replacements are pushed upfront as
 * declarative rules and executed entirely inside the native host with zero IPC round-trips.
 *
 * <p>Because no response bytes cross into the Java process, this remains fast regardless of
 * payload size. When dynamic inspection in Java is required, use {@link ResponseRewriter} instead.
 *
 * <h2>Cross-Chunk Matching</h2>
 *
 * <p>Response bodies arrive in chunks, and a target sequence may straddle a chunk boundary. The
 * native host buffers a small trailing window across chunks so boundary matches are handled
 * transparently.
 *
 * <p>Note that <b>unrecognized content encodings cannot be rewritten</b>: filtering operates on
 * bytes after standard browser decompression (gzip, brotli, etc.), so an unknown encoding prevents
 * plain-text matching.
 *
 * @param urlPattern  URL pattern to match; supports {@code *} as the sole wildcard
 * @param search      byte sequence to search for; rules with an empty search array are ignored
 * @param replacement replacement byte sequence; pass an empty array to delete matches
 */
public record ResponseReplaceRule(String urlPattern, byte[] search, byte[] replacement) {

    /** Creates a UTF-8 text replacement rule (suitable for HTML, CSS, JavaScript, etc.). */
    public static ResponseReplaceRule text(String urlPattern, String search,
                                           String replacement) {
        return new ResponseReplaceRule(urlPattern,
                search.getBytes(StandardCharsets.UTF_8),
                replacement.getBytes(StandardCharsets.UTF_8));
    }
}
