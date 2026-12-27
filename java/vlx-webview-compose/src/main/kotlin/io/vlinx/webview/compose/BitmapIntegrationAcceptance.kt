package io.vlinx.webview.compose

import io.vlinx.webview.compose.graphics.toBufferedImage
import io.vlinx.webview.ui.Bitmap
import java.awt.EventQueue
import java.awt.image.BufferedImage
import java.util.Arrays
import kotlin.math.abs
import kotlin.system.exitProcess

/** Verifies Compose BufferedImage conversion on the AWT event queue without starting a composition or Browser. */
fun main() {
    var checks = 0
    var failures = 0
    val expected = intArrayOf(
        0xFF0000FF.toInt(), 0x80800000.toInt(), 0xFF78280A.toInt(),
        0x00000000, 0xFF00FF00.toInt(), 0x80004080.toInt(),
    )
    fun samePixel(actual: Int, wanted: Int): Boolean {
        if (actual ushr 24 != wanted ushr 24) return false
        return intArrayOf(16, 8, 0).all { shift ->
            abs((actual ushr shift and 255) - (wanted ushr shift and 255)) <= 1
        }
    }
    fun check(name: String, accepted: Boolean) {
        checks++
        if (!accepted) failures++
        println((if (accepted) "PASS " else "FAIL ") + name)
    }
    fun matches(image: BufferedImage, wanted: IntArray): Boolean =
        wanted.indices.all { index -> samePixel(image.getRGB(index % 3, index / 3), wanted[index]) }

    try {
        EventQueue.invokeAndWait {
            val bytes = byteArrayOf(
                255.toByte(), 0, 0, 255.toByte(), 0, 0, 64, 128.toByte(),
                10, 40, 120, 255.toByte(), 0, 0, 0, 0,
                0, 255.toByte(), 0, 255.toByte(), 64, 32, 0, 128.toByte(),
            )
            val original = bytes.clone()
            val image = Bitmap.of(3, 2, bytes).toBufferedImage()
            check("Non-square bitmap preserves original width and height", image.width == 3 && image.height == 2)
            expected.indices.forEach { index ->
                check("Cross-row pixel $index preserves color and alpha",
                    samePixel(image.getRGB(index % 3, index / 3), expected[index]))
            }
            check("Conversion does not mutate input bytes", bytes.contentEquals(original))
            Arrays.fill(bytes, 0.toByte())
            check("Returned image remains unchanged after mutating input array", matches(image, expected))
            val next = Bitmap.of(3, 2, ByteArray(24)).toBufferedImage()
            check("New transparent image is independent of previous image", matches(next, IntArray(6)) && matches(image, expected))
            var rejected = false
            try { Bitmap.empty().toBufferedImage() }
            catch (expectedError: IllegalStateException) { rejected = true }
            check("Empty bitmap rejects conversion", rejected)
        }
    } catch (error: Throwable) {
        failures++
        error.printStackTrace(System.err)
    }
    println("CHECKS=$checks FAILURES=$failures")
    if (failures != 0) exitProcess(1)
}
