#include "js_dialog_service.h"

#include <utility>
#include <vector>

#include "protocol.h"

namespace vlx {

// Page invoked alert, confirm, or prompt.
//
// Returning true claims custom handling. We cannot reply synchronously here because obtaining
// the decision requires an asynchronous IPC round-trip to Java. CEF allows custom JS dialogs
// to complete asynchronously as long as `callback` is eventually invoked.
bool JsDialogService::OnJSDialog(CefRefPtr<CefBrowser> browser,
                                 const CefString& origin_url,
                                 JSDialogType dialog_type,
                                 const CefString& message_text,
                                 const CefString& default_prompt_text,
                                 CefRefPtr<CefJSDialogCallback> callback,
                                 bool& suppress_message) {
  if (!handled_) {
    // When no Java dialog handler is installed, suppress the dialog rather than falling back
    // to CEF's default handler.
    //
    // In off-screen rendering no native dialog is displayed, so CEF's default handler would
    // block the renderer main thread indefinitely waiting for dismissal. Suppressing lets script
    // execution proceed immediately (confirm returns false, prompt returns null).
    suppress_message = true;
    return false;
  }
  JsDialogKind kind = JsDialogKind::kAlert;
  switch (dialog_type) {
    case JSDIALOGTYPE_ALERT:
      kind = JsDialogKind::kAlert;
      break;
    case JSDIALOGTYPE_CONFIRM:
      kind = JsDialogKind::kConfirm;
      break;
    case JSDIALOGTYPE_PROMPT:
      kind = JsDialogKind::kPrompt;
      break;
    default:
      // Guard against sentinel/count enum values or future dialog types by treating them as alerts.
      break;
  }
  return Ask(kind, origin_url.ToString(), message_text.ToString(),
             default_prompt_text.ToString(), false, callback);
}

// Page has a beforeunload handler and is about to navigate away or reload.
bool JsDialogService::OnBeforeUnloadDialog(CefRefPtr<CefBrowser> browser,
                                           const CefString& message_text,
                                           bool is_reload,
                                           CefRefPtr<CefJSDialogCallback> callback) {
  if (!handled_) {
    // OnBeforeUnloadDialog has no `suppress_message` flag, and delegating to CEF's default
    // handler would stall navigation in off-screen mode for the same reason as OnJSDialog.
    // Allow navigation/reload immediately when unhandled.
    callback->Continue(true, CefString());
    return true;
  }
  return Ask(JsDialogKind::kBeforeUnload, std::string(), message_text.ToString(),
             std::string(), is_reload, callback);
}

// Navigation or page teardown invalidates any pending dialogs. CEF invokes this unconditionally
// whether or not dialogs are pending, so clear the pending map and notify Java; any late reply
// from Java will safely be ignored as unknown.
void JsDialogService::OnResetDialogState(CefRefPtr<CefBrowser> browser) {
  for (const auto& item : pending_) {
    channel_->SendEvent(msg::kCallbackInvalidated, BodyWriter().U8(1).I64(item.first).Take());
  }
  pending_.clear();
}

bool JsDialogService::Ask(JsDialogKind kind,
                          const std::string& origin_url,
                          const std::string& message_text,
                          const std::string& default_prompt_text,
                          bool is_reload,
                          CefRefPtr<CefJSDialogCallback> callback) {
  const int64_t id = next_id_++;
  pending_[id] = PendingDialog{callback, kind};
  channel_->SendEvent(msg::kJsDialog, BodyWriter()
                                          .I64(id)
                                          .I32(int32_t(kind))
                                          .Str(origin_url)
                                          .Str(message_text)
                                          .Str(default_prompt_text)
                                          .U8(is_reload ? 1 : 0)
                                          .Take());
  return true;
}

bool JsDialogService::IsBeforeUnloadDialog(int64_t dialog_id) const {
  auto found = pending_.find(dialog_id);
  return found != pending_.end() && found->second.kind == JsDialogKind::kBeforeUnload;
}

void JsDialogService::CancelScriptDialogs() {
  std::vector<std::pair<int64_t, CefRefPtr<CefJSDialogCallback>>> cancelled;
  for (auto it = pending_.begin(); it != pending_.end();) {
    if (it->second.kind == JsDialogKind::kBeforeUnload) {
      ++it;
      continue;
    }
    cancelled.emplace_back(it->first, it->second.callback);
    it = pending_.erase(it);
  }
  // Remove every selected token before invoking callbacks, which may reenter
  // dialog state handling. A late Java reply can no longer complete the token.
  for (const auto& item : cancelled) {
    channel_->SendEvent(msg::kCallbackInvalidated, BodyWriter().U8(1).I64(item.first).Take());
  }
  for (const auto& item : cancelled) {
    item.second->Continue(false, CefString());
  }
}

void JsDialogService::DeliverResult(int64_t dialog_id,
                                    JsDialogAction action,
                                    const std::string& text) {
  auto found = pending_.find(dialog_id);
  if (found == pending_.end()) {
    // Dialog was already invalidated (e.g., page navigated away or reply arrived late); ignore quietly.
    return;
  }
  CefRefPtr<CefJSDialogCallback> callback = found->second.callback;
  pending_.erase(found);
  switch (action) {
    case JsDialogAction::kOk:
      callback->Continue(true, CefString(text));
      break;
    case JsDialogAction::kCancel:
      callback->Continue(false, CefString());
      break;
  }
}

}  // namespace vlx
