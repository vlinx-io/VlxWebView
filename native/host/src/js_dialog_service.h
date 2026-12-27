// JavaScript dialogs: handles alert, confirm, prompt, and beforeunload confirmation dialogs,
// forwarding requests to Java and resuming page execution once Java responds.
//
// Off-screen rendering has no native browser window to display built-in dialogs, so hooking
// CefJSDialogHandler lets the embedder render its own UI or respond programmatically.

#ifndef VLXHOST_JS_DIALOG_SERVICE_H_
#define VLXHOST_JS_DIALOG_SERVICE_H_

#include <cstdint>
#include <map>
#include <string>

#include "include/cef_jsdialog_handler.h"

#include "control_channel.h"

namespace vlx {

// Dialog kinds matching JsDialogType on the Java side. The first three map to CEF's
// cef_jsdialog_type_t; beforeunload arrives through a separate CEF callback.
enum class JsDialogKind {
  kAlert = 0,
  kConfirm = 1,
  kPrompt = 2,
  kBeforeUnload = 3,
};

// Java response actions matching JsDialogResponse on the Java side.
enum class JsDialogAction {
  // Confirmed ("OK"): carries user input text for prompt, or "leave page" for beforeunload.
  kOk = 0,
  // Cancelled: equivalent to OK for alert (single button), or "stay on page" for beforeunload.
  kCancel = 1,
};

// All methods execute on the CEF UI thread: CefJSDialogHandler callbacks arrive on the UI thread,
// and incoming Java commands are posted to the UI thread by BrowserClient, so no locking is required.
class JsDialogService : public CefJSDialogHandler {
 public:
  explicit JsDialogService(ControlChannel* channel) : channel_(channel) {}

  // Updates whether a Java dialog handler is installed. When false, dialogs are auto-suppressed/allowed.
  void SetHandled(bool handled) { handled_ = handled; }

  // Delivers Java's decision for a pending dialog.
  void DeliverResult(int64_t dialog_id, JsDialogAction action, const std::string& text);
  bool IsBeforeUnloadDialog(int64_t dialog_id) const;

  // Revoke page dialogs before an explicit navigation without approving or
  // cancelling a separate beforeunload decision.
  void CancelScriptDialogs();

  // CefJSDialogHandler
  bool OnJSDialog(CefRefPtr<CefBrowser> browser,
                  const CefString& origin_url,
                  JSDialogType dialog_type,
                  const CefString& message_text,
                  const CefString& default_prompt_text,
                  CefRefPtr<CefJSDialogCallback> callback,
                  bool& suppress_message) override;
  bool OnBeforeUnloadDialog(CefRefPtr<CefBrowser> browser,
                            const CefString& message_text,
                            bool is_reload,
                            CefRefPtr<CefJSDialogCallback> callback) override;
  void OnResetDialogState(CefRefPtr<CefBrowser> browser) override;

 private:
  // Registers a pending dialog and sends a notification event to Java.
  bool Ask(JsDialogKind kind,
           const std::string& origin_url,
           const std::string& message_text,
           const std::string& default_prompt_text,
           bool is_reload,
           CefRefPtr<CefJSDialogCallback> callback);

  ControlChannel* const channel_;
  bool handled_ = false;
  int64_t next_id_ = 1;

  // Dialogs awaiting a response from Java.
  struct PendingDialog {
    CefRefPtr<CefJSDialogCallback> callback;
    JsDialogKind kind;
  };
  std::map<int64_t, PendingDialog> pending_;
  IMPLEMENT_REFCOUNTING(JsDialogService);
};

}  // namespace vlx

#endif  // VLXHOST_JS_DIALOG_SERVICE_H_
