// Browser-process DOM service: routes DOM requests from Java to the renderer
// process and forwards results and events back to Java.
//
// It never touches DOM objects directly; its sole responsibilities are message
// forwarding and tracking which frame and V8 context own each active handle,
// following the same pattern as JsService.
//
// Threading: all methods run on the CEF UI thread without internal locking.

#ifndef VLXHOST_DOM_SERVICE_H_
#define VLXHOST_DOM_SERVICE_H_

#include <cstdint>
#include <map>
#include <string>
#include <vector>

#include "include/cef_browser.h"
#include "include/cef_frame.h"
#include "include/cef_process_message.h"

#include "control_channel.h"
#include "dom_value.h"

namespace vlx {

class DomService {
 public:
  explicit DomService(ControlChannel* channel) : channel_(channel) {}

  // Records frame/context routing when JS evaluation returns a real DOM Node so
  // subsequent DOM calls and handle releases work seamlessly.
  void RememberJavaScriptNode(const DomNodeRef& node, const std::string& frame_id) {
    RecordNode(node, frame_id);
  }

  // Dispatches a DOM call from Java. target == 0 fetches the main frame's
  // document; non-zero targets resolve their owning frame from the handle table.
  void Call(CefRefPtr<CefBrowser> browser,
            int64_t target,
            uint16_t op,
            const std::vector<DomValue>& args,
            uint32_t request_id);

  // Releases a batch of handles from Java, grouped into one IPC message per frame.
  void Release(CefRefPtr<CefBrowser> browser,
               const std::vector<int64_t>& handles,
               uint32_t request_id);

  // Handles renderer process messages; returns true if recognized.
  bool OnProcessMessage(CefRefPtr<CefFrame> frame, CefRefPtr<CefProcessMessage> message);

  // Invoked when a frame detaches from its renderer (destroyed, swapped on
  // cross-process navigation, or moved into BFCache). Invalidates all its handles.
  void OnFrameGone(const std::string& frame_id);

 private:
  void OnCallResult(CefRefPtr<CefFrame> frame, CefRefPtr<CefListValue> args);
  void OnContextGone(CefRefPtr<CefListValue> args);
  void OnDomEvent(CefRefPtr<CefFrame> frame, CefRefPtr<CefListValue> args);

  // Records every returned node handle so future calls can locate its frame and
  // context release can purge all handles belonging to that context.
  void RecordNodes(const DomValue& value, const std::string& frame_id);
  void RecordNode(const DomNodeRef& node, const std::string& frame_id);

  struct HandleLocation {
    std::string frame_id;
    int64_t context_id = 0;
  };

  ControlChannel* const channel_;
  int64_t next_call_id_ = 1;
  // Renderer call ID -> pending Java request ID.
  std::map<int64_t, uint32_t> pending_calls_;
  // Node handle ID -> owning frame and V8 context.
  std::map<int64_t, HandleLocation> handles_;
};

}  // namespace vlx

#endif  // VLXHOST_DOM_SERVICE_H_
