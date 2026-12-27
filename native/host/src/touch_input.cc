#include "touch_input.h"

namespace vlx {

bool ParseTouchBody(BodyReader& reader, std::vector<CefTouchEvent>* events) {
  const int32_t modifiers = reader.I32();
  const int32_t count = reader.I32();
  if (!reader.ok() || count < 0 || count > 64) {
    return false;
  }
  events->clear();
  events->reserve(size_t(count));
  for (int32_t i = 0; i < count; i++) {
    CefTouchEvent event;
    event.id = reader.I32();
    event.x = float(reader.I32());
    event.y = float(reader.I32());
    event.radius_x = float(reader.F64());
    event.radius_y = float(reader.F64());
    event.rotation_angle = float(reader.F64());
    event.pressure = float(reader.F64());
    const uint8_t type = reader.U8();
    if (!reader.ok() || type > CEF_TET_CANCELLED) {
      return false;
    }
    event.type = cef_touch_event_type_t(type);
    event.modifiers = uint32_t(modifiers);
    event.pointer_type = CEF_POINTER_TYPE_TOUCH;
    events->push_back(event);
  }
  return true;
}

void RunTouch(ControlChannel* channel,
              CefRefPtr<CefBrowser> browser,
              const std::vector<CefTouchEvent>& events,
              uint32_t request_id) {
  if (!browser) {
    channel->SendError(request_id, "Browser is not created yet");
    return;
  }
  CefRefPtr<CefBrowserHost> host = browser->GetHost();
  for (const CefTouchEvent& event : events) {
    host->SendTouchEvent(event);
  }
  channel->SendOk(request_id);
}

}  // namespace vlx
