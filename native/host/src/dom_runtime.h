// Renderer-process DOM runtime.
//
// The DOM tree lives inside the renderer process and cannot be accessed directly
// from the browser process, so operations such as reading attributes or querying
// elements execute here while the browser process routes calls and tracks handles
// over CefProcessMessage.
//
// Why not cef_dom.h: CefDOMDocument and CefDOMNode are valid only during a
// VisitDOM callback and become invalid as soon as it returns, whereas our Java
// Node objects are long-lived handles that stay valid until explicitly closed or
// invalidated by navigation. Running DOM operations through V8 matches that
// lifetime model.
//
// Using V8 brings two further benefits: XPath and CSS selectors (absent from
// cef_dom.h) are available natively, and node handles are simply retained
// CefV8Value references managed like JS object handles.
//
// Page scripts overriding built-in DOM prototypes cannot interfere: the helper
// table is initialized in OnContextCreated before any page script executes,
// capturing pristine native getters, setters, and methods from prototypes.
//
// Threading: all methods run on the renderer main thread (TID_RENDERER) without locking.

#ifndef VLXHOST_DOM_RUNTIME_H_
#define VLXHOST_DOM_RUNTIME_H_

#include <cstdint>
#include <map>
#include <string>
#include <vector>

#include "include/cef_browser.h"
#include "include/cef_frame.h"
#include "include/cef_process_message.h"
#include "include/cef_v8.h"

#include "dom_ops.h"
#include "dom_value.h"

namespace vlx {

class DomRuntime;

/**
 * Native V8 callback entry point for page DOM events returning to C++.
 *
 * When a listener is registered, the JS helper wraps this native function in a
 * closure and passes the listener ID as the first argument so a single handler
 * instance can demultiplex all active listeners.
 */
class DomEventSink : public CefV8Handler {
 public:
  explicit DomEventSink(DomRuntime* owner) : owner_(owner) {}

  bool Execute(const CefString& name,
               CefRefPtr<CefV8Value> object,
               const CefV8ValueList& arguments,
               CefRefPtr<CefV8Value>& retval,
               CefString& exception) override;

 private:
  DomRuntime* const owner_;

  IMPLEMENT_REFCOUNTING(DomEventSink);
};

class DomRuntime {
 public:
  DomRuntime();

  // Called as soon as a frame's V8 context is created to build the helper table.
  void OnContextCreated(CefRefPtr<CefFrame> frame, CefRefPtr<CefV8Context> context);
  // Invalidates all handles belonging to the released context and notifies the
  // browser process so corresponding Java Node objects are marked invalid.
  void OnContextReleased(CefRefPtr<CefFrame> frame, CefRefPtr<CefV8Context> context);

  // Reuses the DOM handle table when JS evaluation returns a real DOM Node,
  // verifying Node brand checks via pre-captured native getters.
  bool RetainJavaScriptNode(CefRefPtr<CefV8Context> context,
                            CefRefPtr<CefV8Value> value, DomNodeRef* node);
  CefRefPtr<CefV8Value> RestoreJavaScriptNode(CefRefPtr<CefV8Context> context,
                                             const DomNodeRef& node);

  // Executes a DOM call forwarded from the browser process (see dommsg::kCall).
  void HandleCall(CefRefPtr<CefFrame> frame, CefRefPtr<CefListValue> args);
  // Releases a batch of node handles requested by the browser process.
  void HandleRelease(CefRefPtr<CefListValue> args);

  // Handles a registered DOM event fired on the page; fields arrive in a
  // fixed-layout flat array packed by the JS helper.
  void OnPageEvent(const CefString& listener_id, CefRefPtr<CefV8Value> packed);

 private:
  // A tracked V8 context paired with its private helper table.
  struct ContextEntry {
    CefRefPtr<CefV8Context> context;
    // Helper object returned by the bootstrap script; held exclusively by C++
    // and unreachable from page scripts.
    CefRefPtr<CefV8Value> helpers;
    int64_t context_id = 0;
  };

  // Entry in the node handle table. Each V8 value is bound to its owning context.
  struct NodeEntry {
    CefRefPtr<CefV8Value> value;
    int64_t context_id = 0;
  };

  ContextEntry* FindContext(CefRefPtr<CefV8Context> context);
  ContextEntry* FindContextById(int64_t context_id);
  // Builds the helper table if needed; returns nullptr on failure (e.g., non-DOM context).
  ContextEntry* EnsureContext(CefRefPtr<CefV8Context> context);
  // Verifies once per process that the JS helper defines every function in DomOpTable.
  void VerifyOps(const ContextEntry& entry);

  // Converts a JS return value into an IPC DomValue. Nodes arrive packed as
  // [node, nodeType, nodeName, existingHandle].
  DomValue ConvertResult(ContextEntry* entry, CefRefPtr<CefV8Value> value, DomKind expected);
  // Stores a packed [node, nodeType, nodeName, existingHandle] tuple starting at
  // offset in the handle table and returns its IPC reference.
  DomNodeRef RetainAt(ContextEntry* entry, CefRefPtr<CefV8Value> packed, int offset);
  // Restores an IPC DomValue back into a V8 value; missing node handles yield null.
  CefRefPtr<CefV8Value> Restore(const DomValue& value, bool* handle_missing);

  void Reply(CefRefPtr<CefFrame> frame, const std::string& call_id, const DomValue& value);
  void ReplyError(CefRefPtr<CefFrame> frame, const std::string& call_id,
                  const std::string& message);

  // Embeds a renderer-specific salt in the upper 32 bits of IDs so cross-site
  // navigations that swap renderer processes never collide on handle IDs.
  int64_t id_salt_;
  int64_t next_handle_ = 1;
  int64_t next_context_ = 1;
  bool ops_verified_ = false;
  // Preserves any helper bootstrap error so subsequent calls can report the root
  // cause instead of a generic "no V8 context available" message.
  std::string setup_error_;

  std::vector<ContextEntry> contexts_;
  std::map<int64_t, NodeEntry> handles_;
  CefRefPtr<DomEventSink> event_sink_;
};

}  // namespace vlx

#endif  // VLXHOST_DOM_RUNTIME_H_
