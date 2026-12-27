#include "engine_spec.h"

#include <algorithm>
#include <cstdio>
#include <cstdlib>

#include "feature_switches.h"
#include "include/cef_preference.h"

namespace vlx {
namespace {

// Same percent-unescaping as browser_settings_spec.cc: %25 -> '%', %3B -> ';'.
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

}  // namespace

bool EngineSpec::Parse(const std::string& text, EngineSpec* out, std::string* error) {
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
      *error = "Missing '=' in engine option: " + pair;
      return false;
    }
    const std::string key = pair.substr(0, equals);
    const std::string value = Unescape(pair.substr(equals + 1));

    if (key == "user-agent") {
      out->user_agent = value;
    } else if (key == "locale") {
      out->locale = value;
    } else if (key == "accept-languages") {
      out->accept_languages = value;
    } else if (key == "incognito") {
      out->incognito = value == "1";
    } else if (key == "disk-cache-size") {
      char* end = nullptr;
      const long long parsed = strtoll(value.c_str(), &end, 10);
      if (end == value.c_str() || *end != '\0' || parsed < 0) {
        *error = "Disk cache size is not a valid non-negative integer: " + value;
        return false;
      }
      out->disk_cache_size = parsed;
    } else if (key == "no-web-security") {
      out->disable_web_security = value == "1";
    } else if (key == "file-access-from-files") {
      out->allow_file_access_from_files = value == "1";
    } else if (key == "no-gpu") {
      out->disable_gpu = value == "1";
    } else if (key == "autoplay") {
      out->enable_autoplay = value == "1";
    } else if (key == "insecure-origins") {
      out->insecure_origins_as_secure = value;
    } else if (key == "switch") {
      out->extra_switches.push_back(value);
    } else if (key == "hang-timeout") {
      out->hang_timeout_ms = strtoll(value.c_str(), nullptr, 10);
    } else if (key == "password-store") {
      out->password_store = value;
    } else if (key == "no-media-routing") {
      if (value != "0" && value != "1") {
        *error = "Media routing disable flag must be 0 or 1";
        return false;
      }
      out->no_media_routing = value == "1";
    } else if (key == "no-sandbox") {
      out->no_sandbox = value == "1";
    } else if (key == "no-dns-over-https") {
      out->no_dns_over_https = value == "1";
    } else if (key == "no-dns-quick-check") {
      out->no_dns_quick_check = value == "1";
    } else if (key == "time-zone") {
      out->time_zone = value;
    } else {
      *error = "Unknown engine option: " + key;
      return false;
    }
  }
  return true;
}

void EngineSpec::ApplyTo(CefSettings& settings, const std::string& cache_path) const {
  if (!user_agent.empty()) {
    CefString(&settings.user_agent) = user_agent;
  }
  if (!locale.empty()) {
    CefString(&settings.locale) = locale;
#if defined(__linux__)
    // On Linux, Chromium ignores CefSettings.locale and derives the UI language
    // from LANGUAGE / LC_ALL / LC_MESSAGES / LANG environment variables (per CEF
    // docs). Set LANGUAGE before CefInitialize so child processes inherit it.
    std::string language = locale;
    std::replace(language.begin(), language.end(), '-', '_');
    setenv("LANGUAGE", language.c_str(), 1);
#endif
  }
  if (!accept_languages.empty()) {
    CefString(&settings.accept_language_list) = accept_languages;
  }
  // Always point root_cache_path to the instance runtime directory. Leaving it
  // empty makes CEF fall back to a shared OS user-data directory (e.g.,
  // ~/Library/Application Support/CEF/User Data on macOS), leaking cookies across
  // incognito instances. Incognito uses an in-memory CefRequestContext with an
  // empty cache_path (see host_app.h).
  CefString(&settings.root_cache_path) = cache_path;
  // root_cache_path only configures the installation-level data directory;
  // persistent profiles must also set cache_path or CEF defaults to an in-memory profile.
  if (!incognito) {
    CefString(&settings.cache_path) = cache_path;
  }
  if (no_sandbox) {
    settings.no_sandbox = true;
  }
}

void EngineSpec::ApplyTimeZone(CefRefPtr<CefBrowserHost> host) const {
#if defined(_WIN32)
  if (time_zone.empty()) {
    return;
  }
  // Invoked right after browser creation before the first navigation commits;
  // the DevTools session propagates the override to subsequent renderers so even
  // the initial page's scripts observe it. Unrecognized time zone IDs leave the
  // system time zone intact.
  CefRefPtr<CefDictionaryValue> params = CefDictionaryValue::Create();
  params->SetString("timezoneId", time_zone);
  host->ExecuteDevToolsMethod(0, "Emulation.setTimezoneOverride", params);
#else
  (void)host;
#endif
}

// Preference names verified against chrome/common/pref_names.h:
// dns_over_https.mode (Local State scope) and proxy.quick_check_enabled (Profile
// scope). Check the request context first, then fall back to the global manager.
void EngineSpec::ApplyPreferences(CefRefPtr<CefRequestContext> context) const {
  struct Item {
    const char* name;
    bool wanted;
    bool is_string;
    const char* text;
    bool flag;
  };
  const Item items[] = {
      {"dns_over_https.mode", no_dns_over_https, true, "off", false},
      {"proxy.quick_check_enabled", no_dns_quick_check, false, "", false},
  };
  for (const Item& item : items) {
    if (!item.wanted) {
      continue;
    }
    CefRefPtr<CefPreferenceManager> prefs;
    if (context && context->HasPreference(item.name)) {
      prefs = context;
    } else {
      CefRefPtr<CefPreferenceManager> global = CefPreferenceManager::GetGlobalPreferenceManager();
      if (global && global->HasPreference(item.name)) {
        prefs = global;
      }
    }
    if (!prefs || !prefs->CanSetPreference(item.name)) {
      fprintf(stderr, "[vlxhost] Preference %s cannot be set on this Chromium version\n", item.name);
      continue;
    }
    CefRefPtr<CefValue> value = CefValue::Create();
    if (item.is_string) {
      value->SetString(item.text);
    } else {
      value->SetBool(item.flag);
    }
    CefString error;
    if (!prefs->SetPreference(item.name, value, error)) {
      fprintf(stderr, "[vlxhost] Failed to set preference %s: %s\n", item.name, error.ToString().c_str());
    }
  }
}

void EngineSpec::ApplySwitches(CefRefPtr<CefCommandLine> command_line) const {
  if (disk_cache_size > 0) {
    command_line->AppendSwitchWithValue("disk-cache-size", std::to_string(disk_cache_size));
  }
  if (disable_web_security) {
    command_line->AppendSwitch("disable-web-security");
  }
  if (allow_file_access_from_files) {
    command_line->AppendSwitch("allow-file-access-from-files");
  }
  if (disable_gpu) {
    command_line->AppendSwitch("disable-gpu");
  }
  if (enable_autoplay) {
    command_line->AppendSwitchWithValue("autoplay-policy", "no-user-gesture-required");
  }
  if (!insecure_origins_as_secure.empty()) {
    command_line->AppendSwitchWithValue("unsafely-treat-insecure-origin-as-secure",
                                        insecure_origins_as_secure);
  }
  if (!password_store.empty()) {
    command_line->AppendSwitchWithValue("password-store", password_store);
  }
  if (no_media_routing) {
    AddFeatureToSwitch(command_line, "disable-features", "MediaRouter");
  }
  for (const std::string& item : extra_switches) {
    const size_t equals = item.find('=');
    if (equals == std::string::npos) {
      command_line->AppendSwitch(item);
    } else {
      const std::string name = item.substr(0, equals);
      if (name == "enable-features" || name == "disable-features") {
        AddFeatureToSwitch(command_line, name, item.substr(equals + 1));
      } else {
        command_line->AppendSwitchWithValue(name, item.substr(equals + 1));
      }
    }
  }
}

}  // namespace vlx
