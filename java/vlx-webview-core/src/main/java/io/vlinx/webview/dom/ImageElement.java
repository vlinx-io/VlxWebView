package io.vlinx.webview.dom;

import io.vlinx.webview.ui.Bitmap;

import java.util.Base64;
import java.util.List;

/** An HTML {@code <img>} element. */
public class ImageElement extends Element {

    ImageElement(Dom dom, DomContext context, long handle, NodeType type, String nodeName) {
        super(dom, context, handle, type, nodeName);
    }

    /**
     * Returns the decoded pixel contents of the image at its intrinsic dimensions (independent of
     * its CSS display size on the page).
     *
     * <p>Returns an empty {@link Bitmap} if the image has not finished loading or failed to load.
     *
     * <p><b>Cross-origin images without CORS cannot be read.</b> Pixels are extracted by drawing
     * the image onto an off-screen canvas, and browser security rules taint the canvas when a
     * cross-origin image without CORS approval is drawn, causing {@link DomException} to be thrown.
     * Same-origin images and CORS-enabled cross-origin images succeed.
     */
    public Bitmap contents() {
        List<String> parts = call(DomOps.IMAGE_CONTENTS).strings;
        if (parts.size() < 3) {
            return Bitmap.empty();
        }
        int width = Integer.parseInt(parts.get(0));
        int height = Integer.parseInt(parts.get(1));
        if (width <= 0 || height <= 0 || parts.get(2).isEmpty()) {
            return Bitmap.empty();
        }
        byte[] rgba = Base64.getDecoder().decode(parts.get(2));
        long expectedBytes = (long) width * height * 4;
        if (expectedBytes > Integer.MAX_VALUE || rgba.length != expectedBytes) {
            throw new DomException("Image pixel byte length does not match its intrinsic dimensions");
        }
        byte[] bgra = new byte[rgba.length];
        for (int at = 0; at < rgba.length; at += 4) {
            int alpha = rgba[at + 3] & 0xff;
            bgra[at] = (byte) (((rgba[at + 2] & 0xff) * alpha + 127) / 255);
            bgra[at + 1] = (byte) (((rgba[at + 1] & 0xff) * alpha + 127) / 255);
            bgra[at + 2] = (byte) (((rgba[at] & 0xff) * alpha + 127) / 255);
            bgra[at + 3] = (byte) alpha;
        }
        return Bitmap.of(width, height, bgra);
    }
}
