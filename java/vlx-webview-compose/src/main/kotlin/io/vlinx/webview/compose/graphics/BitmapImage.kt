package io.vlinx.webview.compose.graphics

import io.vlinx.webview.ui.Bitmap
import java.awt.Transparency
import java.awt.color.ColorSpace
import java.awt.image.BufferedImage
import java.awt.image.ComponentColorModel
import java.awt.image.DataBuffer
import java.awt.image.DataBufferByte
import java.awt.image.Raster

// Host bitmaps use premultiplied BGRA with 1 byte per channel: copy the raw bytes directly into an
// interleaved raster and map R, G, B, A via band offsets 2, 1, 0, 3 (TYPE_CUSTOM, sRGB, translucent,
// premultiplied), preserving bytes verbatim without intermediate ARGB conversion.
private val bandOffsets = intArrayOf(2, 1, 0, 3)
private val bits = intArrayOf(8, 8, 8, 8)

/** Copies a premultiplied BGRA host [Bitmap] into a [BufferedImage] suitable for Compose Desktop. Throws [IllegalStateException] if the bitmap is empty. */
fun Bitmap.toBufferedImage(): BufferedImage {
    check(!size().isEmpty) { "Bitmap size cannot be empty" }
    val width = size().width()
    val height = size().height()
    val raster = Raster.createInterleavedRaster(DataBuffer.TYPE_BYTE, width, height, width * 4, 4, bandOffsets, null)
    val colorModel = ComponentColorModel(
        ColorSpace.getInstance(ColorSpace.CS_sRGB), bits, true, true, Transparency.TRANSLUCENT, DataBuffer.TYPE_BYTE,
    )
    pixels().copyInto((raster.dataBuffer as DataBufferByte).data)
    return BufferedImage(colorModel, raster, true, null)
}
