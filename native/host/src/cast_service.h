// Media casting: discovery of receivers (Chromecast and DIAL devices) and creation/termination
// of media routes via CEF's MediaRouter API (CefMediaRouter / CefMediaObserver / CefMediaSink /
// CefMediaRoute in cef_media_router.h).
//
// CEF supports casting Cast/DIAL application sources (`cast:<appId>`) to a receiver sink,
// whereas tab mirroring and desktop mirroring are unsupported in CEF
// (CefMediaRouterManager::CreateRoute passes a null web_contents, and GetSource returns nullptr
// for regular http(s) URLs with "We don't support tab/desktop mirroring" in
// libcef/browser/media_router/media_router_impl.cc).

#ifndef VLXHOST_CAST_SERVICE_H_
#define VLXHOST_CAST_SERVICE_H_

#include <cstdint>
#include <string>
#include <vector>

#include "include/cef_media_router.h"
#include "include/cef_request_context.h"
#include "include/cef_registration.h"

#include "control_channel.h"

namespace vlx {

class CastService : public CefMediaObserver {
 public:
  explicit CastService(ControlChannel* channel) : channel_(channel) {}

  // Operation codes aligned 1-to-1 with constants in io.vlinx.webview.cast.MediaCasting:
  //   0 Refresh sink list (replies OK; sinks follow asynchronously via CAST_SINKS events)
  //   1 List sinks (replies RECORDS_RESULT: id, name, icon, cast, dial)
  //   2 Create route: `a` is sink ID, `b` is source URL `cast:<appId>` (replies RECORDS_RESULT: result, error, routeId)
  //   3 Terminate route: `a` is route ID (replies OK)
  //   4 List routes (replies RECORDS_RESULT: id, sinkId, sourceId)
  //   5 Check sink compatibility with source: `a` is sink ID, `b` is source URL (replies BOOL_RESULT)
  // Called on the UI thread.
  void Handle(int op, const std::string& a, const std::string& b, uint32_t request_id);
  // Sets the browser's request context from which the MediaRouter must be obtained: when a browser
  // uses a dedicated Profile context, calling AddObserver on the global MediaRouter triggers a fatal
  // engine assertion (exit code 133).
  void SetRequestContext(CefRefPtr<CefRequestContext> context) { context_ = context; }

  void OnSinks(const std::vector<CefRefPtr<CefMediaSink>>& sinks) override;
  void OnRoutes(const std::vector<CefRefPtr<CefMediaRoute>>& routes) override;
  void OnRouteStateChanged(CefRefPtr<CefMediaRoute> route, ConnectionState state) override;
  void OnRouteMessageReceived(CefRefPtr<CefMediaRoute> route,
                              const void* message,
                              size_t message_size) override {}

 private:
  bool EnsureStarted();
  CefRefPtr<CefMediaSink> FindSink(const std::string& id) const;
  CefRefPtr<CefMediaRoute> FindRoute(const std::string& id) const;
  void SendSinks(uint32_t request_id, bool as_event);
  void SendRoutes(uint32_t request_id, bool as_event);

  ControlChannel* const channel_;
  CefRefPtr<CefMediaRouter> router_;
  CefRefPtr<CefRequestContext> context_;
  CefRefPtr<CefRegistration> registration_;
  std::vector<CefRefPtr<CefMediaSink>> sinks_;
  std::vector<CefRefPtr<CefMediaRoute>> routes_;

  IMPLEMENT_REFCOUNTING(CastService);
};

}  // namespace vlx

#endif  // VLXHOST_CAST_SERVICE_H_
