// Focus reporting: notifies Java when the engine requests focus, gains focus,
// or wants to hand focus back to the host application on Tab traversal.
//
// In off-screen rendering mode, focus is controlled by the embedder (Browser.setFocus),
// and the engine simply reports focus state transitions. These correspond to
// FocusRequested, FocusGained, and FocusLost.

#ifndef VLXHOST_FOCUS_SERVICE_H_
#define VLXHOST_FOCUS_SERVICE_H_

#include "include/cef_focus_handler.h"

#include "control_channel.h"

namespace vlx {

// Focus event types matching BrowserEvent on the Java side.
enum class FocusChange {
  // Engine requested focus (e.g., script called focus() or a click landed on an element).
  kRequested = 0,
  // Engine gained focus.
  kGained = 1,
  // Tab traversal reached the start or end of the page; engine wants to yield focus outward.
  kLost = 2,
  // Focus was removed while focused (embedder called SetFocus(false)).
  kBlurred = 3,
};

class FocusService : public CefFocusHandler {
 public:
  explicit FocusService(ControlChannel* channel) : channel_(channel) {}

  // CefFocusHandler
  //
  // All three callbacks report events without blocking: OnSetFocus returns false
  // ("do not cancel") so focus proceeds normally. Deciding whether to grant focus
  // is up to the embedder via Browser.setFocus.
  bool OnSetFocus(CefRefPtr<CefBrowser> browser, FocusSource source) override;
  void OnGotFocus(CefRefPtr<CefBrowser> browser) override;
  void OnTakeFocus(CefRefPtr<CefBrowser> browser, bool next) override;

  // Called on the UI thread by the host after SetFocus(false) removes focus.
  // CEF has no built-in "lost focus" callback; this only emits an event if focus
  // was previously gained, avoiding duplicate blur events when already unfocused.
  void OnBlurred();

  // Windowed mode (--vlx-windowed), configured by BrowserClient before browser creation.
  void SetWindowed(bool windowed) { windowed_ = windowed; }

 private:
  ControlChannel* const channel_;
  bool windowed_ = false;
  // True after focus was gained and not yet blurred. Accessed on the UI thread only.
  bool focused_ = false;
  IMPLEMENT_REFCOUNTING(FocusService);
};

}  // namespace vlx

#endif  // VLXHOST_FOCUS_SERVICE_H_
