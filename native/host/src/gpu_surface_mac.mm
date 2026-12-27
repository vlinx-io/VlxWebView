#include "gpu_surface_mac.h"

#import <IOSurface/IOSurface.h>
#import <Metal/Metal.h>

#include <mach/mach.h>
#include <mach/mach_time.h>
#include <servers/bootstrap.h>

#include <fcntl.h>
#include <sys/mman.h>
#include <unistd.h>

#include <cerrno>
#include <cstdio>
#include <cstring>

#include "surface_message_mac.h"

namespace vlx {
namespace {

// Creates an IOSurface, optionally discoverable across processes by global ID.
//
// Cross-process lookup via IOSurfaceLookup requires IOSurfaceIsGlobal (without it,
// IOSurfaceLookup from another process returns null). Apple deprecated IOSurfaceIsGlobal
// in macOS 10.11 because global surfaces can be opened by any local process that guesses
// the ID. The process-scoped alternative transfers Mach ports via IOSurfaceCreateMachPort
// and IOSurfaceLookupFromMachPort, which is what windowed mode (SurfaceSender) uses with
// non-global surfaces; global surfaces are enabled only for the file-based handoff path.
IOSurfaceRef CreateSurface(int width, int height, bool global) {
  NSMutableDictionary* properties = [@{
    (id)kIOSurfaceWidth : @(width),
    (id)kIOSurfaceHeight : @(height),
    (id)kIOSurfaceBytesPerElement : @4,
    (id)kIOSurfacePixelFormat : @((uint32_t)'BGRA'),
  } mutableCopy];
  // Use the raw key string to avoid deprecation warnings on kIOSurfaceIsGlobal.
  if (global) properties[@"IOSurfaceIsGlobal"] = @YES;
  return IOSurfaceCreate((__bridge CFDictionaryRef)properties);
}

// Wraps an IOSurface as a Metal texture. Storage mode must be Shared because Managed
// is unavailable on Apple Silicon and Private does not accept an IOSurface.
id<MTLTexture> WrapSurface(id<MTLDevice> device, IOSurfaceRef surface) {
  MTLTextureDescriptor* descriptor = [MTLTextureDescriptor
      texture2DDescriptorWithPixelFormat:MTLPixelFormatBGRA8Unorm
                                   width:IOSurfaceGetWidth(surface)
                                  height:IOSurfaceGetHeight(surface)
                               mipmapped:NO];
  descriptor.usage = MTLTextureUsageShaderRead | MTLTextureUsageRenderTarget;
  descriptor.storageMode = MTLStorageModeShared;
  return [device newTextureWithDescriptor:descriptor iosurface:surface plane:0];
}

}  // namespace

GpuSurfaceRing::GpuSurfaceRing() = default;

GpuSurfaceRing::~GpuSurfaceRing() {
  ReleaseSurfaces();
  if (queue_) {
    CFRelease(queue_);
    queue_ = nullptr;
  }
  if (device_) {
    CFRelease(device_);
    device_ = nullptr;
  }
}

bool GpuSurfaceRing::Initialize(std::string* error, bool global) {
  global_ = global;
  id<MTLDevice> device = MTLCreateSystemDefaultDevice();
  if (!device) {
    *error = "No Metal device available on this machine";
    return false;
  }
  id<MTLCommandQueue> queue = [device newCommandQueue];
  if (!queue) {
    *error = "Failed to create Metal command queue";
    return false;
  }
  device_ = (void*)CFBridgingRetain(device);
  queue_ = (void*)CFBridgingRetain(queue);
  return true;
}

void GpuSurfaceRing::ReleaseSurfaces() {
  for (int i = 0; i < kGpuSurfaceRingSize; i++) {
    if (textures_[i]) {
      CFRelease(textures_[i]);
      textures_[i] = nullptr;
    }
    if (surfaces_[i]) {
      CFRelease(surfaces_[i]);
      surfaces_[i] = nullptr;
    }
    ids_[i] = 0;
  }
}

bool GpuSurfaceRing::EnsureSize(int width, int height, bool* recreated, std::string* error) {
  *recreated = false;
  if (width == width_ && height == height_ && surfaces_[0]) {
    return true;
  }
  ReleaseSurfaces();
  width_ = width;
  height_ = height;
  next_ = 0;

  id<MTLDevice> device = (__bridge id<MTLDevice>)device_;
  for (int i = 0; i < kGpuSurfaceRingSize; i++) {
    IOSurfaceRef surface = CreateSurface(width, height, global_);
    if (!surface) {
      *error = "Failed to create IOSurface";
      ReleaseSurfaces();
      return false;
    }
    id<MTLTexture> texture = WrapSurface(device, surface);
    if (!texture) {
      CFRelease(surface);
      *error = "Failed to wrap IOSurface as a Metal texture";
      ReleaseSurfaces();
      return false;
    }
    surfaces_[i] = (void*)surface;
    textures_[i] = (void*)CFBridgingRetain(texture);
    ids_[i] = IOSurfaceGetID(surface);
  }
  *recreated = true;
  return true;
}

int GpuSurfaceRing::CopyFrom(void* source_io_surface) {
  IOSurfaceRef source = (IOSurfaceRef)source_io_surface;
  if (!source || !surfaces_[0]) {
    return -1;
  }
  id<MTLDevice> device = (__bridge id<MTLDevice>)device_;
  id<MTLCommandQueue> queue = (__bridge id<MTLCommandQueue>)queue_;

  // Recreate the source texture wrapper each frame: CEF's pool rotates IOSurfaces across frames.
  id<MTLTexture> source_texture = WrapSurface(device, source);
  if (!source_texture) {
    return -1;
  }

  const int index = next_;
  next_ = (next_ + 1) % kGpuSurfaceRingSize;
  id<MTLTexture> target = (__bridge id<MTLTexture>)textures_[index];

  const NSUInteger copy_width = MIN(source_texture.width, target.width);
  const NSUInteger copy_height = MIN(source_texture.height, target.height);

  id<MTLCommandBuffer> buffer = [queue commandBuffer];
  id<MTLBlitCommandEncoder> blit = [buffer blitCommandEncoder];
  [blit copyFromTexture:source_texture
             sourceSlice:0
             sourceLevel:0
            sourceOrigin:MTLOriginMake(0, 0, 0)
              sourceSize:MTLSizeMake(copy_width, copy_height, 1)
               toTexture:target
        destinationSlice:0
        destinationLevel:0
       destinationOrigin:MTLOriginMake(0, 0, 0)];
  [blit endEncoding];
  [buffer commit];
  // Block until completion: once this callback returns, CEF reclaims the source surface into its pool.
  [buffer waitUntilCompleted];
  return index;
}

uint32_t GpuSurfaceRing::IdAt(int index) const {
  if (index < 0 || index >= kGpuSurfaceRingSize) {
    return 0;
  }
  return ids_[index];
}

GpuHandoffFile::~GpuHandoffFile() {
  Close();
}

bool GpuHandoffFile::Open(const std::string& path, std::string* error) {
  Close();
  int fd = open(path.c_str(), O_RDWR | O_CREAT | O_TRUNC, 0600);
  if (fd < 0) {
    *error = "Failed to create GPU handoff file " + path + ": " + strerror(errno);
    return false;
  }
  if (ftruncate(fd, kSize) != 0) {
    *error = "Failed to resize GPU handoff file: " + std::string(strerror(errno));
    close(fd);
    return false;
  }
  void* mapped = mmap(nullptr, kSize, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
  close(fd);
  if (mapped == MAP_FAILED) {
    *error = "Failed to map GPU handoff file: " + std::string(strerror(errno));
    return false;
  }
  memory_ = static_cast<uint32_t*>(mapped);
  memset(memory_, 0, kSize);
  return true;
}

void GpuHandoffFile::PublishRing(int width, int height, const uint32_t* ids, int count) {
  if (!memory_) {
    return;
  }
  memory_[1] = uint32_t(count);
  memory_[2] = uint32_t(width);
  memory_[3] = uint32_t(height);
  for (int i = 0; i < count && i < kGpuSurfaceRingSize; i++) {
    memory_[4 + i] = ids[i];
  }
  // Write magic last so Java observes it only after all preceding fields are populated.
  memory_[0] = 0x56475055;   // 'VGPU'
}

void GpuHandoffFile::PublishFrame(int index) {
  if (!memory_) {
    return;
  }
  memory_[7] = uint32_t(index);
  memory_[8] = ++sequence_;
}

void GpuHandoffFile::Close() {
  if (memory_) {
    munmap(memory_, kSize);
    memory_ = nullptr;
  }
}

SurfaceSender::~SurfaceSender() { Disconnect(); }

bool SurfaceSender::Connect(const std::string& service, std::string* error) {
  Disconnect();
  mach_port_t port = MACH_PORT_NULL;
  const kern_return_t result = bootstrap_look_up(bootstrap_port, service.c_str(), &port);
  if (result != KERN_SUCCESS) {
    *error = "Failed to find Java surface service " + service + " (bootstrap_look_up " + std::to_string(result) + ")";
    return false;
  }
  port_ = port;
  return true;
}

void SurfaceSender::Disconnect() {
  if (port_) mach_port_deallocate(mach_task_self(), port_);
  port_ = 0;
}

void SurfaceSender::Send(uint32_t kind, void* io_surface, int x, int y, int width, int height, int scale_permille) {
  if (!port_) return;
  VlxSurfaceMessage message = {};
  message.header.msgh_bits = MACH_MSGH_BITS(MACH_MSG_TYPE_COPY_SEND, 0) | MACH_MSGH_BITS_COMPLEX;
  message.header.msgh_size = sizeof(message);
  message.header.msgh_remote_port = port_;
  message.header.msgh_id = VLX_SURFACE_MESSAGE_ID;
  message.body.msgh_descriptor_count = 1;
  const mach_port_t surface_port = io_surface ? IOSurfaceCreateMachPort((IOSurfaceRef)io_surface) : MACH_PORT_NULL;
  message.surface.name = surface_port;
  message.surface.disposition = MACH_MSG_TYPE_MOVE_SEND;
  message.surface.type = MACH_MSG_PORT_DESCRIPTOR;
  message.kind = kind;
  message.x = x;
  message.y = y;
  message.width = uint32_t(width);
  message.height = uint32_t(height);
  message.scale_permille = uint32_t(scale_permille);
  message.sequence = ++sequence_;
  message.sent_at = mach_absolute_time();
  const kern_return_t result = mach_msg(&message.header, MACH_SEND_MSG | MACH_SEND_TIMEOUT, sizeof(message), 0,
                                        MACH_PORT_NULL, 0, MACH_PORT_NULL);
  if (result == KERN_SUCCESS) return;
  // Send failed (e.g., frame dropped because Java's Mach queue is full): release the IOSurface
  // port right we still own. Do not call mach_msg_destroy, which would also release our remote port ref.
  if (surface_port != MACH_PORT_NULL) mach_port_deallocate(mach_task_self(), surface_port);
  if (result == MACH_SEND_INVALID_DEST) {
    fprintf(stderr, "[vlxhost] Java surface service disappeared; stopping frame delivery\n");
    port_ = 0;
  }
}

}  // namespace vlx
