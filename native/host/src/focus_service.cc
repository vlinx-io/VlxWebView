#include "focus_service.h"

#include "platform.h"
#include "protocol.h"

namespace vlx {

bool FocusService::OnSetFocus(CefRefPtr<CefBrowser> browser, FocusSource source) {
  channel_->SendEvent(msg::kFocusChanged,
                      BodyWriter().I32(int32_t(FocusChange::kRequested)).U8(0).Take());
  return false;
}

void FocusService::OnGotFocus(CefRefPtr<CefBrowser> browser) {
  focused_ = true;
#if defined(__linux__)
  // Windowed mode on Linux: when clicking inside the web page, Chromium marks itself
  // focused internally, but X11 input focus does not follow automatically (the window
  // manager only assigns focus to top-level windows, and GTK on the Java side is unaware
  // of clicks inside a foreign child window), leaving keyboard input routed to the Java
  // window. Explicitly transfer X11 input focus via CEF unless focus is already inside,
  // avoiding redundant focus bounce loops.
  if (windowed_ && !InputFocusInside(reinterpret_cast<void*>(uintptr_t(browser->GetHost()->GetWindowHandle())))) {
    browser->GetHost()->SetFocus(true);
  }
#endif
  channel_->SendEvent(msg::kFocusChanged,
                      BodyWriter().I32(int32_t(FocusChange::kGained)).U8(0).Take());
}

// `next` is true for forward traversal (Tab) and false for backward traversal (Shift+Tab).
void FocusService::OnTakeFocus(CefRefPtr<CefBrowser> browser, bool next) {
  channel_->SendEvent(
      msg::kFocusChanged,
      BodyWriter().I32(int32_t(FocusChange::kLost)).U8(next ? 1 : 0).Take());
}

void FocusService::OnBlurred() {
  if (!focused_) return;
  focused_ = false;
  channel_->SendEvent(msg::kFocusChanged,
                      BodyWriter().I32(int32_t(FocusChange::kBlurred)).U8(0).Take());
}

}  // namespace vlx
