#include "host_options.h"

#include <cstdlib>
#include <cstring>
#include <string>

namespace vlx {
namespace {

// Matches an argv entry of the form --vlx-width=1280 and writes the part after '=' into `value`.
bool MatchOption(const char* arg, const char* name, std::string* value) {
  std::string prefix = std::string("--") + name + "=";
  if (strncmp(arg, prefix.c_str(), prefix.size()) != 0) {
    return false;
  }
  *value = arg + prefix.size();
  return true;
}

bool ParsePositiveInt(const std::string& text, int* out) {
  char* end = nullptr;
  long value = strtol(text.c_str(), &end, 10);
  if (end == text.c_str() || *end != '\0' || value <= 0 || value > 100000) {
    return false;
  }
  *out = int(value);
  return true;
}

// Splits a comma-separated list of custom scheme names. Only lowercase ASCII letters, digits,
// and hyphens are accepted -- CEF silently ignores invalid scheme names, so reject them early.
bool SplitSchemes(const std::string& text, std::vector<std::string>* out, std::string* error) {
  size_t start = 0;
  while (start <= text.size()) {
    size_t comma = text.find(',', start);
    std::string name =
        text.substr(start, comma == std::string::npos ? std::string::npos : comma - start);
    if (name.empty()) {
      *error = "Custom scheme name must not be empty: " + text;
      return false;
    }
    for (char c : name) {
      if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-')) {
        *error = "Custom scheme name may only contain lowercase letters, digits, and hyphens: " + name;
        return false;
      }
    }
    out->push_back(name);
    if (comma == std::string::npos) {
      break;
    }
    start = comma + 1;
  }
  return true;
}

}  // namespace

bool HostOptions::Parse(int argc, char* argv[], HostOptions* options, std::string* error) {
  std::string value;
  for (int i = 1; i < argc; i++) {
    const char* arg = argv[i];
    if (MatchOption(arg, "vlx-instance-id", &value)) {
      options->instance_id = value;
    } else if (MatchOption(arg, "vlx-engine-socket", &value)) {
      options->engine_socket = value;
    } else if (MatchOption(arg, "vlx-shm-path", &value)) {
      options->shm_path = value;
    } else if (MatchOption(arg, "vlx-socket-path", &value)) {
      options->socket_path = value;
    } else if (MatchOption(arg, "vlx-cache-path", &value)) {
      options->cache_path = value;
    } else if (MatchOption(arg, "vlx-url", &value)) {
      options->url = value;
    } else if (MatchOption(arg, "vlx-settings", &value)) {
      if (!BrowserSettingsSpec::Parse(value, &options->settings, error)) {
        return false;
      }
    } else if (MatchOption(arg, "vlx-engine", &value)) {
      if (!EngineSpec::Parse(value, &options->engine, error)) {
        return false;
      }
    } else if (MatchOption(arg, "vlx-width", &value)) {
      if (!ParsePositiveInt(value, &options->width)) {
        *error = "Width is not a valid positive integer: " + value;
        return false;
      }
    } else if (MatchOption(arg, "vlx-height", &value)) {
      if (!ParsePositiveInt(value, &options->height)) {
        *error = "Height is not a valid positive integer: " + value;
        return false;
      }
    } else if (MatchOption(arg, "vlx-js-object", &value)) {
      options->js_object_name = value;
    } else if (MatchOption(arg, "vlx-devtools-port", &value)) {
      // 0 is valid (disables remote debugging), so ParsePositiveInt cannot be used here.
      char* end = nullptr;
      long port = strtol(value.c_str(), &end, 10);
      if (end == value.c_str() || *end != '\0' || port < 0 || port > 65535) {
        *error = "Remote debugging port is not between 0 and 65535: " + value;
        return false;
      }
      options->devtools_port = int(port);
    } else if (MatchOption(arg, "vlx-scheme", &value)) {
      // May appear multiple times (one name per flag) or as a comma-separated list in one flag.
      // Child processes rely on the comma-separated form because duplicate switch names on a
      // command line overwrite earlier values (see HostApp::OnBeforeChildProcessLaunch).
      if (!SplitSchemes(value, &options->custom_schemes, error)) {
        return false;
      }
    } else if (strcmp(arg, "--vlx-trace-input") == 0) {
      options->trace_input = true;
    } else if (strcmp(arg, "--vlx-shared-texture") == 0) {
      options->shared_texture = true;
    } else if (strcmp(arg, "--vlx-windowed") == 0) {
      options->windowed = true;
    } else if (MatchOption(arg, "vlx-gpu-dump-dir", &value)) {
      options->gpu_dump_dir = value;
    } else if (MatchOption(arg, "vlx-gpu-handoff-path", &value)) {
      options->gpu_handoff_path = value;
    } else if (MatchOption(arg, "vlx-profile", &value)) {
      if (!ParsePositiveInt(value, &options->profile_id)) {
        *error = "Profile ID is not a valid positive integer: " + value;
        return false;
      }
    } else if (MatchOption(arg, "vlx-frame-rate", &value)) {
      if (!ParsePositiveInt(value, &options->frame_rate) || options->frame_rate > 240) {
        *error = "Frame rate is not between 1 and 240: " + value;
        return false;
      }
    } else if (MatchOption(arg, "vlx-scale-permille", &value)) {
      if (!ParsePositiveInt(value, &options->scale_permille) ||
          options->scale_permille < 500 || options->scale_permille > 8000) {
        *error = "Scale factor (in permille) is not between 500 and 8000: " + value;
        return false;
      }
    }
  }

  // In engine mode no browser is created at startup; frame and control paths are supplied per browser.
  if (options->engine_socket.empty() && options->shm_path.empty()) {
    *error = "Missing --vlx-shm-path";
    return false;
  }
  if (options->engine_socket.empty() && options->socket_path.empty()) {
    *error = "Missing --vlx-socket-path";
    return false;
  }
  if (options->cache_path.empty()) {
    *error = "Missing --vlx-cache-path";
    return false;
  }
  if (options->instance_id.empty()) {
    options->instance_id = "unnamed";
  }
  if (options->js_object_name.empty()) {
    *error = "Injected page global object name must not be empty";
    return false;
  }
  return true;
}

const char* HostOptions::Usage() {
  return "Usage: vlxhost --vlx-shm-path=<shm-file> --vlx-socket-path=<control-socket>\n"
         "               --vlx-cache-path=<cef-cache-dir> [--vlx-instance-id=<id>]\n"
         "               [--vlx-url=<url>] [--vlx-width=1280] [--vlx-height=800]\n"
         "               [--vlx-scale-permille=1000] [--vlx-trace-input]\n"
         "               [--vlx-shared-texture] [--vlx-gpu-dump-dir=<dir>]\n"
         "               [--vlx-gpu-handoff-path=<file>] [--vlx-frame-rate=30]\n"
         "               [--vlx-scheme=<name>]... [--vlx-settings=<k=v;k=v>]\n"
         "               [--vlx-engine=<k=v;k=v>]\n"
         "This process is launched by Browser.launch on the Java side and is not normally run manually.\n";
}

}  // namespace vlx
