#include "capture_sources.h"

#if defined(__APPLE__)
#include <CoreFoundation/CoreFoundation.h>
#include <CoreGraphics/CoreGraphics.h>
#elif defined(_WIN32)
#include <windows.h>
#elif defined(__linux__)
#include <X11/Xatom.h>
#include <X11/Xlib.h>
#include <X11/Xutil.h>
#include <X11/extensions/Xrandr.h>

#include <cstdio>
#include <fstream>
#endif

#include <algorithm>
#include <cstring>

#if defined(_WIN32)
#include "platform.h"
#endif

namespace vlx {
namespace {

#if defined(__APPLE__)

// DesktopMediaID string format parsed by Chromium in content/public/browser/desktop_media_id.cc:
//
//   screen:<source_id>:<aura_window_id>
//   window:<source_id>:<aura_window_id>
//
// `source_id` is consumed by WebRTC's desktop capturer: on macOS, screens use CGDirectDisplayID
// and windows use CGWindowID (see third_party/webrtc/modules/desktop_capture/mac/).
// `aura_window_id` applies only to internal Chromium Aura windows and is always 0 here.
std::string MakeId(const char* prefix, long long source_id) {
  return std::string(prefix) + ":" + std::to_string(source_id) + ":0";
}

std::string CopyString(CFStringRef text) {
  if (text == nullptr) {
    return std::string();
  }
  const CFIndex length = CFStringGetLength(text);
  const CFIndex capacity = CFStringGetMaximumSizeForEncoding(length, kCFStringEncodingUTF8) + 1;
  std::string result(size_t(capacity), '\0');
  if (!CFStringGetCString(text, result.data(), capacity, kCFStringEncodingUTF8)) {
    return std::string();
  }
  result.resize(strlen(result.c_str()));
  return result;
}

int IntValue(CFDictionaryRef dictionary, CFStringRef key) {
  CFNumberRef number = (CFNumberRef) CFDictionaryGetValue(dictionary, key);
  int value = 0;
  if (number != nullptr) {
    CFNumberGetValue(number, kCFNumberIntType, &value);
  }
  return value;
}

void AppendScreens(std::vector<CaptureSource>* sources) {
  CGDirectDisplayID displays[16];
  uint32_t count = 0;
  if (CGGetActiveDisplayList(16, displays, &count) != kCGErrorSuccess) {
    return;
  }
  const CGDirectDisplayID main = CGMainDisplayID();
  for (uint32_t i = 0; i < count; i++) {
    CaptureSource source;
    source.type = 0;
    source.id = MakeId("screen", displays[i]);
    source.name = displays[i] == main ? "Primary Screen" : ("Screen " + std::to_string(i + 1));
    source.width = int(CGDisplayPixelsWide(displays[i]));
    source.height = int(CGDisplayPixelsHigh(displays[i]));
    sources->push_back(std::move(source));
  }
}

void AppendWindows(std::vector<CaptureSource>* sources) {
  CFArrayRef windows = CGWindowListCopyWindowInfo(
      kCGWindowListOptionOnScreenOnly | kCGWindowListExcludeDesktopElements, kCGNullWindowID);
  if (windows == nullptr) {
    return;
  }
  const CFIndex count = CFArrayGetCount(windows);
  for (CFIndex i = 0; i < count; i++) {
    CFDictionaryRef window = (CFDictionaryRef) CFArrayGetValueAtIndex(windows, i);
    if (window == nullptr) {
      continue;
    }
    // Include only normal-layer application windows; menus, the Dock, and cursors live on higher layers.
    if (IntValue(window, kCGWindowLayer) != 0) {
      continue;
    }
    const int number = IntValue(window, kCGWindowNumber);
    if (number <= 0) {
      continue;
    }

    CGRect bounds = CGRectZero;
    CFDictionaryRef bounds_dictionary =
        (CFDictionaryRef) CFDictionaryGetValue(window, kCGWindowBounds);
    if (bounds_dictionary != nullptr) {
      CGRectMakeWithDictionaryRepresentation(bounds_dictionary, &bounds);
    }
    // Skip tiny auxiliary windows (toolbars, shadow helpers) to avoid cluttering the source list.
    if (bounds.size.width < 32 || bounds.size.height < 32) {
      continue;
    }

    CaptureSource source;
    source.type = 1;
    source.id = MakeId("window", number);
    source.name = CopyString((CFStringRef) CFDictionaryGetValue(window, kCGWindowName));
    source.owner = CopyString((CFStringRef) CFDictionaryGetValue(window, kCGWindowOwnerName));
    source.width = int(bounds.size.width);
    source.height = int(bounds.size.height);
    // Without macOS screen-recording permission, window titles are always empty; fall back to the owning app name.
    if (source.name.empty()) {
      source.name = source.owner;
    }
    sources->push_back(std::move(source));
  }
  CFRelease(windows);
}

#endif  // defined(__APPLE__)

#if defined(_WIN32)

// Source ID conventions for Chromium's Windows desktop capturer (third_party/webrtc/modules/desktop_capture/win/):
// screens use the EnumDisplayDevices device index (counting attached desktop displays), and windows use the integer HWND value.
std::string MakeId(const char* prefix, long long source_id) {
  return std::string(prefix) + ":" + std::to_string(source_id) + ":0";
}

void AppendScreens(std::vector<CaptureSource>* sources) {
  // Indices must match WebRTC's enumeration: WebRTC iterates EnumDisplayDevices by index and skips
  // detached devices while preserving their raw index numbers, so use `index` directly as the source ID.
  for (DWORD index = 0;; ++index) {
    DISPLAY_DEVICEW device;
    memset(&device, 0, sizeof(device));
    device.cb = sizeof(device);
    if (!EnumDisplayDevicesW(nullptr, index, &device, 0)) {
      break;
    }
    if ((device.StateFlags & DISPLAY_DEVICE_ATTACHED_TO_DESKTOP) == 0) {
      continue;
    }
    CaptureSource source;
    source.type = 0;
    source.id = MakeId("screen", index);
    const bool primary = (device.StateFlags & DISPLAY_DEVICE_PRIMARY_DEVICE) != 0;
    source.name = primary ? "Primary Screen" : ("Screen " + std::to_string(sources->size() + 1));
    DEVMODEW mode;
    memset(&mode, 0, sizeof(mode));
    mode.dmSize = sizeof(mode);
    if (EnumDisplaySettingsW(device.DeviceName, ENUM_CURRENT_SETTINGS, &mode)) {
      source.width = int(mode.dmPelsWidth);
      source.height = int(mode.dmPelsHeight);
    }
    sources->push_back(std::move(source));
  }
}

// Resolves the owning executable basename for `window`, or empty string if unavailable.
std::string OwnerOf(HWND window) {
  DWORD process_id = 0;
  GetWindowThreadProcessId(window, &process_id);
  if (process_id == 0) {
    return std::string();
  }
  HANDLE process = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, process_id);
  if (process == nullptr) {
    return std::string();
  }
  wchar_t path[MAX_PATH];
  DWORD length = MAX_PATH;
  std::string owner;
  if (QueryFullProcessImageNameW(process, 0, path, &length)) {
    std::wstring full(path, length);
    size_t slash = full.find_last_of(L"\\/");
    owner = WideToUtf8(slash == std::wstring::npos ? full : full.substr(slash + 1));
  }
  CloseHandle(process);
  return owner;
}

BOOL CALLBACK CollectWindow(HWND window, LPARAM param) {
  auto* sources = reinterpret_cast<std::vector<CaptureSource>*>(param);
  // Include only visible, unowned top-level application windows (excluding tool windows,
  // untitled windows, and owned dialogs), matching Chromium's GetWindowList in window_capture_utils.cc.
  if (!IsWindowVisible(window) || GetWindow(window, GW_OWNER) != nullptr) {
    return TRUE;
  }
  LONG_PTR style = GetWindowLongPtrW(window, GWL_EXSTYLE);
  if ((style & WS_EX_TOOLWINDOW) != 0) {
    return TRUE;
  }
  wchar_t title[512];
  int title_length = GetWindowTextW(window, title, 512);
  if (title_length <= 0) {
    return TRUE;
  }
  RECT bounds;
  if (!GetWindowRect(window, &bounds)) {
    return TRUE;
  }
  const int width = int(bounds.right - bounds.left);
  const int height = int(bounds.bottom - bounds.top);
  // Skip tiny helper windows (such as tray icon hosts) to keep the list clean.
  if (width < 32 || height < 32) {
    return TRUE;
  }

  CaptureSource source;
  source.type = 1;
  source.id = MakeId("window", reinterpret_cast<intptr_t>(window));
  source.name = WideToUtf8(std::wstring(title, size_t(title_length)));
  source.owner = OwnerOf(window);
  source.width = width;
  source.height = height;
  sources->push_back(std::move(source));
  return TRUE;
}

void AppendWindows(std::vector<CaptureSource>* sources) {
  EnumWindows(CollectWindow, reinterpret_cast<LPARAM>(sources));
}

#endif  // defined(_WIN32)

#if defined(__linux__)

// Source ID conventions for Chromium's Linux X11 desktop capturer (third_party/webrtc/modules/desktop_capture/linux/x11/):
// screens use the XRandR monitor name Atom (see ScreenCapturerX11::GetSourceList), and windows use the X11 Window XID.
// When the X server's XRandR version is below 1.5, the capturer falls back to capturing the entire root window regardless of ID.
std::string MakeId(const char* prefix, long long source_id) {
  return std::string(prefix) + ":" + std::to_string(source_id) + ":0";
}

// Reads a window title property, trying UTF-8 `_NET_WM_NAME` before falling back to legacy `WM_NAME`.
std::string WindowName(Display* display, Window window) {
  Atom net_wm_name = XInternAtom(display, "_NET_WM_NAME", True);
  Atom utf8 = XInternAtom(display, "UTF8_STRING", True);
  if (net_wm_name != None && utf8 != None) {
    Atom type = None;
    int format = 0;
    unsigned long count = 0;
    unsigned long remaining = 0;
    unsigned char* data = nullptr;
    if (XGetWindowProperty(display, window, net_wm_name, 0, 1024, False, utf8, &type, &format,
                           &count, &remaining, &data) == Success &&
        data != nullptr) {
      std::string name(reinterpret_cast<char*>(data), count);
      XFree(data);
      if (!name.empty()) {
        return name;
      }
    }
  }
  // XFetchName only handles STRING properties and fails on COMPOUND_TEXT used by older toolkits (e.g., Xt)
  // for non-ASCII titles; convert via Xutf8TextPropertyToTextList instead.
  XTextProperty property;
  if (!XGetWMName(display, window, &property) || property.value == nullptr) {
    return std::string();
  }
  std::string name;
  char** list = nullptr;
  int count = 0;
  if (Xutf8TextPropertyToTextList(display, &property, &list, &count) >= Success && count > 0 &&
      list != nullptr) {
    name = list[0];
  }
  if (list != nullptr) {
    XFreeStringList(list);
  }
  XFree(property.value);
  return name;
}

// Resolves the owning process name via `_NET_WM_PID` and `/proc/<pid>/comm`.
std::string WindowOwner(Display* display, Window window) {
  Atom net_wm_pid = XInternAtom(display, "_NET_WM_PID", True);
  if (net_wm_pid == None) {
    return std::string();
  }
  Atom type = None;
  int format = 0;
  unsigned long count = 0;
  unsigned long remaining = 0;
  unsigned char* data = nullptr;
  if (XGetWindowProperty(display, window, net_wm_pid, 0, 1, False, XA_CARDINAL, &type, &format,
                         &count, &remaining, &data) != Success ||
      data == nullptr) {
    return std::string();
  }
  const long pid = *reinterpret_cast<long*>(data);
  XFree(data);
  std::ifstream comm("/proc/" + std::to_string(pid) + "/comm");
  std::string owner;
  std::getline(comm, owner);
  return owner;
}

void AppendScreens(Display* display, std::vector<CaptureSource>* sources) {
  const Window root = DefaultRootWindow(display);
  int event_base = 0;
  int error_base = 0;
  int major = 0;
  int minor = 0;
  const bool has_monitors = XRRQueryExtension(display, &event_base, &error_base) &&
                            XRRQueryVersion(display, &major, &minor) &&
                            (major > 1 || (major == 1 && minor >= 5));
  int count = 0;
  XRRMonitorInfo* monitors =
      has_monitors ? XRRGetMonitors(display, root, True, &count) : nullptr;
  if (monitors == nullptr) {
    // When XRandR 1.5+ monitor info is unavailable (e.g., older Xvfb), treat the root window as a single screen.
    CaptureSource source;
    source.type = 0;
    source.id = MakeId("screen", 0);
    source.name = "Primary Screen";
    source.width = DisplayWidth(display, DefaultScreen(display));
    source.height = DisplayHeight(display, DefaultScreen(display));
    sources->push_back(std::move(source));
    return;
  }
  for (int i = 0; i < count; i++) {
    CaptureSource source;
    source.type = 0;
    source.id = MakeId("screen", static_cast<long long>(monitors[i].name));
    source.name = monitors[i].primary ? "Primary Screen" : ("Screen " + std::to_string(i + 1));
    source.width = monitors[i].width;
    source.height = monitors[i].height;
    sources->push_back(std::move(source));
  }
  XRRFreeMonitors(monitors);
}

// Checks whether a window qualifies for listing (viewable, named, and at least 32x32).
// Window managers often wrap client windows inside an unnamed frame window, so descend up to 2 levels.
bool DescribeWindow(Display* display, Window window, int depth, CaptureSource* out) {
  XWindowAttributes attributes;
  if (!XGetWindowAttributes(display, window, &attributes) ||
      attributes.map_state != IsViewable || attributes.override_redirect) {
    return false;
  }
  std::string name = WindowName(display, window);
  if (name.empty()) {
    if (depth >= 2) {
      return false;
    }
    Window root_return = 0;
    Window parent_return = 0;
    Window* children = nullptr;
    unsigned int child_count = 0;
    if (!XQueryTree(display, window, &root_return, &parent_return, &children, &child_count)) {
      return false;
    }
    bool found = false;
    for (unsigned int i = 0; i < child_count && !found; i++) {
      found = DescribeWindow(display, children[i], depth + 1, out);
    }
    if (children != nullptr) {
      XFree(children);
    }
    return found;
  }
  if (attributes.width < 32 || attributes.height < 32) {
    return false;
  }
  out->type = 1;
  out->id = MakeId("window", static_cast<long long>(window));
  out->name = name;
  out->owner = WindowOwner(display, window);
  out->width = attributes.width;
  out->height = attributes.height;
  return true;
}

void AppendWindows(Display* display, std::vector<CaptureSource>* sources) {
  const Window root = DefaultRootWindow(display);
  Window root_return = 0;
  Window parent_return = 0;
  Window* children = nullptr;
  unsigned int count = 0;
  if (!XQueryTree(display, root, &root_return, &parent_return, &children, &count)) {
    return;
  }
  for (unsigned int i = 0; i < count; i++) {
    CaptureSource source;
    if (DescribeWindow(display, children[i], 0, &source)) {
      sources->push_back(std::move(source));
    }
  }
  if (children != nullptr) {
    XFree(children);
  }
}

#endif  // defined(__linux__)

}  // namespace

// Windows and Linux (X11) do not gate screen capture behind a system-level permission prompt, so always return true there.
bool HasScreenRecordingPermission() {
#if defined(__APPLE__)
  return CGPreflightScreenCaptureAccess();
#elif defined(_WIN32) || defined(__linux__)
  return true;
#else
  return false;
#endif
}

bool RequestScreenRecordingPermission() {
#if defined(__APPLE__)
  if (CGPreflightScreenCaptureAccess()) {
    return true;
  }
  return CGRequestScreenCaptureAccess();
#elif defined(_WIN32) || defined(__linux__)
  return true;
#else
  return false;
#endif
}

std::vector<CaptureSource> ListCaptureSources() {
  std::vector<CaptureSource> sources;
#if defined(__APPLE__) || defined(_WIN32)
  AppendScreens(&sources);
  AppendWindows(&sources);
#elif defined(__linux__)
  // Open a dedicated X11 connection and close it immediately after enumeration to avoid contending with CEF's X connection.
  Display* display = XOpenDisplay(nullptr);
  if (display != nullptr) {
    AppendScreens(display, &sources);
    AppendWindows(display, &sources);
    XCloseDisplay(display);
  }
#endif
  return sources;
}

}  // namespace vlx
