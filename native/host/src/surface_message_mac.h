// macOS windowed mode: the host sends each frame's IOSurface via Mach messages
// to the native CALayer inside the Java process.
//
// Shared by the host and the Java-side native library (libvlxwebview-mac.dylib,
// src/mac_layer_jni.mm). Java registers a per-run service name via bootstrap_check_in
// and passes it in WINDOW_ATTACH; the host obtains a send right via bootstrap_look_up
// and sends one message per frame carrying an IOSurface Mach port
// (IOSurfaceCreateMachPort). Global IOSurface IDs are avoided because they require
// global surfaces readable by any local process and are deprecated by Apple.

#ifndef VLXHOST_SURFACE_MESSAGE_MAC_H_
#define VLXHOST_SURFACE_MESSAGE_MAC_H_

#include <mach/mach.h>
#include <stdint.h>

// Message ID used by the receiver to identify surface messages.
#define VLX_SURFACE_MESSAGE_ID 0x564c5853  // 'VLXS'

enum VlxSurfaceKind {
  // Main page surface, filling the view.
  kVlxSurfaceView = 0,
  // Popup widget (e.g. <select> dropdown) surface, placed at (x, y) within the view.
  kVlxSurfacePopup = 1,
  // Popup widget hidden; no surface attached.
  kVlxSurfacePopupHidden = 2,
  // Sent by Java to itself to signal the receiver thread to exit.
  kVlxSurfaceQuit = 3,
};

typedef struct {
  mach_msg_header_t header;
  mach_msg_body_t body;
  // Mach port for the IOSurface; MACH_PORT_NULL when no surface is attached.
  mach_msg_port_descriptor_t surface;
  uint32_t kind;
  // Popup position within the view, in physical pixels, top-left origin.
  int32_t x;
  int32_t y;
  // Surface dimensions, in physical pixels.
  uint32_t width;
  uint32_t height;
  // Ratio of physical pixels to view coordinates (points) * 1000.
  uint32_t scale_permille;
  // Frame sequence number, incremented by the host on each frame.
  uint32_t sequence;
  // mach_absolute_time() when sent by the host; both processes share the same clock
  // so Java can measure delivery latency.
  uint64_t sent_at;
} VlxSurfaceMessage;

typedef struct {
  VlxSurfaceMessage message;
  mach_msg_trailer_t trailer;
} VlxSurfaceMessageBuffer;

#endif  // VLXHOST_SURFACE_MESSAGE_MAC_H_
