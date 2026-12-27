// Touch input injection: translates a batch of touch points from Java into
// CefBrowserHost::SendTouchEvent calls.
//
// CEF accepts only one touch-point state transition per call, so a single TOUCH
// message invokes SendTouchEvent once per touch point in the payload. The engine
// tracks active touch points by ID internally, so Java only needs to send the
// points whose state changed.

#ifndef VLXHOST_TOUCH_INPUT_H_
#define VLXHOST_TOUCH_INPUT_H_

#include <cstdint>
#include <vector>

#include "include/cef_browser.h"

#include "control_channel.h"
#include "protocol.h"

namespace vlx {

// Parses a TOUCH message payload (see docs/control-protocol.md). Returns false on failure.
bool ParseTouchBody(BodyReader& reader, std::vector<CefTouchEvent>* events);

// Dispatches each touch event to the engine on the UI thread, then replies OK.
void RunTouch(ControlChannel* channel,
              CefRefPtr<CefBrowser> browser,
              const std::vector<CefTouchEvent>& events,
              uint32_t request_id);

}  // namespace vlx

#endif  // VLXHOST_TOUCH_INPUT_H_
