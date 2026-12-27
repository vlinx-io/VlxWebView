// Engine mode (--vlx-engine-socket): hosts multiple browsers inside a single
// host process on demand for Java.
//
// Process-wide state (CEF initialization, root cache path, engine options, and
// custom schemes) is configured once at startup and shared across browsers; each
// browser's shared-memory frame buffer, control channel, and BrowserClient are
// created dynamically from ENGINE_NEW_BROWSER requests. Closing one browser only
// closes that instance; the host process stays alive even when zero browsers
// remain until ENGINE_SHUTDOWN arrives or the engine channel disconnects.
#ifndef VLXHOST_ENGINE_HOST_H_
#define VLXHOST_ENGINE_HOST_H_

#include <memory>
#include <string>
#include <vector>

#include "include/cef_base.h"

#include "browser_client.h"
#include "control_channel.h"
#include "frame_writer.h"
#include "host_app.h"
#include "host_options.h"

namespace vlx {

class EngineHost {
 public:
  // `options` holds process-level startup flags; per-browser options overlay on top.
  EngineHost(HostOptions options, CefRefPtr<HostApp> app);
  ~EngineHost();

  EngineHost(const EngineHost&) = delete;
  EngineHost& operator=(const EngineHost&) = delete;

  // Starts listening on the engine control channel. Call on the UI thread after CEF initializes.
  bool Start(int accept_timeout_seconds, std::string* error);
  // Stops all channels after the CEF message loop exits.
  void Stop();

 private:
  struct Slot {
    FrameWriter frame_writer;
    ControlChannel channel;
    CefRefPtr<BrowserClient> client;
    // Profile ID served by a profile-service slot (-1 for browser/popup slots),
    // used to detach its CefRequestContext when the profile is deleted.
    int32_t profile_id = -1;
  };

  void OnMessage(const Message& message);       // Engine channel reader thread
  void DoNewBrowser(std::vector<std::string> args, uint32_t request_id);   // UI thread
  void DoShutdown(std::string reason, uint32_t request_id);                // UI thread
  void DoNewProfile(std::string cache_path, uint32_t request_id);          // UI thread
  void DoDeleteProfile(int32_t profile_id, uint32_t request_id);           // UI thread
  void DoProfileService(int32_t profile_id, std::string socket_path, uint32_t request_id);  // UI thread

  // Popup factory installed on every browser (including popups): allocates
  // popup-<n> under the engine directory with frame buffer, control channel,
  // and BrowserClient ready. Runs on the UI thread.
  bool CreatePopup(int width, int height, int scale_permille, BrowserClient::PopupSlot* out, std::string* error);
  void InstallPopupFactory(CefRefPtr<BrowserClient> client);

  HostOptions options_;
  int next_popup_ = 1;
  CefRefPtr<HostApp> app_;
  ControlChannel channel_;
  // All created slots. Closed slots remain until process exit so asynchronous
  // channel/frame teardown on worker threads cannot race with early destruction.
  std::vector<std::unique_ptr<Slot>> slots_;
  bool shutting_down_ = false;
};

}  // namespace vlx

#endif  // VLXHOST_ENGINE_HOST_H_
