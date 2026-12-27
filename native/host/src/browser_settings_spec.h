// Creation-time settings for a browser instance: JavaScript toggle, image loading,
// background color, font families, and startup switches.
//
// **These settings take effect only at browser creation time and cannot be mutated at runtime.**
// CEF passes them once via CefBrowserSettings in CefBrowserHost::CreateBrowser and exposes no
// runtime mutators (SetCefPrefs in cef/libcef/browser/prefs/renderer_prefs.cc runs only during
// instance creation). Accordingly, the Java API attaches them to BrowserOptions rather than
// exposing runtime setters.
//
// Passed via the --vlx-settings=k=v;k=v command-line switch; see Parse for encoding details.

#ifndef VLXHOST_BROWSER_SETTINGS_SPEC_H_
#define VLXHOST_BROWSER_SETTINGS_SPEC_H_

#include <cstdint>
#include <string>

#include "include/cef_command_line.h"
#include "include/internal/cef_types_wrappers.h"

namespace vlx {

// Tri-state toggle: when unset, preserves the engine's built-in default rather than forcing our own.
enum class Tristate {
  kUnset = -1,
  kOff = 0,
  kOn = 1,
};

struct BrowserSettingsSpec {
  // Fields mapped directly onto CefBrowserSettings.
  Tristate javascript = Tristate::kUnset;
  Tristate images = Tristate::kUnset;
  Tristate local_storage = Tristate::kUnset;
  Tristate close_windows = Tristate::kUnset;
  Tristate clipboard = Tristate::kUnset;
  Tristate remote_fonts = Tristate::kUnset;
  Tristate webgl = Tristate::kUnset;
  Tristate text_area_resize = Tristate::kUnset;
  Tristate tab_to_links = Tristate::kUnset;
  std::string standard_font;
  std::string serif_font;
  std::string sans_serif_font;
  std::string fixed_font;
  std::string cursive_font;
  std::string fantasy_font;
  // Background color as 0xAARRGGBB, or -1 when unset (leaving the caller's default intact).
  int64_t background_color = -1;

  // Note: CefBrowserSettings also declares default_encoding and four font-size fields,
  // which are **intentionally omitted** here because they have no effect in current Chromium/CEF
  // builds (setting font size to 30 still renders at 16px, and setting default_encoding to KOI8-R
  // on a charset-less page still decodes as windows-1252), whereas JavaScript, images, and font
  // families in the same struct work as expected.

  // Settings applied via Chromium command-line switches in OnBeforeCommandLineProcessing
  // (no corresponding fields exist in CefBrowserSettings), so they also apply at startup only.
  bool hide_scrollbars = false;
  bool allow_running_insecure_content = false;
  bool disable_overscroll_history_navigation = false;

  // Parses semicolon-delimited k=v;k=v entries where '%' and ';' in values are escaped
  // as %25 and %3B. Unknown keys fail fast rather than being silently ignored.
  static bool Parse(const std::string& text, BrowserSettingsSpec* out, std::string* error);

  void ApplyTo(CefBrowserSettings& settings) const;
  void ApplySwitches(CefRefPtr<CefCommandLine> command_line) const;
};

}  // namespace vlx

#endif  // VLXHOST_BROWSER_SETTINGS_SPEC_H_
