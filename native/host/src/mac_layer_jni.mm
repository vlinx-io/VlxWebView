// libvlxwebview-mac.dylib: native library loaded into the Java process for macOS windowed mode,
// backing io.vlinx.webview.MacSurfaceLayer.
//
// Attaches a CALayer to the UI component's NSView, receives IOSurfaces sent by the host process
// over Mach messages (see surface_message_mac.h), and assigns them directly to `layer.contents`
// for zero-copy WindowServer composition without touching the CPU or JVM heap.
// Mouse, keyboard, and IME input are still forwarded by the UI component to the host (same as off-screen).
//
// Threading: creation and destruction run on the UI thread (main thread on macOS); Mach messages
// are received on a dedicated thread and dispatched to the main queue to update CALayers.

#import <AppKit/AppKit.h>
#import <IOSurface/IOSurface.h>
#import <QuartzCore/QuartzCore.h>
#include <jni.h>
#include <mach/mach.h>
#include <mach/mach_time.h>
#include <servers/bootstrap.h>

#include <atomic>
#include <string>
#include <thread>

#include "surface_message_mac.h"

namespace {

struct LayerHost {
  CALayer* layer = nil;        // Main browser view layer, filling the host NSView
  CALayer* popup = nil;        // Popup widget overlay layer, parented to `layer`
  mach_port_t port = MACH_PORT_NULL;
  std::thread receiver;
  // Telemetry counters for acceptance tests and latency measurements (written on the main thread).
  std::atomic<uint64_t> frames{0};
  std::atomic<uint64_t> latency_sum_ns{0};
  std::atomic<uint64_t> latency_max_ns{0};
  std::atomic<uint32_t> width{0};
  std::atomic<uint32_t> height{0};
  std::atomic<uint64_t> popup_frames{0};
  std::atomic<bool> popup_visible{false};
};

// Disable implicit Core Animation transitions when updating contents or geometry.
NSDictionary* NoActions() {
  static NSDictionary* actions = @{
    @"contents" : [NSNull null], @"bounds" : [NSNull null], @"position" : [NSNull null],
    @"frame" : [NSNull null], @"hidden" : [NSNull null], @"contentsScale" : [NSNull null],
  };
  return actions;
}

uint64_t AbsoluteToNanos(uint64_t ticks) {
  static mach_timebase_info_data_t timebase = [] {
    mach_timebase_info_data_t info;
    mach_timebase_info(&info);
    return info;
  }();
  return ticks * timebase.numer / timebase.denom;
}

// Presents a received frame on the main thread. Takes ownership of `surface` and releases it.
void Show(LayerHost* host, const VlxSurfaceMessage& message, IOSurfaceRef surface) {
  const CGFloat scale = message.scale_permille > 0 ? message.scale_permille / 1000.0 : 1.0;
  [CATransaction begin];
  [CATransaction setDisableActions:YES];
  switch (message.kind) {
    case kVlxSurfaceView:
      host->layer.contentsScale = scale;
      host->layer.contents = (__bridge id)surface;
      host->width = message.width;
      host->height = message.height;
      break;
    case kVlxSurfacePopup:
      host->popup.contentsScale = scale;
      host->popup.contents = (__bridge id)surface;
      host->popup.frame = CGRectMake(message.x / scale, message.y / scale, message.width / scale,
                                     message.height / scale);
      host->popup.hidden = NO;
      host->popup_frames++;
      host->popup_visible = true;
      break;
    case kVlxSurfacePopupHidden:
      host->popup.hidden = YES;
      host->popup.contents = nil;
      host->popup_visible = false;
      break;
  }
  [CATransaction commit];
  if (surface) CFRelease(surface);
  if (message.kind == kVlxSurfaceView && message.sent_at) {
    const uint64_t now = mach_absolute_time();
    const uint64_t latency = now > message.sent_at ? AbsoluteToNanos(now - message.sent_at) : 0;
    host->latency_sum_ns += latency;
    if (latency > host->latency_max_ns) host->latency_max_ns = latency;
    host->frames++;
  }
}

void Receive(LayerHost* host) {
  for (;;) {
    VlxSurfaceMessageBuffer buffer = {};
    kern_return_t result = mach_msg(&buffer.message.header, MACH_RCV_MSG, 0, sizeof(buffer), host->port,
                                    MACH_MSG_TIMEOUT_NONE, MACH_PORT_NULL);
    if (result != KERN_SUCCESS) return;
    VlxSurfaceMessage message = buffer.message;
    if (message.header.msgh_id != VLX_SURFACE_MESSAGE_ID) {
      mach_msg_destroy(&buffer.message.header);
      continue;
    }
    if (message.kind == kVlxSurfaceQuit) return;
    IOSurfaceRef surface = nullptr;
    const mach_port_t surface_port = message.surface.name;
    if (surface_port != MACH_PORT_NULL) {
      surface = IOSurfaceLookupFromMachPort(surface_port);
      mach_port_deallocate(mach_task_self(), surface_port);
      if (!surface) continue;
    }
    dispatch_async(dispatch_get_main_queue(), ^{
      Show(host, message, surface);
    });
  }
}

}  // namespace

extern "C" {

// Attaches the CALayer hierarchy to `view`, registers the Mach bootstrap service, and starts
// the receiver thread. Returns 0 on failure. Must be called on the main/UI thread.
JNIEXPORT jlong JNICALL Java_io_vlinx_webview_MacSurfaceLayer_nCreate(JNIEnv* env, jclass, jlong view_pointer,
                                                                      jstring service) {
  NSView* view = (__bridge NSView*)reinterpret_cast<void*>(view_pointer);
  if (!view) return 0;
  const char* chars = env->GetStringUTFChars(service, nullptr);
  const std::string name = chars ? chars : "";
  if (chars) env->ReleaseStringUTFChars(service, chars);

  mach_port_t port = MACH_PORT_NULL;
  // Dynamically register a process-scoped bootstrap service name (similar to Chromium's MachPortRendezvousServer).
  if (bootstrap_check_in(bootstrap_port, name.c_str(), &port) != KERN_SUCCESS) return 0;

  auto* host = new LayerHost();
  host->port = port;
  view.wantsLayer = YES;
  CALayer* layer = [CALayer layer];
  layer.actions = NoActions();
  // Pin old content to top-left without stretching while awaiting a resized frame; the compositor maps physical pixels 1:1 via contentsScale.
  layer.contentsGravity = kCAGravityTopLeft;
  layer.masksToBounds = YES;
  layer.frame = view.layer.bounds;
  layer.autoresizingMask = kCALayerWidthSizable | kCALayerHeightSizable;
  // SWT views use flipped coordinates (top-left origin), and popup coordinates also assume a top-left origin.
  layer.geometryFlipped = view.isFlipped != view.layer.geometryFlipped;
  CALayer* popup = [CALayer layer];
  popup.actions = NoActions();
  popup.contentsGravity = kCAGravityTopLeft;
  popup.hidden = YES;
  [layer addSublayer:popup];
  [view.layer addSublayer:layer];
  host->layer = layer;
  host->popup = popup;
  host->receiver = std::thread(Receive, host);
  return reinterpret_cast<jlong>(host);
}

// Stops the receiver thread and tears down the CALayer hierarchy. Must be called on the main/UI thread.
JNIEXPORT void JNICALL Java_io_vlinx_webview_MacSurfaceLayer_nDestroy(JNIEnv*, jclass, jlong handle) {
  auto* host = reinterpret_cast<LayerHost*>(handle);
  if (!host) return;
  // Send a quit message to our own receive port so the blocking receiver loop exits cleanly.
  mach_port_t send = MACH_PORT_NULL;
  mach_msg_type_name_t type = 0;
  if (mach_port_extract_right(mach_task_self(), host->port, MACH_MSG_TYPE_MAKE_SEND, &send, &type) == KERN_SUCCESS) {
    VlxSurfaceMessage quit = {};
    quit.header.msgh_bits = MACH_MSGH_BITS(MACH_MSG_TYPE_MOVE_SEND, 0) | MACH_MSGH_BITS_COMPLEX;
    quit.header.msgh_size = sizeof(quit);
    quit.header.msgh_remote_port = send;
    quit.header.msgh_id = VLX_SURFACE_MESSAGE_ID;
    quit.body.msgh_descriptor_count = 1;
    quit.surface.name = MACH_PORT_NULL;
    quit.surface.disposition = MACH_MSG_TYPE_COPY_SEND;
    quit.surface.type = MACH_MSG_PORT_DESCRIPTOR;
    quit.kind = kVlxSurfaceQuit;
    if (mach_msg(&quit.header, MACH_SEND_MSG, sizeof(quit), 0, MACH_PORT_NULL, MACH_MSG_TIMEOUT_NONE,
                 MACH_PORT_NULL) != KERN_SUCCESS) {
      mach_port_deallocate(mach_task_self(), send);
    }
  }
  if (host->receiver.joinable()) host->receiver.join();
  // Defer layer removal and `host` deletion onto the main queue so any Show() blocks queued before thread exit finish first.
  mach_port_mod_refs(mach_task_self(), host->port, MACH_PORT_RIGHT_RECEIVE, -1);
  dispatch_async(dispatch_get_main_queue(), ^{
    [host->layer removeFromSuperlayer];
    host->layer = nil;
    host->popup = nil;
    delete host;
  });
}

// Returns telemetry: presented main-view frames, mean and max delivery latency (us), latest physical
// dimensions, popup frame count, and popup visibility flag.
JNIEXPORT jlongArray JNICALL Java_io_vlinx_webview_MacSurfaceLayer_nStats(JNIEnv* env, jclass, jlong handle) {
  auto* host = reinterpret_cast<LayerHost*>(handle);
  jlongArray result = env->NewLongArray(7);
  if (!host || !result) return result;
  const uint64_t frames = host->frames;
  const jlong values[7] = {
      jlong(frames), jlong(frames ? host->latency_sum_ns / frames / 1000 : 0), jlong(host->latency_max_ns / 1000),
      jlong(host->width.load()), jlong(host->height.load()), jlong(host->popup_frames.load()),
      jlong(host->popup_visible.load() ? 1 : 0)};
  env->SetLongArrayRegion(result, 0, 7, values);
  return result;
}

// Samples the 0xAARRGGBB pixel at physical coordinates (x, y) (top-left origin) from the currently
// presented main-view IOSurface, or returns -1 if no surface is present or coordinates are out of bounds.
// Used by acceptance tests to verify rendered content and vertical orientation. Main/UI thread only.
JNIEXPORT jlong JNICALL Java_io_vlinx_webview_MacSurfaceLayer_nSample(JNIEnv*, jclass, jlong handle, jint x, jint y) {
  auto* host = reinterpret_cast<LayerHost*>(handle);
  if (!host || !host->layer.contents) return -1;
  IOSurfaceRef surface = (__bridge IOSurfaceRef)host->layer.contents;
  if (x < 0 || y < 0 || size_t(x) >= IOSurfaceGetWidth(surface) || size_t(y) >= IOSurfaceGetHeight(surface)) return -1;
  if (IOSurfaceLock(surface, kIOSurfaceLockReadOnly, nullptr) != kIOReturnSuccess) return -1;
  const auto* row = static_cast<const uint8_t*>(IOSurfaceGetBaseAddress(surface)) + size_t(y) * IOSurfaceGetBytesPerRow(surface);
  const uint8_t* pixel = row + size_t(x) * 4;  // BGRA
  const jlong argb = (jlong(pixel[3]) << 24) | (jlong(pixel[2]) << 16) | (jlong(pixel[1]) << 8) | jlong(pixel[0]);
  IOSurfaceUnlock(surface, kIOSurfaceLockReadOnly, nullptr);
  return argb;
}

}  // extern "C"
