// Browser-process JavaScript bridge service: forwards requests from Java to renderer processes
// and routes renderer results and callbacks back to Java.
//
// Never touches V8 directly; only routes messages and tracks in-flight requests/handles across
// frames.
//
// Threading contract: all JsService methods execute on the CEF UI thread
// (CefClient::OnProcessMessageReceived and tasks posted by BrowserClient both run on TID_UI),
// so member tables require no mutexes.

#ifndef VLXHOST_JS_SERVICE_H_
#define VLXHOST_JS_SERVICE_H_

#include <cstdint>
#include <map>
#include <string>
#include <vector>

#include "include/cef_browser.h"
#include "include/cef_frame.h"
#include "include/cef_process_message.h"
#include "include/cef_resource_handler.h"
#include "include/cef_resource_request_handler.h"

#include "control_channel.h"
#include "js_value.h"
#include "dom_service.h"

namespace vlx {

class JsService;

// Browser-process resource handler for synchronous JS-to-Java XHR calls (vlxsync://call/).
// The POST body contains the encoded call, which is forwarded to Java on the UI thread;
// Java's reply becomes the HTTP response body. CEF invokes CefResourceHandler methods on the
// IO thread. Times out automatically if Java does not respond so the page does not hang forever.
class SyncCallResourceHandler : public CefResourceHandler {
 public:
  SyncCallResourceHandler(JsService* js, CefRefPtr<CefBaseRefCounted> owner, CefRefPtr<CefFrame> frame)
      : js_(js), owner_(owner), frame_(frame) {}

  bool Open(CefRefPtr<CefRequest> request, bool& handle_request,
            CefRefPtr<CefCallback> callback) override;
  void GetResponseHeaders(CefRefPtr<CefResponse> response, int64_t& response_length,
                          CefString& redirect_url) override;
  bool Read(void* data_out, int bytes_to_read, int& bytes_read,
            CefRefPtr<CefResourceReadCallback> callback) override;
  void Cancel() override;

  // Delivers the wire-encoded reply ([ok, value_or_error]). Safe to call from any thread.
  void Deliver(std::string reply);

 private:
  void DeliverOnIo(std::string reply);

  JsService* const js_;
  // Retains the owner of JsService (BrowserClient) until the request finishes.
  CefRefPtr<CefBaseRefCounted> owner_;
  CefRefPtr<CefFrame> frame_;
  CefRefPtr<CefCallback> callback_;
  bool done_ = false;
  std::string body_;
  size_t offset_ = 0;
  IMPLEMENT_REFCOUNTING(SyncCallResourceHandler);
};

// CefResourceRequestHandler dedicated to vlxsync:// requests, returning SyncCallResourceHandler.
class SyncCallRequestHandler : public CefResourceRequestHandler {
 public:
  SyncCallRequestHandler(JsService* js, CefRefPtr<CefBaseRefCounted> owner) : js_(js), owner_(owner) {}
  CefRefPtr<CefResourceHandler> GetResourceHandler(CefRefPtr<CefBrowser> browser,
                                                   CefRefPtr<CefFrame> frame,
                                                   CefRefPtr<CefRequest> request) override {
    return new SyncCallResourceHandler(js_, owner_, frame);
  }

 private:
  JsService* const js_;
  CefRefPtr<CefBaseRefCounted> owner_;
  IMPLEMENT_REFCOUNTING(SyncCallRequestHandler);
};

class JsService {
 public:
  JsService(ControlChannel* channel, DomService* dom) : channel_(channel), dom_(dom) {}

  // Evaluates a script requested by Java and replies with kJsResult under `request_id`.
  void ExecuteJavaScript(CefRefPtr<CefBrowser> browser,
                         const std::string& code,
                         const std::string& source_url,
                         int start_line,
                         uint32_t request_id);
  void ExecuteFrameJavaScript(CefRefPtr<CefFrame> frame,
                              const std::string& code,
                              const std::string& source_url,
                              int start_line,
                              uint32_t request_id);

  // Releases a JS object handle held by Java by notifying its owning frame's renderer process.
  void ReleaseHandle(CefRefPtr<CefBrowser> browser, int64_t handle, uint32_t request_id);
  // Performs an operation on an object handle (handle == 0 targets the main frame's global `window`).
  void ObjectOp(CefRefPtr<CefBrowser> browser,
                int64_t handle,
                int op,
                const std::string& name,
                const std::vector<JsValue>& args,
                uint32_t request_id);

  // Delivers the completion of a Java call initiated by the page back to the renderer Promise.
  void CompleteCall(CefRefPtr<CefBrowser> browser,
                    int64_t call_id,
                    bool ok,
                    const JsValue& value,
                    const std::string& error,
                    uint32_t request_id);

  // Handles renderer process messages; returns true if recognized and handled.
  bool OnProcessMessage(CefRefPtr<CefFrame> frame, CefRefPtr<CefProcessMessage> message);

  // A detached renderer can no longer deliver its context-release message.
  void OnFrameGone(const std::string& frame_id);

  // Starts a synchronous call from the page (`call` is [name, args]): forwards to Java via the
  // standard call pipeline, delivering the reply to `handler` rather than via IPC. UI thread only.
  // `owner` retains the host client while tasks are queued.
  void StartSyncCall(CefRefPtr<CefFrame> frame, CefRefPtr<CefListValue> call,
                     CefRefPtr<SyncCallResourceHandler> handler, CefRefPtr<CefBaseRefCounted> owner);

 private:
  void OnEvalResult(CefRefPtr<CefFrame> frame, CefRefPtr<CefListValue> args);
  // Returns the call ID reported to Java, or 0 if arguments are invalid.
  int64_t OnCall(CefRefPtr<CefFrame> frame, CefRefPtr<CefListValue> args);
  // Fails a pending synchronous XHR call when its frame disappears while waiting for Java.
  void FailSyncCall(int64_t call_id, const std::string& error);
  void OnObjectResult(CefRefPtr<CefFrame> frame, CefRefPtr<CefListValue> args);
  void OnPromise(CefRefPtr<CefFrame> frame, CefRefPtr<CefListValue> args);
  void Remember(CefRefPtr<CefFrame> frame, const JsValue& value);

  // Tracks an in-flight JS-to-Java call so the result can be routed back to the originating frame.
  struct PendingCall {
    std::string frame_id;
    // Call ID assigned by the renderer process, echoed back verbatim in the completion message.
    std::string renderer_call_id;
  };

  struct PendingRequest {
    std::string frame_id;
    uint32_t request_id;
  };

  ControlChannel* const channel_;
  DomService* const dom_;
  int64_t next_eval_id_ = 1;
  int64_t next_call_id_ = 1;
  // Renderer operation ID -> pending Java request awaiting a result.
  std::map<int64_t, PendingRequest> pending_evals_;
  std::map<int64_t, PendingRequest> pending_ops_;
  // Call ID reported to Java -> originating frame and renderer call ID.
  std::map<int64_t, PendingCall> pending_calls_;
  // Synchronous calls: call ID reported to Java -> waiting XHR resource handler.
  std::map<int64_t, CefRefPtr<SyncCallResourceHandler>> sync_calls_;
  int64_t next_sync_call_ = 1;
  // Object handle ID -> owning frame ID, used to locate the renderer process on release.
  std::map<int64_t, std::string> handle_frames_;
  std::map<int64_t, std::string> subscription_frames_;
};

}  // namespace vlx

#endif  // VLXHOST_JS_SERVICE_H_
