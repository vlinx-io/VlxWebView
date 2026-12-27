// Renderer-side shim: intercepts navigator.mediaDevices.getDisplayMedia so the embedder
// can choose which screen or window to capture.
//
// Why intercept in the page context: CEF only exposes an allow/deny permission hook
// (CefPermissionHandler::OnRequestMediaAccessPermission) without a source-picker API.
// Inside libcef/browser/media_access_query.cc, when a page does not specify a device ID,
// CEF hardcodes a DesktopMediaID representing the entire primary screen.
//
// However, when the page **does** specify a device ID via Chromium's legacy desktop capture
// constraints (`chromeMediaSource: 'desktop'` and `chromeMediaSourceId: '<id>'` in getUserMedia),
// CEF passes that string to DesktopMediaID::Parse (the same mechanism Electron's desktopCapturer uses).
//
// This shim replaces getDisplayMedia with a wrapper that asks the browser process which source
// to capture, then invokes getUserMedia with those legacy constraints. To the web page it remains
// a standard Promise resolving to a MediaStream with zero page-code changes required.
//
// Threading contract: all methods run on the renderer main thread (TID_RENDERER).

#ifndef VLXHOST_CAPTURE_SHIM_H_
#define VLXHOST_CAPTURE_SHIM_H_

#include <cstdint>
#include <map>
#include <string>

#include "include/cef_frame.h"
#include "include/cef_process_message.h"
#include "include/cef_v8.h"

namespace vlx {

// Process message names exchanged between the renderer and browser processes for screen capture.
namespace capmsg {
// Renderer -> Browser: page requested screen capture; asks which source to use. Args: call_id, audio_requested.
constexpr char kRequest[] = "vlx.capture.request";
// Browser -> Renderer: capture decision resolved. Args: call_id, action, source_id, audio, session_id.
constexpr char kAnswer[] = "vlx.capture.answer";
// Renderer -> Browser: capture stream started. Args: session_id, has_audio.
constexpr char kStarted[] = "vlx.capture.started";
// Renderer -> Browser: capture session ended. Args: session_id.
constexpr char kEnded[] = "vlx.capture.ended";
// Renderer -> Browser: capture request failed. Args: session_id, error_name, error_message.
constexpr char kFailed[] = "vlx.capture.failed";
// Browser -> Renderer: stop an active capture session. Args: session_id.
constexpr char kStop[] = "vlx.capture.stop";
}  // namespace capmsg

// Action codes in kAnswer, aligned with CaptureDecision ordinals on the Java side.
constexpr int kCaptureActionSelect = 0;   // Capture the specified source
constexpr int kCaptureActionCancel = 1;   // Deny capture
constexpr int kCaptureActionDefault = 2;  // Use engine default (entire primary screen)

class CaptureShim : public CefV8Handler {
 public:
  CaptureShim();

  // Installs the shim immediately upon V8 context creation for each frame before page scripts can cache the original method.
  void OnContextCreated(CefRefPtr<CefFrame> frame, CefRefPtr<CefV8Context> context);
  void OnContextReleased(CefRefPtr<CefV8Context> context);

  // Handles capture IPC messages from the browser process. Returns true if recognized.
  bool OnProcessMessage(CefRefPtr<CefFrame> frame,
                        const std::string& name,
                        CefRefPtr<CefListValue> args);

  // CefV8Handler: entry point invoked when the injected JS shim calls the native bridge function.
  bool Execute(const CefString& name,
               CefRefPtr<CefV8Value> object,
               const CefV8ValueList& arguments,
               CefRefPtr<CefV8Value>& retval,
               CefString& exception) override;

 private:
  // An in-flight capture request awaiting a decision from the browser process.
  struct PendingRequest {
    CefRefPtr<CefV8Value> promise;
    CefRefPtr<CefV8Context> context;
  };

  // Installed shim callback for a V8 context, invoked when the browser process requests session termination.
  struct Installed {
    CefRefPtr<CefV8Value> stopCallback;
    CefRefPtr<CefV8Context> context;
  };

  int64_t next_call_ = 1;
  int64_t id_salt_ = 0;
  std::map<int64_t, PendingRequest> requests_;
  std::map<int64_t, Installed> installed_;
  int64_t next_installed_ = 1;

  IMPLEMENT_REFCOUNTING(CaptureShim);
  DISALLOW_COPY_AND_ASSIGN(CaptureShim);
};

}  // namespace vlx

#endif  // VLXHOST_CAPTURE_SHIM_H_
