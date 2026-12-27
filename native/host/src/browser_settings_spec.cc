#include "browser_settings_spec.h"

#include <cstdlib>

#include "feature_switches.h"

namespace vlx {
namespace {

// Unescapes %25 to '%' and %3B to ';'. Other percent sequences are left untouched since values may legitimately contain '%'.
std::string Unescape(const std::string& text) {
  std::string out;
  out.reserve(text.size());
  for (size_t i = 0; i < text.size(); i++) {
    if (text[i] == '%' && i + 2 < text.size()) {
      const std::string code = text.substr(i + 1, 2);
      if (code == "25") {
        out += '%';
        i += 2;
        continue;
      }
      if (code == "3B" || code == "3b") {
        out += ';';
        i += 2;
        continue;
      }
    }
    out += text[i];
  }
  return out;
}

bool ParseTristate(const std::string& value, Tristate* out, std::string* error) {
  if (value == "0") {
    *out = Tristate::kOff;
    return true;
  }
  if (value == "1") {
    *out = Tristate::kOn;
    return true;
  }
  *error = "Toggle value must be 0 or 1: " + value;
  return false;
}

void ApplyState(Tristate value, cef_state_t* target) {
  if (value == Tristate::kOn) {
    *target = STATE_ENABLED;
  } else if (value == Tristate::kOff) {
    *target = STATE_DISABLED;
  }
}

}  // namespace

bool BrowserSettingsSpec::Parse(const std::string& text,
                                BrowserSettingsSpec* out,
                                std::string* error) {
  size_t start = 0;
  while (start < text.size()) {
    size_t semicolon = text.find(';', start);
    const std::string pair =
        text.substr(start, semicolon == std::string::npos ? std::string::npos : semicolon - start);
    start = semicolon == std::string::npos ? text.size() : semicolon + 1;
    if (pair.empty()) {
      continue;
    }
    const size_t equals = pair.find('=');
    if (equals == std::string::npos) {
      *error = "Missing '=' in setting entry: " + pair;
      return false;
    }
    const std::string key = pair.substr(0, equals);
    const std::string value = Unescape(pair.substr(equals + 1));

    if (key == "js") {
      if (!ParseTristate(value, &out->javascript, error)) return false;
    } else if (key == "images") {
      if (!ParseTristate(value, &out->images, error)) return false;
    } else if (key == "localstorage") {
      if (!ParseTristate(value, &out->local_storage, error)) return false;
    } else if (key == "closewindows") {
      if (!ParseTristate(value, &out->close_windows, error)) return false;
    } else if (key == "clipboard") {
      if (!ParseTristate(value, &out->clipboard, error)) return false;
    } else if (key == "remotefonts") {
      if (!ParseTristate(value, &out->remote_fonts, error)) return false;
    } else if (key == "webgl") {
      if (!ParseTristate(value, &out->webgl, error)) return false;
    } else if (key == "textarearesize") {
      if (!ParseTristate(value, &out->text_area_resize, error)) return false;
    } else if (key == "tabtolinks") {
      if (!ParseTristate(value, &out->tab_to_links, error)) return false;
    } else if (key == "font-standard") {
      out->standard_font = value;
    } else if (key == "font-serif") {
      out->serif_font = value;
    } else if (key == "font-sansserif") {
      out->sans_serif_font = value;
    } else if (key == "font-fixed") {
      out->fixed_font = value;
    } else if (key == "font-cursive") {
      out->cursive_font = value;
    } else if (key == "font-fantasy") {
      out->fantasy_font = value;
    } else if (key == "bgcolor") {
      char* end = nullptr;
      const unsigned long long parsed = strtoull(value.c_str(), &end, 10);
      if (end == value.c_str() || *end != '\0' || parsed > 0xFFFFFFFFull) {
        *error = "Background color is not a valid decimal 0xAARRGGBB value: " + value;
        return false;
      }
      out->background_color = int64_t(parsed);
    } else if (key == "hidescrollbars") {
      out->hide_scrollbars = value == "1";
    } else if (key == "insecurecontent") {
      out->allow_running_insecure_content = value == "1";
    } else if (key == "no-overscroll-nav") {
      out->disable_overscroll_history_navigation = value == "1";
    } else {
      *error = "Unrecognized setting key: " + key;
      return false;
    }
  }
  return true;
}

void BrowserSettingsSpec::ApplyTo(CefBrowserSettings& settings) const {
  ApplyState(javascript, &settings.javascript);
  ApplyState(images, &settings.image_loading);
  ApplyState(local_storage, &settings.local_storage);
  ApplyState(close_windows, &settings.javascript_close_windows);
  ApplyState(clipboard, &settings.javascript_access_clipboard);
  ApplyState(remote_fonts, &settings.remote_fonts);
  ApplyState(webgl, &settings.webgl);
  ApplyState(text_area_resize, &settings.text_area_resize);
  ApplyState(tab_to_links, &settings.tab_to_links);
  if (!standard_font.empty()) {
    CefString(&settings.standard_font_family) = standard_font;
  }
  if (!serif_font.empty()) {
    CefString(&settings.serif_font_family) = serif_font;
  }
  if (!sans_serif_font.empty()) {
    CefString(&settings.sans_serif_font_family) = sans_serif_font;
  }
  if (!fixed_font.empty()) {
    CefString(&settings.fixed_font_family) = fixed_font;
  }
  if (!cursive_font.empty()) {
    CefString(&settings.cursive_font_family) = cursive_font;
  }
  if (!fantasy_font.empty()) {
    CefString(&settings.fantasy_font_family) = fantasy_font;
  }
  if (background_color >= 0) {
    settings.background_color = cef_color_t(background_color);
  }
}

void BrowserSettingsSpec::ApplySwitches(CefRefPtr<CefCommandLine> command_line) const {
  if (hide_scrollbars) {
    command_line->AppendSwitch("hide-scrollbars");
  }
  if (allow_running_insecure_content) {
    command_line->AppendSwitch("allow-running-insecure-content");
  }
  if (disable_overscroll_history_navigation) {
    // OverscrollHistoryNavigation is a Chromium feature flag rather than a plain switch
    // (kOverscrollHistoryNavigation in content/public/common/content_features.cc).
    AddFeatureToSwitch(command_line, "disable-features", "OverscrollHistoryNavigation");
  }
}

}  // namespace vlx
