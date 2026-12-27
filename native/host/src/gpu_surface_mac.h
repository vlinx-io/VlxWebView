// Shared-texture staging ring: blits the per-frame IOSurface borrowed from CEF into a ring
// of host-owned IOSurfaces.
//
// Why a copy is required: CEF lends its IOSurface from an internal pool and reclaims it for
// subsequent frames as soon as OnAcceleratedPaint returns (as documented in cef_render_handler.h).
// Retaining a host-owned texture lets the Java side render asynchronously without racing CEF.
// The copy is a GPU-to-GPU blit and never touches the CPU.
//
// Why a ring instead of a single surface: writing into the same surface that Java is currently
// displaying causes tearing. Rotating across three surfaces and publishing the completed index
// keeps writes and reads decoupled.

#ifndef VLXHOST_GPU_SURFACE_MAC_H_
#define VLXHOST_GPU_SURFACE_MAC_H_

#include <cstdint>
#include <string>

namespace vlx {

// Number of surfaces in the ring (triple-buffered: displaying, ready, and being written).
constexpr int kGpuSurfaceRingSize = 3;

class GpuSurfaceRing {
 public:
  GpuSurfaceRing();
  ~GpuSurfaceRing();

  GpuSurfaceRing(const GpuSurfaceRing&) = delete;
  GpuSurfaceRing& operator=(const GpuSurfaceRing&) = delete;

  // Initializes the Metal device and command queue, writing any failure reason to `error`.
  // When `global` is true, creates global IOSurfaces (discoverable by ID from another process
  // for handoff-file mode); windowed mode transfers surfaces over Mach ports and uses non-global surfaces.
  bool Initialize(std::string* error, bool global = true);
  bool initialized() const { return device_ != nullptr; }

  // Ensures the ring textures match `width` and `height`, recreating all surfaces if dimensions
  // changed and setting `*recreated` to true.
  bool EnsureSize(int width, int height, bool* recreated, std::string* error);

  // Blits the CEF-provided IOSurface into the next ring slot and returns its slot index,
  // or -1 on error. Blocks until the blit finishes because the source surface returns to
  // CEF's pool as soon as the paint callback exits.
  int CopyFrom(void* source_io_surface);

  // Global IOSurface ID for slot `index`, used by the Java side to look up the shared surface.
  uint32_t IdAt(int index) const;
  // Underlying IOSurfaceRef for slot `index`.
  void* SurfaceAt(int index) const { return surfaces_[index]; }

  int width() const { return width_; }
  int height() const { return height_; }

 private:
  void ReleaseSurfaces();

  // Stored as opaque void* so plain C++ (.cc) files can include this header without
  // needing Objective-C++ (.mm) compilation.
  void* device_ = nullptr;                     // id<MTLDevice>
  void* queue_ = nullptr;                      // id<MTLCommandQueue>
  void* surfaces_[kGpuSurfaceRingSize] = {};   // IOSurfaceRef
  void* textures_[kGpuSurfaceRingSize] = {};   // id<MTLTexture>
  uint32_t ids_[kGpuSurfaceRingSize] = {};
  int width_ = 0;
  int height_ = 0;
  int next_ = 0;
  bool global_ = true;
};

// macOS windowed mode: delivers IOSurface Mach ports to the native CALayer inside the Java
// process (see surface_message_mac.h for the wire format). Used on the UI thread only.
class SurfaceSender {
 public:
  SurfaceSender() = default;
  ~SurfaceSender();
  SurfaceSender(const SurfaceSender&) = delete;
  SurfaceSender& operator=(const SurfaceSender&) = delete;

  // Acquires a send right for the bootstrap service registered by Java, disconnecting any prior port.
  bool Connect(const std::string& service, std::string* error);
  void Disconnect();
  bool connected() const { return port_ != 0; }

  // Sends one frame. See VlxSurfaceKind for `kind`; when `io_surface` is null, sends a
  // notification-only message (e.g., popup hidden). Drops the frame without blocking if
  // Java's Mach queue is full, and disconnects if the destination port is dead.
  void Send(uint32_t kind, void* io_surface, int x, int y, int width, int height, int scale_permille);

 private:
  uint32_t port_ = 0;  // mach_port_t
  uint32_t sequence_ = 0;
};

// Lightweight memory-mapped metadata file informing Java of the ring's IOSurface IDs
// and the most recently completed slot index.
//
// Uses a small mmap'd file rather than the control socket because the control channel is
// request/response oriented and per-frame messages would add unnecessary overhead when
// Java only needs to sample the latest slot right before painting.
// All fields are little-endian uint32:
//
//   Offset 0   Magic 'VGPU'
//   Offset 4   Ring slot count
//   Offset 8   Width (physical pixels)
//   Offset 12  Height (physical pixels)
//   Offset 16  Global IOSurface IDs for the three slots
//   Offset 28  Index of the slot currently ready for display
//   Offset 32  Frame sequence number, incremented after each published frame
//
// Readers read the sequence number, read the index, and re-read the sequence number;
// matching values confirm a consistent snapshot.
class GpuHandoffFile {
 public:
  static constexpr size_t kSize = 64;

  ~GpuHandoffFile();

  bool Open(const std::string& path, std::string* error);
  // Called once after ring recreation to publish updated dimensions and surface IDs.
  void PublishRing(int width, int height, const uint32_t* ids, int count);
  // Called once after each frame blit completes.
  void PublishFrame(int index);
  void Close();

 private:
  uint32_t* memory_ = nullptr;
  uint32_t sequence_ = 0;
};

}  // namespace vlx

#endif  // VLXHOST_GPU_SURFACE_MAC_H_
