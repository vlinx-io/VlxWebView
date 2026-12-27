package io.vlinx.webview.dom;

/**
 * Thrown when XPath evaluation fails due to an invalid expression or when accessing an
 * {@link XPathResult} using an incompatible result type accessor (e.g. calling
 * {@code asSingleNode()} on a numeric result).
 */
public class XPathException extends RuntimeException {

    public XPathException(String message) {
        super(message);
    }
}
