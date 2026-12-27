#include "download_service.h"

#include <cstdio>
#include <utility>

#include "protocol.h"

namespace vlx {
namespace {

// CEF exposes download state as four boolean flags; combine them into one enum.
// Order matters: a canceled download can also report IsComplete(), so check
// canceled and interrupted first.
DownloadState StateOf(CefRefPtr<CefDownloadItem> item) {
  if (item->IsCanceled()) {
    return DownloadState::kCanceled;
  }
  if (item->IsInterrupted()) {
    return DownloadState::kInterrupted;
  }
  if (item->IsComplete()) {
    return DownloadState::kComplete;
  }
  return DownloadState::kInProgress;
}

}  // namespace

// A download is about to start. Hold the callback until Java replies with a
// destination path or cancellation decision.
//
// Returning true indicates we handle the download ourselves. We must not invoke
// callback->Continue synchronously here because choosing the target path
// requires an asynchronous cross-process round trip to Java, which CEF permits.
bool DownloadService::OnBeforeDownload(CefRefPtr<CefBrowser> browser,
                                       CefRefPtr<CefDownloadItem> download_item,
                                       const CefString& suggested_name,
                                       CefRefPtr<CefBeforeDownloadCallback> callback) {
  if (!handled_) {
    return false;
  }
  const int64_t id = int64_t(download_item->GetId());
  pending_[id] = callback;
  channel_->SendEvent(msg::kDownloadStarted,
                      BodyWriter()
                          .I64(id)
                          .Str(download_item->GetURL().ToString())
                          .Str(download_item->GetOriginalUrl().ToString())
                          .Str(suggested_name.ToString())
                          .Str(download_item->GetMimeType().ToString())
                          .Str(download_item->GetContentDisposition().ToString())
                          .I64(download_item->GetTotalBytes())
                          .Take());
  return true;
}

// Receives progress, pause, completion, and failure updates (invoked repeatedly per download).
void DownloadService::OnDownloadUpdated(CefRefPtr<CefBrowser> browser,
                                        CefRefPtr<CefDownloadItem> download_item,
                                        CefRefPtr<CefDownloadItemCallback> callback) {
  if (!handled_) {
    return;
  }
  const int64_t id = int64_t(download_item->GetId());
  const DownloadState state = StateOf(download_item);
  const bool done = state != DownloadState::kInProgress;

  if (done) {
    // Clean up tracking entries once terminal so long-running instances do not accumulate stale maps.
    controls_.erase(id);
    pending_.erase(id);
  } else {
    controls_[id] = callback;
  }

  channel_->SendEvent(msg::kDownloadUpdated,
                      BodyWriter()
                          .I64(id)
                          .I32(int32_t(state))
                          .U8(download_item->IsPaused() ? 1 : 0)
                          .I64(download_item->GetReceivedBytes())
                          .I64(download_item->GetTotalBytes())
                          .I64(download_item->GetCurrentSpeed())
                          .I32(download_item->GetPercentComplete())
                          .Str(download_item->GetFullPath().ToString())
                          .I32(int32_t(download_item->GetInterruptReason()))
                          .Take());
}

void DownloadService::DeliverDecision(int64_t download_id,
                                      bool proceed,
                                      const std::string& path) {
  auto found = pending_.find(download_id);
  if (found == pending_.end()) {
    // Download already vanished (browser closed or late reply); ignore quietly.
    return;
  }
  CefRefPtr<CefBeforeDownloadCallback> callback = found->second;
  pending_.erase(found);
  if (!proceed) {
    // Dropping CefBeforeDownloadCallback without calling Continue cancels the
    // download; calling Continue with an empty path would download to the default location instead.
    return;
  }
  // Always pass show_dialog = false: off-screen rendering has no native parent window for OS file dialogs.
  callback->Continue(CefString(path), false);
}

void DownloadService::Control(int64_t download_id, DownloadAction action) {
  auto found = controls_.find(download_id);
  if (found == controls_.end()) {
    return;
  }
  switch (action) {
    case DownloadAction::kPause:
      found->second->Pause();
      break;
    case DownloadAction::kResume:
      found->second->Resume();
      break;
    case DownloadAction::kCancel:
      found->second->Cancel();
      break;
  }
}

}  // namespace vlx
