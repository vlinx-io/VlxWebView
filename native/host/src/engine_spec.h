// Engine-level startup options: User-Agent, UI locale, incognito mode, disk
// cache size limit, and common Chromium command-line switches.
//
// **Startup-only configuration.** Some options map to CefSettings (fixed before
// CefInitialize) while others become Chromium command-line flags (applied during
// OnBeforeCommandLineProcessing), so they are specified upfront at engine/browser
// creation rather than via runtime setters.
//
// Passed on the command line as --vlx-engine=k=v;k=v using the same percent-escaping
// rules as --vlx-settings.

#ifndef VLXHOST_ENGINE_SPEC_H_
#define VLXHOST_ENGINE_SPEC_H_

#include <string>
#include <vector>

#include "include/cef_browser.h"
#include "include/cef_command_line.h"
#include "include/cef_request_context.h"
#include "include/internal/cef_types_wrappers.h"

namespace vlx {

struct EngineSpec {
  // Applied to CefSettings
  std::string user_agent;
  std::string locale;
  std::string accept_languages;
  // Incognito omits the persistent profile cache_path; runtime directory and log boundaries are managed separately.
  bool incognito = false;

  // Applied as Chromium command-line switches
  int64_t disk_cache_size = 0;
  bool disable_web_security = false;
  bool allow_file_access_from_files = false;
  bool disable_gpu = false;
  bool enable_autoplay = false;
  // Comma-separated list of origins treated as secure (HTTPS-equivalent).
  std::string insecure_origins_as_secure;
  // Caller-supplied Chromium switches in `name` or `name=value` form.
  std::vector<std::string> extra_switches;
  // Whether to terminate an unresponsive renderer (timeout value comes from Java; Chromium's hang timer is fixed).
  int64_t hang_timeout_ms = 0;
  std::string password_store;
  // Media routing is disabled by default; Java sends no-media-routing=0 when explicitly enabled.
  bool no_media_routing = true;
  bool no_sandbox = false;
  bool no_dns_over_https = false;
  bool no_dns_quick_check = false;
  // Time zone exposed to web pages as an IANA ID (e.g., Asia/Tokyo). On macOS
  // and Linux Java also sets the TZ environment variable; this field is applied
  // via DevTools on Windows (see ApplyTimeZone).
  std::string time_zone;

  // Applies preference overrides after browser/context creation.
  void ApplyPreferences(CefRefPtr<CefRequestContext> context) const;
  // Applies the time zone override after browser creation. On Windows, ICU
  // queries the OS time zone directly and ignores TZ, so we invoke DevTools
  // Emulation.setTimezoneOverride; no-op on other platforms.
  void ApplyTimeZone(CefRefPtr<CefBrowserHost> host) const;

  static bool Parse(const std::string& text, EngineSpec* out, std::string* error);

  // `cache_path` is the host's resolved runtime directory: always sets
  // root_cache_path, and also sets cache_path for non-incognito profiles.
  void ApplyTo(CefSettings& settings, const std::string& cache_path) const;
  void ApplySwitches(CefRefPtr<CefCommandLine> command_line) const;
};

}  // namespace vlx

#endif  // VLXHOST_ENGINE_SPEC_H_
