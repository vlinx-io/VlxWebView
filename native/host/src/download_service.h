// Download management: reports download start, progress, and completion to Java,
// and executes pause, resume, and cancel commands from Java.
//
// Java chooses the target file path: when a download starts, the host holds the
// CefBeforeDownloadCallback asynchronously (without blocking any thread) until
// Java replies with a destination path or cancels.

#ifndef VLXHOST_DOWNLOAD_SERVICE_H_
#define VLXHOST_DOWNLOAD_SERVICE_H_

#include <cstdint>
#include <map>
#include <string>

#include "include/cef_download_handler.h"

#include "control_channel.h"

namespace vlx {

// Matches DownloadAction on the Java side.
enum class DownloadAction {
  kPause = 0,
  kResume = 1,
  kCancel = 2,
};

// Download lifecycle state, matching DownloadState on the Java side.
enum class DownloadState {
  kInProgress = 0,
  kComplete = 1,
  kCanceled = 2,
  kInterrupted = 3,
};

// All methods execute on the CEF UI thread (CefDownloadHandler callbacks arrive
// on the UI thread, and Java commands are posted to the UI thread by
// BrowserClient), so no internal mutex is required.
class DownloadService : public CefDownloadHandler {
 public:
  explicit DownloadService(ControlChannel* channel) : channel_(channel) {}

  // Whether Java installed a download handler. When false, OnBeforeDownload
  // returns false to fall back to CEF's default behavior (canceled in Alloy OSR)
  // without emitting download events.
  void SetHandled(bool handled) { handled_ = handled; }

  // Delivers Java's decision for a pending download. If proceed is true and
  // path is empty, CEF uses the suggested filename in the default directory.
  void DeliverDecision(int64_t download_id, bool proceed, const std::string& path);
  // Pauses, resumes, or cancels an active download.
  void Control(int64_t download_id, DownloadAction action);

  // CefDownloadHandler
  bool OnBeforeDownload(CefRefPtr<CefBrowser> browser,
                        CefRefPtr<CefDownloadItem> download_item,
                        const CefString& suggested_name,
                        CefRefPtr<CefBeforeDownloadCallback> callback) override;
  void OnDownloadUpdated(CefRefPtr<CefBrowser> browser,
                         CefRefPtr<CefDownloadItem> download_item,
                         CefRefPtr<CefDownloadItemCallback> callback) override;

 private:
  ControlChannel* const channel_;
  bool handled_ = false;

  // Downloads awaiting Java's initial destination/cancel decision.
  std::map<int64_t, CefRefPtr<CefBeforeDownloadCallback>> pending_;
  // Latest control callback per active download used for pause/resume/cancel.
  //
  // Refreshed on every OnDownloadUpdated callback: CEF forbids retaining
  // CefDownloadItem past the callback, and keeping the freshest
  // CefDownloadItemCallback provided on each update avoids stale references.
  std::map<int64_t, CefRefPtr<CefDownloadItemCallback>> controls_;
  IMPLEMENT_REFCOUNTING(DownloadService);
};

}  // namespace vlx

#endif  // VLXHOST_DOWNLOAD_SERVICE_H_
