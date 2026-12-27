#include "cast_service.h"

#include "include/cef_command_line.h"

#include "protocol.h"

namespace vlx {
namespace {

// Asynchronous callback for CreateRoute; replies with a single record containing
// result (numeric cef_media_route_create_result_t), error, and routeId.
class RouteCreated : public CefMediaRouteCreateCallback {
 public:
  RouteCreated(ControlChannel* channel, uint32_t request_id)
      : channel_(channel), request_id_(request_id) {}

  void OnMediaRouteCreateFinished(RouteCreateResult result,
                                  const CefString& error,
                                  CefRefPtr<CefMediaRoute> route) override {
    BodyWriter writer;
    writer.I32(1).I32(3);
    writer.Str("result").Str(std::to_string(int(result)));
    writer.Str("error").Str(error.ToString());
    writer.Str("routeId").Str(route ? route->GetId().ToString() : std::string());
    channel_->Send(Message{msg::kRecordsResult, request_id_, writer.Take()});
  }

 private:
  ControlChannel* const channel_;
  const uint32_t request_id_;
  IMPLEMENT_REFCOUNTING(RouteCreated);
};

void WriteSink(BodyWriter& writer, CefRefPtr<CefMediaSink> sink) {
  writer.I32(5);
  writer.Str("id").Str(sink->GetId().ToString());
  writer.Str("name").Str(sink->GetName().ToString());
  writer.Str("icon").Str(std::to_string(int(sink->GetIconType())));
  writer.Str("cast").Str(sink->IsCastSink() ? "1" : "0");
  writer.Str("dial").Str(sink->IsDialSink() ? "1" : "0");
}

void WriteRoute(BodyWriter& writer, CefRefPtr<CefMediaRoute> route) {
  CefRefPtr<CefMediaSink> sink = route->GetSink();
  CefRefPtr<CefMediaSource> source = route->GetSource();
  writer.I32(3);
  writer.Str("id").Str(route->GetId().ToString());
  writer.Str("sinkId").Str(sink ? sink->GetId().ToString() : std::string());
  writer.Str("sourceId").Str(source ? source->GetId().ToString() : std::string());
}

}  // namespace

bool CastService::EnsureStarted() {
  if (router_) {
    return true;
  }
  // When MediaRouter is disabled (disabled by default in EngineOptions via --disable-features=MediaRouter),
  // CEF still returns a router object, but calling AddObserver triggers a fatal assertion (exit code 133).
  // Detect the disabled feature flag up front and report media routing as unavailable.
  CefRefPtr<CefCommandLine> command_line = CefCommandLine::GetGlobalCommandLine();
  if (command_line && command_line->GetSwitchValue("disable-features").ToString().find("MediaRouter") !=
                          std::string::npos) {
    return false;
  }
  router_ = context_ ? context_->GetMediaRouter(nullptr) : CefMediaRouter::GetGlobalMediaRouter(nullptr);
  if (!router_) {
    return false;
  }
  registration_ = router_->AddObserver(this);
  router_->NotifyCurrentSinks();
  router_->NotifyCurrentRoutes();
  return true;
}

CefRefPtr<CefMediaSink> CastService::FindSink(const std::string& id) const {
  for (const CefRefPtr<CefMediaSink>& sink : sinks_) {
    if (sink->GetId().ToString() == id) {
      return sink;
    }
  }
  return nullptr;
}

CefRefPtr<CefMediaRoute> CastService::FindRoute(const std::string& id) const {
  for (const CefRefPtr<CefMediaRoute>& route : routes_) {
    if (route->GetId().ToString() == id) {
      return route;
    }
  }
  return nullptr;
}

void CastService::SendSinks(uint32_t request_id, bool as_event) {
  BodyWriter writer;
  writer.I32(int32_t(sinks_.size()));
  for (const CefRefPtr<CefMediaSink>& sink : sinks_) {
    WriteSink(writer, sink);
  }
  if (as_event) {
    channel_->SendEvent(msg::kCastSinks, writer.Take());
  } else {
    channel_->Send(Message{msg::kRecordsResult, request_id, writer.Take()});
  }
}

void CastService::SendRoutes(uint32_t request_id, bool as_event) {
  BodyWriter writer;
  writer.I32(int32_t(routes_.size()));
  for (const CefRefPtr<CefMediaRoute>& route : routes_) {
    WriteRoute(writer, route);
  }
  if (as_event) {
    channel_->SendEvent(msg::kCastRoutes, writer.Take());
  } else {
    channel_->Send(Message{msg::kRecordsResult, request_id, writer.Take()});
  }
}

void CastService::Handle(int op, const std::string& a, const std::string& b, uint32_t request_id) {
  if (!EnsureStarted()) {
    channel_->SendError(request_id, "Media routing is unavailable (disabled in EngineOptions or engine not initialized)");
    return;
  }
  switch (op) {
    case 0:
      router_->NotifyCurrentSinks();
      router_->NotifyCurrentRoutes();
      channel_->SendOk(request_id);
      return;
    case 1:
      SendSinks(request_id, false);
      return;
    case 2: {
      CefRefPtr<CefMediaSink> sink = FindSink(a);
      if (!sink) {
        channel_->SendError(request_id, "Media sink not found: " + a);
        return;
      }
      CefRefPtr<CefMediaSource> source = router_->GetSource(b);
      if (!source) {
        channel_->SendError(request_id, "Unsupported media source URL (only Cast/DIAL app URLs like cast:<appId> are supported; regular web URLs are rejected): " + b);
        return;
      }
      router_->CreateRoute(source, sink, new RouteCreated(channel_, request_id));
      return;
    }
    case 3: {
      CefRefPtr<CefMediaRoute> route = FindRoute(a);
      if (route) {
        route->Terminate();
      }
      channel_->SendOk(request_id);
      return;
    }
    case 4:
      SendRoutes(request_id, false);
      return;
    case 5: {
      CefRefPtr<CefMediaSink> sink = FindSink(a);
      CefRefPtr<CefMediaSource> source = router_->GetSource(b);
      const bool ok = sink && source && sink->IsCompatibleWith(source);
      channel_->Send(Message{msg::kBoolResult, request_id, BodyWriter().U8(ok ? 1 : 0).Take()});
      return;
    }
    default:
      channel_->SendError(request_id, "Unrecognized cast operation: " + std::to_string(op));
  }
}

void CastService::OnSinks(const std::vector<CefRefPtr<CefMediaSink>>& sinks) {
  sinks_ = sinks;
  SendSinks(0, true);
}

void CastService::OnRoutes(const std::vector<CefRefPtr<CefMediaRoute>>& routes) {
  routes_ = routes;
  SendRoutes(0, true);
}

void CastService::OnRouteStateChanged(CefRefPtr<CefMediaRoute> route, ConnectionState state) {
  channel_->SendEvent(msg::kCastRouteState,
                      BodyWriter().Str(route ? route->GetId().ToString() : std::string())
                          .I32(int32_t(state)).Take());
}

}  // namespace vlx
