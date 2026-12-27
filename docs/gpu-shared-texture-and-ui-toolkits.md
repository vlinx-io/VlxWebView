# GPU Shared Textures and Java UI Toolkits

* Created: 2026-09-02 22:30

* Updated: 2026-12-27 14:15

* Scope: Architectural analysis of macOS `IOSurface` GPU texture sharing across JavaFX, Swing/Java2D, Compose Desktop (Skiko), and SWT, verified against system headers, bytecode signatures (`javap`), CEF sources, and standalone prototypes.

***

## 0. Summary

**None of the four Java UI toolkits can directly render an external `IOSurface` onto their own canvas.** The only viable way to display a shared GPU texture is to place a native view (`NSView`) inside the Java window, attach the texture to its `CALayer`, and let the operating system compositor composite the layer while the UI toolkit reserves the layout bounds. Commercial embeds such as JxBrowser use this exact model via a bundled JNI native library.

It is possible to achieve the same result without shipping a compiled JNI library by calling Objective-C and CoreGraphics/IOSurface APIs from pure Java through the Foreign Function & Memory API (`java.lang.foreign`, finalized in JDK 22). However, doing so **raises the minimum Java baseline from Java 17 to Java 22**, requires `--enable-native-access`, and still operates on native pointers at runtime--trading cross-platform C/Objective-C compilation and signing for Java FFM bindings.

***

## 1. End-to-End Pipeline Stages

Going from a CEF GPU texture to visible pixels in a Java window requires passing three distinct stages:

| Stage | Requirement | Status |
| --- | --- | --- |
| 1. Host texture capture | CEF `OnAcceleratedPaint` delivers an `IOSurface` handle on macOS | **Supported** |
| 2. Cross-process handoff | Share the `IOSurface` from the native host process to the JVM process | **Supported** (two mechanisms; see Section 2) |
| 3. Java toolkit rendering | Import and draw an existing `IOSurface` inside one of the four UI toolkits | **Not supported directly** (see Section 3) |

Stage 3 is the fundamental constraint documented below.

***

## 2. Cross-Process Texture Handoff

macOS provides two official mechanisms in `IOSurfaceRef.h` for sharing an `IOSurface` across processes:

**1. Global Surface ID Lookup.** `IOSurfaceGetID` returns a 32-bit integer ID that another process can pass to `IOSurfaceLookup` to map the same underlying GPU buffer. Passing a 32-bit integer over the existing control socket is trivial.

**Prerequisite: `IOSurfaceIsGlobal` must be enabled when creating the surface.** Standalone two-process prototypes confirm that without `IOSurfaceIsGlobal`, `IOSurfaceLookup` returns `NULL`; with `IOSurfaceIsGlobal` enabled, the receiving process resolves the surface and reads back identical pixel data.

Trade-off: **Apple deprecated `IOSurfaceIsGlobal` in macOS 10.11 because global surfaces are insecure**--any local process on the same machine that guesses the 32-bit ID can read the surface memory (`API_DEPRECATED("Global surfaces are insecure", macos(10.6,10.11))`). Despite the deprecation notice, it remains functional on current macOS releases (verified on Darwin 25.5).

**2. Mach Port Transfer.** `IOSurfaceCreateMachPort` creates a Mach port that the receiving process imports via `IOSurfaceLookupFromMachPort`. This is Apple's recommended secure mechanism, but transferring Mach ports across processes requires registering and connecting to a Mach service. **JxBrowser uses this path**--its `ToolkitLibrary` defines native methods `createIoSurfaceService(String)` and `deleteIoSurfaceService(String)`.

### Pure-Java Verification of Global ID Lookup

Calling `IOSurfaceLookup`, `IOSurfaceGetWidth`, `IOSurfaceLock`, and `IOSurfaceGetBaseAddress` via `java.lang.foreign` (verified on JDK 25) successfully opens an `IOSurface` created by a separate process with matching dimensions and pixel contents, without compiling or loading any custom native library.

***

## 3. Toolkit-by-Toolkit Evaluation

Each toolkit was inspected to determine whether an existing GPU texture can be imported and drawn directly by the toolkit's rendering pipeline.

### 3.1 JavaFX: No Direct Texture Import

**Public API.** `PixelBuffer` only offers `PixelBuffer(int, int, T extends java.nio.Buffer, PixelFormat<T>)`, which wraps a CPU `java.nio.Buffer`. VlxWebView's zero-copy JavaFX path uses `PixelBuffer` over a read-only `MappedByteBuffer` view of shared memory. **No overload accepts a native GPU texture handle.**

**Internal Prism API.** Every `createTexture` overload on `com.sun.prism.ResourceFactory` takes either a CPU `com.sun.prism.Image`, dimensions plus pixel format (allocating its own texture), or a CPU `MediaFrame`. `com.sun.prism.Texture.update(...)` follows the same constraint. **There is no internal entry point that wraps an existing native texture into a Prism `Texture`.**

**Rendering backend note.** JavaFX 21.0.6 on macOS only ships the OpenGL ES 2 pipeline (`com/sun/prism/es2/`) and does not include a Metal pipeline. Newer JavaFX releases introducing Metal support would need to be re-evaluated separately.

**Native view access.** `com.sun.glass.ui.View.getNativeView()` returns the underlying `NSView` pointer, which supports native view compositing (Section 4) rather than JavaFX-managed texture drawing.

### 3.2 Swing / Java2D: No External Texture Wrapping

**Public API.** Java2D renders `java.awt.Image` hierarchies backed by CPU pixel buffers.

**Internal Metal pipeline.** The JDK macOS Metal pipeline under `sun.java2d.metal.MTLSurfaceData` implements `sun.java2d.pipe.hw.AccelSurface.getNativeResource(int)` and has a private `getMTLTexturePointer(long)`, meaning **it can expose a pointer to its own internal Metal texture**. However, both factory methods--`createData(MTLLayer)` and `createData(MTLGraphicsConfig, int, int, ColorModel, Image, int)`--allocate their own textures; **neither wraps an external `MTLTexture`**.

Blitting into Java2D's internal Metal texture pointer would require `--add-exports` into `sun.java2d.metal` plus custom native Metal blit code.

### 3.3 Compose Desktop / Skiko: Closest, Still Incomplete

Bytecode inspection of `skiko-awt` 0.8.18 shows several public Metal hooks:

* `org.jetbrains.skia.BackendRenderTarget.Companion.makeMetal(int width, int height, long texturePtr)` -- **public method accepting a raw `MTLTexture` pointer**.
* `org.jetbrains.skia.Surface.Companion.makeFromBackendRenderTarget(DirectContext, BackendRenderTarget, ...)`
* `org.jetbrains.skiko.RenderTargetsKt.makeMetalContext()` and `makeMetalRenderTarget(int, int, long)`
* `Surface.draw(Canvas, int, int, Paint)`

**Two missing pieces prevent drawing an external texture onto a Compose canvas:**

1. **No GPU-backed `Image` factory.** `org.jetbrains.skia.Image.Companion` only exposes `makeRaster`, `makeFromBitmap`, `makeFromPixmap`, and `makeFromEncoded`--all CPU-backed. While C++ Skia offers `SkImages::AdoptTextureFrom`, Skiko does not bind `BackendTexture` at all (only `BackendRenderTarget`).
2. **No public access to Compose's `DirectContext`.** Drawing a `Surface` onto Compose's `Canvas` requires both to share the same Skia `DirectContext`. Although `Surface.getRecordingContext()` is public, `DrawScope.drawIntoCanvas { it.nativeCanvas }` only provides a `Canvas`, which exposes no context accessor, and `SkiaLayer.getRedrawer$skiko()` is Kotlin `internal`.

As a result, Skiko can wrap a Metal texture as a render target, but cannot import it as an image or draw it within Compose's active Skia context.

### 3.4 SWT: CPU Drawing Only, Public Native View Handle

**SWT cannot draw GPU textures.** Its `ImageData` and `Image` APIs operate on CPU `byte[]` buffers, requiring two copies per frame in off-screen shared-memory mode.

**However, SWT directly exposes its Cocoa view:** because SWT on macOS is a thin JNI binding over Cocoa, `org.eclipse.swt.widgets.Control` has a **public `NSView view` field** where `view.id` is the `NSView` pointer. Pure Java code can obtain the native view handle without JAWT or JDK internal reflection.

SWT also exports `org.eclipse.swt.internal.cocoa.OS.objc_msgSend`, allowing Java code to send Objective-C messages directly, **but binds zero `IOSurface` or Metal C functions**, so SWT alone cannot look up an `IOSurfaceRef`.

***

## 4. The Viable Path: Compositing via a Native View

Since none of the four toolkits can import and draw an `IOSurface`, GPU texture display must be delegated to the macOS window compositor:

**`CALayer.contents` natively accepts an `IOSurfaceRef`.** Apple documents this explicitly in `QuartzCore/CALayer.h`: `"An object providing the contents of the layer, typically a CGImageRef or an IOSurfaceRef"`.

The display pipeline is therefore: resolve `IOSurfaceRef` in Java -> create a `CALayer` -> call `setContents:` -> attach the layer to the control's underlying `NSView`. **Pixels never touch the CPU or the JVM heap.**

Because `IOSurfaceLookup` is a C function and `CALayer` / `NSView` are Objective-C classes, implementing this path requires one of two mechanisms:

* **JNI:** Ship a small native library per platform (the approach used by JxBrowser; see Section 5). Trade-off: introduces Java-side native binaries across supported OS/CPU targets.
* **Foreign Function & Memory API (`java.lang.foreign`):** Pure Java distribution with zero bundled JNI libraries. Trade-off: requires **raising the Java baseline from 17 to 22+** and passing `--enable-native-access` at launch.

***

## 5. Comparison with JxBrowser

Bytecode inspection (`javap`) of JxBrowser 9.5.0 and 7.44.2 clarifies how commercial implementations split CPU off-screen rendering and GPU surface compositing.

### 5.1 Off-Screen Mode Uses CPU Shared Memory

In `com.teamdev.jxbrowser.view.swing.BrowserView.createBrowserWidget()`, widget selection branches as follows (with identical structure in JavaFX and Compose):

```text
renderingMode == OFF_SCREEN            -> Graphics2dRenderWidget
renderingMode == HARDWARE_ACCELERATED
    isMac()                            -> IoSurfaceRenderWidget
    isWindows() || isLinux()           -> WindowedWidget
otherwise                              -> throw IllegalStateException("Unsupported operating system")
```

`Graphics2dRenderWidget` paints a `MemoryImage` (wrapping a `BufferedImage`) in `paintComponent(Graphics)`. Frame notifications arrive via `PaintRequest { viewSize, dirtyRect, scaleFactor, memoryId }`--**a shared-memory region ID**, matching VlxWebView's off-screen architecture--and copy pixels into `BufferedImage` through `ToolkitLibrary.updatePixelInts(long, int, int, int, int, int, int[])`.

Thus, JxBrowser's `OFF_SCREEN` mode also transfers pixels via CPU shared memory, and performs one more copy than VlxWebView's zero-copy JavaFX `PixelBuffer` path.

### 5.2 Hardware-Accelerated Mode Uses Native View Embedding

`IoSurfaceRenderWidget` (present in Swing, JavaFX, and SWT; named `SharedSurfaceWidget` in Compose) wraps `com.teamdev.jxbrowser.view.internal.mac.NsView`. **The UI toolkit does not draw the browser pixels.**

`NsView` delegates to JNI methods in `ToolkitLibrary`:

```text
long createNsView(int, int, int, int)
void showNsView(long, long) / hideNsView(long) / setNsViewBounds(long, int, int, int, int)
void setNsViewSurface(long, long, float, boolean)      <- attaches IOSurface
void setNsViewLayer(long, int, float, boolean)         <- CAContext layer hosting
void createIoSurfaceService(String)                    <- Mach service for cross-process IOSurface handoff
```

Corresponding IPC messages (`UpdateSurface.Request { surfaceId: long, scaleFactor: float }` and `UpdateLayer.Request { contextId: int, scaleFactor: float }`) exist in both 7.44.2 and 9.5.0.

In short, JxBrowser's GPU path is native view embedding (`HARDWARE_ACCELERATED`) backed by a JNI library rather than toolkit-drawn off-screen textures.

### 5.3 Architectural Comparison

| Capability | JxBrowser | VlxWebView |
| --- | --- | --- |
| Off-screen + CPU shared memory | Supported (native copy into `BufferedImage`) | Supported (JavaFX path is **zero-copy**) |
| Off-screen + GPU texture capture | Not exposed in `OFF_SCREEN` mode | Host-side CEF `OnAcceleratedPaint` supported; Java display requires native view or JDK 22+ FFM |
| Hardware-accelerated native view + `IOSurface` | Supported across all four toolkits via JNI | Not currently bundled (pure off-screen architecture) |
| Native JNI library loaded inside the JVM | **Required** | **Not required** (zero native dependencies on the Java side) |
