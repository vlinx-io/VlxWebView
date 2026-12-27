// Direct DevTools Protocol passthrough: Java supplies the method name and JSON
// parameters, which are dispatched via CefBrowserHost::ExecuteDevToolsMethod.
// Results arrive through CefDevToolsMessageObserver and are matched back to the
// originating request ID.
//
// Neither a remote debugging port nor a DevTools window is required; the
// in-process DevTools agent attaches on demand.

#ifndef VLXHOST_DEVTOOLS_SERVICE_H_
#define VLXHOST_DEVTOOLS_SERVICE_H_

#include <cstdint>
#include <map>
#include <string>

#include "include/cef_browser.h"
#include "include/cef_devtools_message_observer.h"
#include "include/cef_registration.h"

#include "control_channel.h"

namespace vlx {

class DevToolsService : public CefDevToolsMessageObserver {
 public:
  explicit DevToolsService(ControlChannel* channel) : channel_(channel) {}

  // Must be called on the UI thread. Replies with ERROR immediately if parameter
  // parsing fails or the engine rejects the call.
  void Call(CefRefPtr<CefBrowser> browser,
            const std::string& method,
            const std::string& params_json,
            uint32_t request_id);

  void OnDevToolsMethodResult(CefRefPtr<CefBrowser> browser,
                              int message_id,
                              bool success,
                              const void* result,
                              size_t result_size) override;

 private:
  ControlChannel* const channel_;
  CefRefPtr<CefRegistration> registration_;
  int next_message_id_ = 1;
  std::map<int, uint32_t> pending_;

  IMPLEMENT_REFCOUNTING(DevToolsService);
};

}  // namespace vlx

#endif  // VLXHOST_DEVTOOLS_SERVICE_H_
