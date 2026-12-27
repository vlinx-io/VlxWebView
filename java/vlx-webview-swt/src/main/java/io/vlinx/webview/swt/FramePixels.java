package io.vlinx.webview.swt;

import org.eclipse.swt.graphics.ImageData;

/** Converts premultiplied BGRA shared-frame bytes in place into straight RGB and separate alpha for SWT ImageData. */
final class FramePixels {
    private FramePixels() { }

    static void restoreStraightAlpha(ImageData data, byte[] bgra) {
        int count = data.width * data.height;
        if (data.alphaData == null || data.alphaData.length != count) {
            data.alphaData = new byte[count];
        }
        for (int pixel = 0, offset = 0; pixel < count; pixel++, offset += 4) {
            int alpha = bgra[offset + 3] & 0xFF;
            data.alphaData[pixel] = (byte) alpha;
            if (alpha == 255) continue;
            for (int channel = 0; channel < 3; channel++) {
                int value = bgra[offset + channel] & 0xFF;
                bgra[offset + channel] = (byte) (alpha == 0 ? 0
                        : Math.min(255, (value * 255 + alpha / 2) / alpha));
            }
        }
    }
}
