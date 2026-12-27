// Browser-process screen capture service: prompts Java to choose a capture source when a page
// requests screen sharing, notifies Java when capture sessions start or end, and stops active
// sessions upon request from Java.
//
// Roles across the three layers:
//
//   Web page         Calls navigator.mediaDevices.getDisplayMedia
//   Renderer process capture_shim.cc intercepts the call, asks the browser process which source
//                    to capture, and invokes the engine once a decision arrives
//   Browser process  This class: forwards the prompt to Java and relays Java's decision back
//                    to the renderer process
//
// See capture_shim.h for why this indirection is needed -- CEF only exposes an allow/deny
// permission hook without source selection.
//
// Threading contract: all methods run on CEF's UI thread. Commands from Java are posted to the
// UI thread by BrowserClient, and IPC messages from the renderer already arrive on the UI thread.

#ifndef VLXHOST_CAPTURE_SERVICE_H_
#define VLXHOST_CAPTURE_SERVICE_H_

#include <cstdint>
#include <map>
#include <string>

#include "include/cef_base.h"
#include "include/cef_browser.h"
#include "include/cef_frame.h"

#include "capture_sources.h"
#include "control_channel.h"

namespace vlx {

class CaptureService {
 public:
  explicit CaptureService(ControlChannel* channel) : channel_(channel) {}

  // Configures whether Java has installed a capture handler. When false, getDisplayMedia falls
  // back to CEF's built-in behavior (capturing the entire primary screen, gated by the standard
  // media permission callback).
  void SetHandled(bool handled) { handled_ = handled; }
  bool handled() const { return handled_; }

  // Enumerates available capture sources and sends them to Java.
  void SendSources(uint32_t request_id);
  // Queries (or actively prompts for) OS screen-recording permission and replies to Java.
  void SendPermission(uint32_t request_id, bool request_access);

  // Handles a screen capture request forwarded from the renderer process.
  void OnPageRequest(CefRefPtr<CefFrame> frame, int64_t call_id, bool audio_requested);
  // Delivers Java's capture source decision back to the renderer.
  void DeliverDecision(CefRefPtr<CefBrowser> browser,
                       int64_t call_id,
                       int action,
                       const std::string& source_id,
                       bool audio,
                       uint32_t request_id);
  // Stops an active capture session as requested by Java.
  void Stop(CefRefPtr<CefBrowser> browser, int64_t session_id, uint32_t request_id);

  // Session lifecycle notifications reported back by the renderer process.
  void OnSessionStarted(int64_t session_id, bool has_audio);
  void OnSessionEnded(int64_t session_id);
  void OnRequestFailed(int64_t call_id, const std::string& name, const std::string& message);

  // Returns true if the page is currently requesting media access for a screen capture we just
  // approved, allowing the permission hook to auto-approve without prompting Java twice.
  //
  // A single screen capture should prompt the handler only once: once the caller has chosen
  // which source to capture, firing a second desktop-capture permission callback would appear
  // redundant.
  //
  // Checking whether `approved_` is non-empty accurately bounds this window: entries reside in
  // `approved_` only between decision approval and stream acquisition (when the media permission
  // check fires), avoiding race conditions with failure cleanup order that a raw counter would suffer.
  bool HasApprovedRequest() const { return !approved_.empty(); }

 private:
  // A capture request that has been approved and is awaiting stream acquisition by the page.
  struct Approved {
    std::string source_id;
    std::string source_name;
    int source_type = 0;
    bool audio = false;
  };

  ControlChannel* const channel_;
  bool handled_ = false;

  // call_id -> approved capture source; moved into `sessions_` once the page acquires the stream.
  std::map<int64_t, Approved> approved_;
  // Active capture sessions, keyed by the originating request's call_id.
  std::map<int64_t, Approved> sessions_;
};

}  // namespace vlx

#endif  // VLXHOST_CAPTURE_SERVICE_H_
