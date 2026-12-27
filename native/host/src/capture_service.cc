#include "capture_service.h"

#include "capture_shim.h"

namespace vlx {
namespace {

// Serializes a list of capture sources into the message body: count followed by 6 fields per source.
void WriteSources(BodyWriter& writer, const std::vector<CaptureSource>& sources) {
  writer.I32(int32_t(sources.size()));
  for (const CaptureSource& source : sources) {
    writer.I32(source.type)
        .Str(source.id)
        .Str(source.name)
        .Str(source.owner)
        .I32(source.width)
        .I32(source.height);
  }
}

// Sends a process message to the main frame's renderer; no-op if the frame no longer exists.
void SendToRenderer(CefRefPtr<CefBrowser> browser,
                    const char* name,
                    const std::string& first,
                    const std::string& second) {
  if (!browser) {
    return;
  }
  CefRefPtr<CefFrame> frame = browser->GetMainFrame();
  if (!frame) {
    return;
  }
  CefRefPtr<CefProcessMessage> message = CefProcessMessage::Create(name);
  message->GetArgumentList()->SetString(0, first);
  if (!second.empty()) {
    message->GetArgumentList()->SetString(1, second);
  }
  frame->SendProcessMessage(PID_RENDERER, message);
}

}  // namespace

void CaptureService::SendSources(uint32_t request_id) {
  BodyWriter writer;
  writer.U8(HasScreenRecordingPermission() ? 1 : 0);
  WriteSources(writer, ListCaptureSources());
  Message response;
  response.type = msg::kCaptureSourceList;
  response.request_id = request_id;
  response.body = writer.Take();
  channel_->Send(response);
}

void CaptureService::SendPermission(uint32_t request_id, bool request_access) {
  const bool granted =
      request_access ? RequestScreenRecordingPermission() : HasScreenRecordingPermission();
  Message response;
  response.type = msg::kCapturePermissionInfo;
  response.request_id = request_id;
  response.body = BodyWriter().U8(granted ? 1 : 0).Take();
  channel_->Send(response);
}

void CaptureService::OnPageRequest(CefRefPtr<CefFrame> frame,
                                   int64_t call_id,
                                   bool audio_requested) {
  if (!handled_) {
    // When unhandled by Java, fall back to CEF's default behavior: capture the entire primary
    // screen while routing access checks through the standard permission handler.
    CefRefPtr<CefProcessMessage> answer = CefProcessMessage::Create(capmsg::kAnswer);
    answer->GetArgumentList()->SetString(0, std::to_string(call_id));
    answer->GetArgumentList()->SetInt(1, kCaptureActionDefault);
    answer->GetArgumentList()->SetString(2, "");
    answer->GetArgumentList()->SetBool(3, false);
    answer->GetArgumentList()->SetString(4, std::to_string(call_id));
    if (frame) {
      frame->SendProcessMessage(PID_RENDERER, answer);
    }
    return;
  }

  BodyWriter writer;
  writer.I64(call_id)
      .Str(frame ? frame->GetURL().ToString() : std::string())
      .U8(audio_requested ? 1 : 0)
      .U8(HasScreenRecordingPermission() ? 1 : 0);
  WriteSources(writer, ListCaptureSources());
  channel_->SendEvent(msg::kCaptureRequest, writer.Take());
}

void CaptureService::DeliverDecision(CefRefPtr<CefBrowser> browser,
                                     int64_t call_id,
                                     int action,
                                     const std::string& source_id,
                                     bool audio,
                                     uint32_t request_id) {
  if (action == kCaptureActionSelect) {
    Approved approved;
    approved.source_id = source_id;
    approved.audio = audio;
    // Resolve human-readable name and type from the current source list; if absent, keeping
    // only the source ID still works because capture routing depends solely on the ID.
    for (const CaptureSource& source : ListCaptureSources()) {
      if (source.id == source_id) {
        approved.source_name = source.name;
        approved.source_type = source.type;
        break;
      }
    }
    approved_[call_id] = approved;
  } else if (action == kCaptureActionDefault) {
    Approved approved;
    approved.source_name = "Entire Primary Screen";
    approved.source_type = 0;
    // The caller approved default capture here as well, so auto-approve the subsequent media
    // permission check rather than surfacing an unexpected permission denial to the page.
    approved_[call_id] = approved;
  }

  CefRefPtr<CefProcessMessage> answer = CefProcessMessage::Create(capmsg::kAnswer);
  answer->GetArgumentList()->SetString(0, std::to_string(call_id));
  answer->GetArgumentList()->SetInt(1, action);
  answer->GetArgumentList()->SetString(2, source_id);
  answer->GetArgumentList()->SetBool(3, audio);
  answer->GetArgumentList()->SetString(4, std::to_string(call_id));
  if (browser && browser->GetMainFrame()) {
    browser->GetMainFrame()->SendProcessMessage(PID_RENDERER, answer);
  }
  channel_->SendOk(request_id);
}

void CaptureService::Stop(CefRefPtr<CefBrowser> browser,
                          int64_t session_id,
                          uint32_t request_id) {
  if (sessions_.find(session_id) == sessions_.end()) {
    channel_->SendError(request_id, "Screen capture session not found; it may have already ended");
    return;
  }
  SendToRenderer(browser, capmsg::kStop, std::to_string(session_id), std::string());
  channel_->SendOk(request_id);
}

void CaptureService::OnSessionStarted(int64_t session_id, bool has_audio) {
  auto it = approved_.find(session_id);
  Approved approved = it != approved_.end() ? it->second : Approved{};
  if (it != approved_.end()) {
    approved_.erase(it);
  }
  approved.audio = has_audio;
  sessions_[session_id] = approved;

  channel_->SendEvent(msg::kCaptureStarted, BodyWriter()
                                                .I64(session_id)
                                                .Str(approved.source_id)
                                                .Str(approved.source_name)
                                                .I32(approved.source_type)
                                                .U8(has_audio ? 1 : 0)
                                                .Take());
}

void CaptureService::OnSessionEnded(int64_t session_id) {
  if (sessions_.erase(session_id) == 0) {
    return;
  }
  channel_->SendEvent(msg::kCaptureStopped,
                      BodyWriter().I64(session_id).Str(std::string()).Take());
}

void CaptureService::OnRequestFailed(int64_t call_id,
                                     const std::string& name,
                                     const std::string& message) {
  approved_.erase(call_id);
  // Report failures as a kCaptureStopped event carrying the failure reason so callers that
  // approved a capture request are notified rather than left waiting indefinitely.
  std::string reason = name.empty() ? message : (name + ": " + message);
  channel_->SendEvent(msg::kCaptureStopped,
                      BodyWriter().I64(call_id).Str(reason).Take());
}

}  // namespace vlx
