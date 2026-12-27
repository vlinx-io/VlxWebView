#include "devtools_service.h"

#include "include/cef_parser.h"

#include "protocol.h"

namespace vlx {

void DevToolsService::Call(CefRefPtr<CefBrowser> browser,
                           const std::string& method,
                           const std::string& params_json,
                           uint32_t request_id) {
  if (!browser) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  CefRefPtr<CefDictionaryValue> params;
  if (!params_json.empty() && params_json != "{}") {
    CefRefPtr<CefValue> parsed = CefParseJSON(params_json, JSON_PARSER_RFC);
    if (!parsed || parsed->GetType() != VTYPE_DICTIONARY) {
      channel_->SendError(request_id, "DevTools method parameters must be a JSON object");
      return;
    }
    params = parsed->GetDictionary();
  }
  CefRefPtr<CefBrowserHost> host = browser->GetHost();
  if (!registration_) {
    registration_ = host->AddDevToolsMessageObserver(this);
  }
  const int message_id = next_message_id_++;
  pending_[message_id] = request_id;
  if (host->ExecuteDevToolsMethod(message_id, method, params) == 0) {
    pending_.erase(message_id);
    channel_->SendError(request_id, "Engine rejected DevTools method: " + method);
  }
}

void DevToolsService::OnDevToolsMethodResult(CefRefPtr<CefBrowser> browser,
                                             int message_id,
                                             bool success,
                                             const void* result,
                                             size_t result_size) {
  auto it = pending_.find(message_id);
  if (it == pending_.end()) {
    return;
  }
  const uint32_t request_id = it->second;
  pending_.erase(it);
  const std::string text(static_cast<const char*>(result), result_size);
  if (!success) {
    channel_->SendError(request_id, "DevTools method failed: " + text);
    return;
  }
  channel_->Send(Message{msg::kStringsResult, request_id, BodyWriter().I32(1).Str(text).Take()});
}

}  // namespace vlx
