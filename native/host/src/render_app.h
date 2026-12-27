// Renderer-process services.
//
// V8 exists only inside the renderer process: CefV8Value and CefV8Context are
// completely inaccessible from the browser process. Script execution must therefore
// run here, with the browser process forwarding requests and results over CEF's
// CefProcessMessage IPC.
//
// This browser-process <-> renderer-process request/response skeleton is also
// reused for DOM access.
//
// Threading contract: all methods of this class execute on the renderer main
// thread (TID_RENDERER), so members require no locking.

#ifndef VLXHOST_RENDER_APP_H_
#define VLXHOST_RENDER_APP_H_

#include <cstdint>
#include <map>
#include <string>
#include <vector>

#include "include/cef_app.h"
#include "include/cef_render_process_handler.h"
#include "include/cef_v8.h"

#include "capture_shim.h"
#include "dom_runtime.h"
#include "js_value.h"

namespace vlx {

class RenderApp : public CefApp, public CefRenderProcessHandler, public CefV8Handler {
 public:
  RenderApp();

  // CefApp
  CefRefPtr<CefRenderProcessHandler> GetRenderProcessHandler() override { return this; }
  // Custom schemes must be registered identically in every process; otherwise the
  // renderer does not treat URLs like app://... as valid standard URLs, breaking
  // CORS checks and fetch. The list is passed by the browser process via --vlx-scheme.
  void OnRegisterCustomSchemes(CefRawPtr<CefSchemeRegistrar> registrar) override;
  void OnWebKitInitialized() override;

  // CefRenderProcessHandler
  //
  // Injection happens here: once per frame as soon as its V8 context is created.
  // Navigations create new contexts and iframes each have their own; missing any
  // causes "works once, then stops working" behavior.
  void OnContextCreated(CefRefPtr<CefBrowser> browser,
                        CefRefPtr<CefFrame> frame,
                        CefRefPtr<CefV8Context> context) override;
  void OnContextReleased(CefRefPtr<CefBrowser> browser,
                         CefRefPtr<CefFrame> frame,
                         CefRefPtr<CefV8Context> context) override;
  bool OnProcessMessageReceived(CefRefPtr<CefBrowser> browser,
                                CefRefPtr<CefFrame> frame,
                                CefProcessId source_process,
                                CefRefPtr<CefProcessMessage> message) override;

  // CefV8Handler: handles page calls to window.<injectedName>.someFunc(...).
  bool Execute(const CefString& name,
               CefRefPtr<CefV8Value> object,
               const CefV8ValueList& arguments,
               CefRefPtr<CefV8Value>& retval,
               CefString& exception) override;

 private:
  // An unsettled Promise waiting for Java to finish computing a call result.
  struct PendingCall {
    CefRefPtr<CefV8Value> promise;
    CefRefPtr<CefV8Context> context;
  };

  // Entry in the JS handle table. V8 values can only be accessed in their owning context,
  // so the context is stored alongside the value.
  struct HandleEntry {
    CefRefPtr<CefV8Value> value;
    CefRefPtr<CefV8Context> context;
    bool symbol_box = false;
  };

  struct JavaProxyEntry {
    CefRefPtr<CefV8Value> value;
    CefRefPtr<CefV8Context> context;
    int64_t java_id;
  };

  struct SymbolBridge {
    CefRefPtr<CefV8Context> context;
    CefRefPtr<CefV8Value> invoke;
  };

  void HandleEval(CefRefPtr<CefFrame> frame, CefRefPtr<CefListValue> args);
  void HandleCallResult(CefRefPtr<CefListValue> args);
  void HandleRelease(CefRefPtr<CefListValue> args);
  void HandleObjectOp(CefRefPtr<CefFrame> frame, CefRefPtr<CefListValue> args);
  JsValue RunObjectOp(CefRefPtr<CefFrame> frame,
                      CefRefPtr<CefV8Context> context,
                      CefRefPtr<CefV8Value> target,
                      int op,
                      const std::string& name,
                      CefRefPtr<CefListValue> args);
  std::string TypeNameOf(CefRefPtr<CefV8Context> context, CefRefPtr<CefV8Value> value);
  CefRefPtr<CefV8Value> MakeJavaProxy(CefRefPtr<CefV8Context> context, int64_t id,
                                      bool function = false);
  // Synchronous JS-to-Java calls: encode the call as an XHR request body and
  // decode the response body back into a V8 return value (or exception).
  bool SyncEncode(const CefV8ValueList& arguments, CefRefPtr<CefV8Value>& retval, CefString& exception);
  bool SyncDecode(const CefV8ValueList& arguments, CefRefPtr<CefV8Value>& retval, CefString& exception);
  JsValue ExceptionOf(CefRefPtr<CefV8Value> value, const char* fallback);
  JsValue Invoke(CefRefPtr<CefV8Context> context, CefRefPtr<CefV8Value> function,
                 CefRefPtr<CefV8Value> self, const CefV8ValueList& arguments);

  // Convert a V8 value into an IPC-serializable representation. When keep_handle is true,
  // objects are retained in the handle table so Java can reference them later by ID;
  // when false, only JSON is sent without retaining a handle.
  JsValue Convert(CefRefPtr<CefV8Context> context,
                  CefRefPtr<CefV8Value> value,
                  bool keep_handle);
  // Call JSON.stringify within the context. Returns empty string if unserializable (cycles, functions).
  std::string Stringify(CefRefPtr<CefV8Context> context, CefRefPtr<CefV8Value> value);
  // Restore an IPC-serialized JsValue back into a V8 value.
  CefRefPtr<CefV8Value> Restore(CefRefPtr<CefV8Context> context, const JsValue& value);

  // Java-registered injections: scripts and stylesheets applied on each new context.
  // Stored per browser ID (a single renderer process may host pages from multiple browsers).
  struct Injections {
    std::vector<std::string> js;
    std::vector<std::string> css;
  };
  std::map<int, Injections> injections_;
  void ApplyInjections(int browser_id, CefRefPtr<CefV8Context> context);
  std::string object_name_;
  // Upper 32 bits of IDs hold the process salt. Cross-site navigations spawn a new
  // renderer process; without a salt, both processes starting at 1 would collide on Java's side.
  int64_t id_salt_;
  int64_t next_handle_ = 1;
  int64_t next_call_ = 1;
  std::map<int64_t, HandleEntry> handles_;
  std::vector<JavaProxyEntry> java_proxies_;
  std::vector<SymbolBridge> symbol_bridges_;
  // Per-context synchronous caller built before page scripts run, capturing the original XMLHttpRequest.
  struct SyncCaller {
    CefRefPtr<CefV8Context> context;
    CefRefPtr<CefV8Value> function;
  };
  std::vector<SyncCaller> sync_callers_;
  std::map<int64_t, PendingCall> calls_;
  // Java Promise handlers are invalidated when their V8 context is released; do not retain across navigations.
  std::map<int64_t, CefRefPtr<CefV8Context>> promise_subscriptions_;

  // DOM runtime. Shares the same IPC channel and context lifecycle as JS, with a separate handle table.
  DomRuntime dom_;

  // Screen-capture shim. Implements its own CefV8Handler independently of this class's injection.
  CefRefPtr<CaptureShim> capture_ = new CaptureShim();

  IMPLEMENT_REFCOUNTING(RenderApp);
};

}  // namespace vlx

#endif  // VLXHOST_RENDER_APP_H_
