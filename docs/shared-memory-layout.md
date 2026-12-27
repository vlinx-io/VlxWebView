# Shared Memory Layout

* Created: 2026-08-31 13:15

* Updated: 2026-12-27 14:15

Frame pixel data is never sent over the control socket; instead, Java and the native host share a memory-mapped file referred to here as a **region**.

The initial region is created and zero-initialized on the Java side, while the native host maps it and writes rendered frames after startup. Whenever the viewport dimensions or scale factor change, a new region file is allocated rather than resizing the existing file in place (see [Region Replacement on Resize](#region-replacement-on-resize)).

**Physical vs. logical dimensions.** The width and height stored in the region header are **physical pixels** (the actual pixel matrix dimensions). The viewport's **logical pixel (DIP)** size is not stored in shared memory; it is carried on the control channel in the `RESIZED` response (see [control-protocol.md](control-protocol.md)). On a 2x Retina display, physical dimensions are twice the logical dimensions. Mouse and pointer event coordinates always use logical pixels.

## Binary Layout

| Offset | Type | Meaning |
| --- | --- | --- |
| 0 | `uint32` | Frame begin sequence number |
| 4 | `uint32` | Width in physical pixels |
| 8 | `uint32` | Height in physical pixels |
| 12 | `uint32` | Frame end sequence number |
| 16 | Pixels | `BGRA`, `width * height * 4` bytes |

Multi-byte integers use native host endianness (little-endian on arm64 and x86_64), since both processes always run on the same machine. The total file size in bytes is `16 + width * height * 4`.

Both width and height must be positive, and the total file size must not exceed `Integer.MAX_VALUE` bytes to remain compatible with Java's `MappedByteBuffer`. Both endpoints validate dimensions and their byte product before creating or opening a region file, rejecting zero, negative, or overflowing sizes. Logical dimensions are converted to physical pixels using 64-bit intermediate arithmetic via `(logical * scalePermille + 500) / 1000`; the result must fit in a positive 32-bit signed integer. Java throws `IllegalArgumentException` on invalid dimensions, while the native host conversion returns `0` and refuses to create or map the region without replacing the active region.

## Tear Detection with Sequence Numbers

Each region is single-buffered and lock-free: the host writer never blocks waiting for the Java reader, so a concurrent write can overwrite a frame mid-read. Placing sequence counters at both the start and end of the header detects torn reads:

**Host write order:** Increment and write the begin sequence number first, then write the pixel payload and dimensions, and finally write the matching value to the end sequence number.

**Java read order:** Read the end sequence number first and compare it against the last displayed sequence number. If unchanged, no new frame is available. If changed, copy the pixel payload, then read the begin sequence number. If the begin and end sequence numbers match, the frame was read without concurrent modification; if they differ, the host started writing the next frame during the copy, so the read is discarded and retried.

After a small bounded number of consecutive retry failures, the reader gives up until the next UI polling tick to avoid spinning indefinitely.

Note that sequence numbers provide tear *detection* rather than tear *elimination*. Full read/write isolation would require double buffering if frame-drop metrics ever warrant the extra memory footprint.

## Region Replacement on Resize

**Regions are never resized in place.** Calling `ftruncate` while the Java side is actively reading from a `MappedByteBuffer` could leave the reader accessing memory past the end of the truncated file, causing undefined behavior or a JVM crash. Every size or scale change therefore allocates a fresh file.

The three-step replacement handshake is:

1. Java sends a `RESIZE` message with the new logical dimensions and scale factor.
2. The native host creates a new file named `frame-<seq>.shm` with `O_EXCL` (failing immediately on any name collision rather than overwriting an active region). The sparse file allocated by `ftruncate` reads back as all zeros, so the new region's sequence numbers naturally start at `0`. Once mapped, the host returns the new filename in `RESIZED` before notifying CEF to produce frames at the new size.
3. Java maps the new region, then closes its handle to the old region and deletes the old file.

**Java deletes the old file, not the host.** The host does not know whether Java has finished reading from the previous mapping. Because Java deletes the old file only after mapping the new region, the previous frame remains intact and displayable until the first frame arrives in the new region, preventing white flashes during window resizing.

**Unlinking on POSIX does not disrupt in-flight mappings.** Standard Java does not provide a portable API to unmap a `MappedByteBuffer` deterministically before garbage collection, so on POSIX systems unlinking the filename removes the directory entry immediately while existing mappings remain valid until collected (on Windows, stale `.shm` files under `frames/` are cleaned up once mappings are garbage-collected).

**Resize debouncing.** Dragging a window border emits dozens of resize events per second. Rebuilding shared memory and triggering full CEF relayout on every intermediate event would be prohibitively expensive, so UI views debounce resize requests for 100 ms and stretch the most recent frame smoothly in the interim.
