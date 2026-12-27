// Command-line options for the host process. All file paths and dimensions are computed on the
// Java side and passed in explicitly; the host never hardcodes paths because sharing a cache
// directory, shared memory file, or socket across instances would collide with CEF's process singleton.

#ifndef VLXHOST_HOST_OPTIONS_H_
#define VLXHOST_HOST_OPTIONS_H_

#include <string>
#include <vector>

#include "browser_settings_spec.h"
#include "engine_spec.h"

namespace vlx {

struct HostOptions {
  std::string instance_id;
  // Engine-channel socket path. When provided, runs in engine mode: no browser is created at
  // startup; Java creates multiple browsers on demand over this channel, supplying each browser's
  // own shm_path and socket_path in its creation request.
  std::string engine_socket;
  std::string shm_path;
  std::string socket_path;
  // Profile ID to use for this browser in engine mode (returned by ENGINE_NEW_PROFILE; 0 = default).
  int profile_id = 0;
  std::string cache_path;
  std::string url = "about:blank";
  // Logical viewport dimensions in DIPs. Physical pixels = DIP * scale_permille / 1000.
  int width = 1280;
  int height = 800;
  // Display scale factor in permille (1000 = 1x standard display, 2000 = 2x Retina/HiDPI).
  // Detected initially on the Java side and renegotiated over the control channel when moving across screens.
  int scale_permille = 1000;
  // Logs each mouse event both when received on the socket thread and when dispatched to CEF
  // on the UI thread, useful for diagnosing lost input. Off by default to avoid flooding logs.
  bool trace_input = false;
  // Name of the global object injected into web pages (`window.<name>`). Also forwarded to
  // renderer child processes via OnBeforeChildProcessLaunch.
  std::string js_object_name = "vlx";
  // Remote debugging port (0 = disabled). When enabled, pages can be inspected at http://127.0.0.1:<port>.
  int devtools_port = 0;
  // Custom scheme names to register (e.g., "app").
  //
  // Must be specified at process startup rather than dynamically at runtime: CEF requires custom
  // schemes to be registered before CefInitialize (CefApp::OnRegisterCustomSchemes) identically
  // across browser and renderer processes, so this list is also forwarded via OnBeforeChildProcessLaunch.
  std::vector<std::string> custom_schemes;
  // Enables CEF shared-texture rendering. When enabled, frames arrive via OnAcceleratedPaint
  // (delivering an IOSurface on macOS) and OnPaint is no longer invoked (mutually exclusive;
  // see cef_render_handler.h). Off by default.
  bool shared_texture = false;
  // Windowed mode (HARDWARE_ACCELERATED): on Windows and Linux/X11, creates the browser as a
  // native child window initially parked under a hidden host window and reparented into the Java
  // component's native window via WINDOW_ATTACH. On macOS, keeps the browser windowless with GPU
  // shared textures delivered over Mach ports to a native CALayer in the Java window (see surface_message_mac.h).
  bool windowed = false;
  // Directory for dumping the first few raw BGRA frames in shared-texture mode (empty = disabled).
  // Writes raw bytes alongside a .txt metadata file containing width, height, and stride.
  std::string gpu_dump_dir;
  // Handoff metadata file path for shared-texture mode (empty = no cross-process handoff).
  // When set, each frame blits CEF's IOSurface into a host-owned IOSurface ring and writes
  // the ring's global IDs and current slot index into this file for Java to look up.
  std::string gpu_handoff_path;
  // Target frame rate for windowless rendering (0 = use CEF's default, typically 30 FPS).
  int frame_rate = 0;
  // Per-browser creation settings (JavaScript, image loading, background color, fonts, etc.)
  // parsed from --vlx-settings=k=v;k=v (see browser_settings_spec.h).
  BrowserSettingsSpec settings;
  // Engine-level startup settings (User-Agent, accept-language, incognito, disk cache quota, extra switches)
  // parsed from --vlx-engine=k=v;k=v (see engine_spec.h).
  EngineSpec engine;

  // Parses --vlx-xxx=yyy arguments from argv, leaving unrecognized arguments intact for CEF.
  // On failure, writes an explanation into `error` and returns false.
  static bool Parse(int argc, char* argv[], HostOptions* options, std::string* error);

  static const char* Usage();
};

}  // namespace vlx

#endif  // VLXHOST_HOST_OPTIONS_H_
