package io.vlinx.webview.compose.demo

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntSize
import io.vlinx.webview.Browser
import io.vlinx.webview.BrowserEvent
import io.vlinx.webview.BrowserOptions
import io.vlinx.webview.ObjectClosedException
import io.vlinx.webview.compose.graphics.toBufferedImage
import io.vlinx.webview.dom.ImageElement
import java.awt.EventQueue
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Image as SkiaImage
import kotlin.system.exitProcess

/** Real DOM bytes, public BufferedImage extension, Skia raster and actual composition draw. */
fun main() {
    val colors = intArrayOf(0xffff0000.toInt(), 0xff0000ff.toInt(), 0, 0x8000ff00.toInt())
    val bgra = arrayOf(byteArrayOf(0, 0, -1, -1), byteArrayOf(-1, 0, 0, -1),
        byteArrayOf(0, 0, 0, 0), byteArrayOf(0, -128, 0, -128))
    var checks = 0
    var failures = 0
    var browser: Browser? = null
    var window: ComposeWindow? = null
    fun check(name: String, ok: Boolean) {
        checks++
        if (!ok) failures++
        println((if (ok) "PASS " else "FAIL ") + name)
    }
    fun matches(image: BufferedImage): Boolean = image.width == 4 && image.height == 1 &&
        colors.indices.all { image.getRGB(it, 0) == colors[it] }
    fun closed(image: ImageElement): Boolean = try { image.contents(); false }
        catch (expected: ObjectClosedException) { true }
    try {
        val directory = Files.createDirectory(Path.of("dom-bitmap-page"))
        val png = BufferedImage(4, 1, BufferedImage.TYPE_INT_ARGB)
        colors.indices.forEach { png.setRGB(it, 0, colors[it]) }
        val encoded = ByteArrayOutputStream()
        require(ImageIO.write(png, "png", encoded)) { "PNG encoder unavailable" }
        val source = "data:image/png;base64," + Base64.getEncoder().encodeToString(encoded.toByteArray())
        val page = directory.resolve("index.html")
        Files.writeString(page, "<!doctype html><meta charset='utf-8'><style>img{width:80px;height:20px}</style>" +
            "<img id='pixels' src='$source'><img id='spare' src='$source'>")
        val load = AtomicReference(CompletableFuture<Void>())
        val actual = Browser.launch(BrowserOptions.builder().url(page.toUri().toString()).size(300, 200)
            .listener { event -> if (event is BrowserEvent.LoadFinished) load.get().complete(null) }.build())
        browser = actual
        load.get().get(20, TimeUnit.SECONDS)
        val document = actual.mainFrame().orElseThrow().document().orElseThrow()
        val image = document.findElementById("pixels").orElseThrow() as ImageElement
        val spare = document.findElementById("spare").orElseThrow() as ImageElement
        val bitmap = image.contents()
        val before = bitmap.pixels().clone()
        check("real natural dimensions and complete bytes", bitmap.width() == 4 && bitmap.height() == 1 && before.size == 16)
        colors.indices.forEach { x -> check("actual premultiplied BGRA pixel $x", before.copyOfRange(x * 4, x * 4 + 4).contentEquals(bgra[x])) }
        val bounds = image.boundingClientRectInViewport()
        check("CSS dimensions do not replace natural image dimensions", bounds.width() == 80 && bounds.height() == 20 && bitmap.width() == 4)
        check("public Bitmap.toImage preserves colors and alpha", matches(bitmap.toImage()))
        check("public Compose BufferedImage extension consumes real pixels", matches(bitmap.toBufferedImage()))
        check("conversion does not change input bytes", bitmap.pixels().contentEquals(before))
        val info = ImageInfo(bitmap.width(), bitmap.height(), ColorType.BGRA_8888, ColorAlphaType.PREMUL)
        val composeImage = SkiaImage.makeRaster(info, bitmap.pixels(), bitmap.width() * 4).use { it.toComposeImageBitmap() }
        fun skiaMatches(): Boolean {
            val pixels = composeImage.toPixelMap()
            return pixels.width == 4 && pixels.height == 1 && colors.indices.all { pixels[it, 0].toArgb() == colors[it] }
        }
        check("Skia ImageBitmap retains red blue and transparency", skiaMatches())
        val drawn = CompletableFuture<Void>()
        EventQueue.invokeAndWait {
            window = ComposeWindow().apply {
                title = "DOM image Compose consumer"; setSize(240, 120); setLocation(80, 80)
                setContent {
                    Canvas(Modifier.fillMaxSize()) {
                        drawImage(composeImage, dstSize = IntSize(size.width.toInt(), size.height.toInt()))
                        drawn.complete(null)
                    }
                }
                isVisible = true
            }
        }
        drawn.get(20, TimeUnit.SECONDS)
        var showing = false
        EventQueue.invokeAndWait { showing = window?.isShowing == true }
        check("real Compose Canvas draws the retained Skia image", showing && drawn.isDone)
        image.close()
        check("closing DOM image invalidates its handle and preserves copied consumer pixels", closed(image) && skiaMatches())
        load.set(CompletableFuture())
        actual.navigate("about:blank").get(10, TimeUnit.SECONDS)
        load.get().get(20, TimeUnit.SECONDS)
        check("document replacement invalidates the old image", closed(spare))
    } catch (error: Throwable) {
        if (failures == 0) failures++
        error.printStackTrace()
    } finally {
        EventQueue.invokeAndWait { window?.dispose() }
        browser?.close()
    }
    println("CHECKS=$checks FAILURES=$failures")
    exitProcess(if (checks == 13 && failures == 0) 0 else 1)
}
