// Host-side entry points for the three patched engine services: spell check,
// autofill (addresses / credit cards / passwords), and Chrome extensions.
//
// These three services rely on custom interfaces added in the patched CEF build
// (cef_spell_checker.h and three related headers) that are absent from official
// prebuilt binaries. CMake defines VLX_CEF_PATCHED only when those headers are
// detected; otherwise every request replies with
// "The current engine does not support this capability", leaving the protocol
// and Java side unaffected.
//
// All three attach to the request context (i.e. browser profile) rather than an
// individual browser, so they live together and are forwarded directly by
// BrowserClient upon receiving the corresponding messages. All methods must run
// on the CEF UI thread -- the underlying CEF interfaces enforce thread affinity
// and return empty results otherwise.
//
// Results use three generic wire shapes:
//   kBoolResult    -- a single boolean
//   kStringsResult -- a list of strings
//   kRecordsResult -- a list of key-value maps whose values are encoded as strings
// Adding fields therefore requires no protocol changes; Java reads them by key.

#ifndef VLXHOST_PROFILE_SERVICES_H_
#define VLXHOST_PROFILE_SERVICES_H_

#include <cstddef>
#include <cstdint>
#include <string>
#include <utility>
#include <vector>

#include "include/cef_browser.h"
#if defined(VLX_CEF_PATCHED)
#include "include/cef_autofill_suggestions.h"
#endif

#include "control_channel.h"
#include "protocol.h"

namespace vlx {

// Spell check service. Sub-operation codes map 1:1 to Java's SpellCheckOp.
class SpellCheckService {
 public:
  explicit SpellCheckService(ControlChannel* channel) : channel_(channel) {}

  void Handle(CefRefPtr<CefBrowser> browser, const Message& message);

 private:
  ControlChannel* channel_;
};

class AutofillSuggestionsService;

// Autofill trio: addresses, credit cards, and passwords. The suggestions toggle
// also goes through here (op 15), so it holds a pointer to that service.
class AutofillService {
 public:
  AutofillService(ControlChannel* channel,
                  CefRefPtr<AutofillSuggestionsService> suggestions)
      : channel_(channel), suggestions_(std::move(suggestions)) {}

  void Handle(CefRefPtr<CefBrowser> browser,
              const Message& message,
              const ControlChannel::ReplyOwner& owner);

 private:
  // When reading addresses or credit cards before database loading completes:
  // retry the same request after a short delay, up to kDataLoadWaitMs.
  // Static because the service object may be destroyed with the browser before
  // the delayed task fires; check owner.IsActive() before touching `self`.
  static void HandleWhenLoaded(AutofillService* self, CefRefPtr<CefBrowser> browser, Message message,
                               ControlChannel::ReplyOwner owner, int64_t waited_ms);

 public:

  // A profile service channel has no browser and uses the profile's request context
  // (see BrowserClient::AttachRequestContext).
  void SetServiceContext(CefRefPtr<CefRequestContext> context) { service_context_ = context; }

 private:
  // Use the browser's request context when a browser exists; otherwise use the profile service context.
  CefRefPtr<CefRequestContext> ContextFor(CefRefPtr<CefBrowser> browser) const;

  ControlChannel* channel_;
  CefRefPtr<CefRequestContext> service_context_;
  CefRefPtr<AutofillSuggestionsService> suggestions_;
};

#if defined(VLX_CEF_PATCHED)

// Autofill suggestion popup list.
//
// Chromium renders this list in a native widget anchored to the browser window.
// Off-screen rendering has no such window, so computed suggestions would never
// be shown. The patch surfaces them here so the Java side can render them.
//
// Disabled by default: when Java has not enabled interception, OnShowSuggestions
// returns false and preserves the default behavior.
class AutofillSuggestionsService : public CefAutofillSuggestionsHandler {
 public:
  explicit AutofillSuggestionsService(ControlChannel* channel)
      : channel_(channel) {}

  // Whether the Java side intercepts the suggestion popup list.
  void SetEnabled(bool enabled);

  // Index chosen by Java; a negative value cancels the popup.
  void Pick(int index, uint32_t request_id);

  // Cancel the active popup list for the given browser on the UI thread.
  // Other browsers' lists are unaffected.
  void ResetForBrowser(int browser_id);

  // CefAutofillSuggestionsHandler
  bool OnShowSuggestions(
      CefRefPtr<CefBrowser> browser,
      CefRefPtr<CefListValue> suggestions,
      int x,
      int y,
      int width,
      int height,
      CefRefPtr<CefAutofillSuggestionsCallback> callback) override;
  void OnHideSuggestions(CefRefPtr<CefBrowser> browser) override;

 private:
  // Clear state before invoking the engine callback so a synchronous hide
  // notification does not operate on an already-invalidated list.
  CefRefPtr<CefAutofillSuggestionsCallback> TakePending();

  ControlChannel* channel_;
  bool enabled_ = false;
  // Reply handle for the currently open suggestion list. UI thread only.
  CefRefPtr<CefAutofillSuggestionsCallback> pending_;
  int pending_browser_id_ = 0;
  std::size_t pending_count_ = 0;
  // Parallel to the raw suggestion list; accepts only valid boolean flags from the engine.
  std::vector<bool> pending_acceptable_;

  IMPLEMENT_REFCOUNTING(AutofillSuggestionsService);
  DISALLOW_COPY_AND_ASSIGN(AutofillSuggestionsService);
};

#else  // Unpatched engine

// Official CEF binaries lack the autofill suggestions interface. Cancellation is
// idempotent, while selecting an entry explicitly reports capability unavailable.
class AutofillSuggestionsService : public CefBaseRefCounted {
 public:
  explicit AutofillSuggestionsService(ControlChannel* channel) : channel_(channel) {}

  void SetEnabled(bool enabled) { enabled_ = enabled; }
  void Pick(int index, uint32_t request_id);
  void ResetForBrowser(int browser_id);

 private:
  ControlChannel* channel_;
  bool enabled_ = false;

  IMPLEMENT_REFCOUNTING(AutofillSuggestionsService);
  DISALLOW_COPY_AND_ASSIGN(AutofillSuggestionsService);
};

#endif  // defined(VLX_CEF_PATCHED)

// Chrome extensions. Supports install, uninstall, listing, and enable/disable;
// toolbar actions and extension popups are out of scope.
class ExtensionsService {
 public:
  explicit ExtensionsService(ControlChannel* channel) : channel_(channel) {}

  void Handle(CefRefPtr<CefBrowser> browser, const Message& message);

  // A profile service channel has no browser and uses the profile's request context
  // (see BrowserClient::AttachRequestContext).
  void SetServiceContext(CefRefPtr<CefRequestContext> context) { service_context_ = context; }

 private:
  ControlChannel* channel_;
  CefRefPtr<CefRequestContext> service_context_;
};

}  // namespace vlx

#endif  // VLXHOST_PROFILE_SERVICES_H_
