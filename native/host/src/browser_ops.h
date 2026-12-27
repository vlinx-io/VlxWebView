// Miscellaneous browser-level operations: version info, URL download, close with beforeunload,
// clearing cached HTTP auth credentials, navigation history, preferences, frames, DevTools,
// visibility, and favicon retrieval.
//
// Most operations map a single protocol message directly onto an existing CefBrowserHost
// or CefRequestContext method. Favicon retrieval is asynchronous because the icon image
// must be downloaded before replying.

#ifndef VLXHOST_BROWSER_OPS_H_
#define VLXHOST_BROWSER_OPS_H_

#include <cstdint>
#include <string>

#include "include/cef_browser.h"
#include "include/cef_request_context.h"

#include "control_channel.h"

namespace vlx {

// Sub-operation codes corresponding 1-to-1 with BrowserOp on the Java side.
enum class BrowserOp {
  // CEF and Chromium version strings; replies with RECORDS_RESULT (1 record, 2 keys).
  kVersion = 0,
  // Starts downloading a URL (equivalent to clicking a download link); replies with OK.
  kDownloadUrl = 1,
  // Closes the browser after running beforeunload handlers; replies with OK.
  kCloseWithBeforeUnload = 2,
  // Clears Chromium's cached HTTP authentication credentials; replies with OK.
  kClearHttpAuth = 3,
  // Navigation history entries; replies with RECORDS_RESULT (one record per entry).
  kNavigationEntries = 4,
  // Current page favicon; replies with BITMAP_RESULT (or a 0x0 empty bitmap if unavailable).
  kFavicon = 5,
  // Reads a Chromium preference as a string (`argument` is preference name); replies with STRINGS_RESULT (1 or 0 items).
  kPrefGet = 6,
  // Writes a Chromium preference (`argument` is "<name>\n<value>"); replies with OK.
  kPrefSet = 7,
  // Currently focused frame; replies with RECORDS_RESULT (0 or 1 record with keys id, name, url, main).
  kFocusedFrame = 8,
  // All frames with the main frame first; replies with RECORDS_RESULT.
  kAllFrames = 9,
  // Opens `argument` externally via the OS default handler (e.g., mailto:); replies with OK.
  kOpenExternal = 10,
  // Opens a native DevTools window (`argument` is optional "x,y,w,h"); replies with OK.
  kShowDevTools = 11,
  // Closes the native DevTools window; replies with OK.
  kCloseDevTools = 12,
  // Queries whether a DevTools window is currently open; replies with BOOL_RESULT.
  kHasDevTools = 13,
  // Asks the main frame's renderer process to probe its sandbox status and attempt to read
  // the local file path in `argument`. Replies asynchronously with RECORDS_RESULT (1 record
  // with keys pid, sandboxed ["1"/"0"/""], readable ["1"/"0"], detail); see sandbox_probe.h.
  kSandboxProbe = 14,
  // Notifies the engine whether the view is hidden ("1") or visible ("0"); replies with OK.
  // When hidden, rendering pauses and document.visibilityState becomes "hidden".
  kSetHidden = 15,
  // Localized form-resubmission confirmation texts (title, message, repost, cancel) in the
  // engine's UI locale; replies with RECORDS_RESULT (1 record). Does not require a browser instance.
  kRepostTexts = 16,
};

// Executes a browser-level or preference operation on the UI thread.
// `favicon_url` is the latest URL from OnFaviconURLChange (used only by kFavicon).
// Preference operations (kPrefGet / kPrefSet) run against the supplied request context
// (either the browser's context or a standalone Profile's context).
void RunPreferenceOp(ControlChannel* channel,
                     CefRefPtr<CefRequestContext> context,
                     BrowserOp op,
                     const std::string& argument,
                     uint32_t request_id);

void RunBrowserOp(ControlChannel* channel,
                  CefRefPtr<CefBrowser> browser,
                  BrowserOp op,
                  const std::string& argument,
                  const std::string& favicon_url,
                  uint32_t request_id);

}  // namespace vlx

#endif  // VLXHOST_BROWSER_OPS_H_
