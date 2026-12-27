#include "platform.h"

#include <string>
#include <cstdlib>
#include <algorithm>
#if defined(__linux__)
#include <cstdio>
#include <vector>
#include <filesystem>
#include <fstream>
#include <iterator>
#include <sstream>
#endif

#include "startup_error.h"

#if defined(__linux__)
#include "include/internal/cef_types_linux.h"
// Include Xlib last: it defines None, Bool, and Status as macros.
#include <X11/Xlib.h>
#endif

#if defined(_WIN32)
#include <windows.h>
#include <shellapi.h>
#include <shlwapi.h>
#pragma comment(lib, "shlwapi.lib")
#else
#include <sys/stat.h>
#include <unistd.h>
#endif

namespace vlx {

int64_t CurrentProcessId() {
#if defined(_WIN32)
  return int64_t(GetCurrentProcessId());
#else
  return int64_t(getpid());
#endif
}

int64_t RendererHandleSalt(const std::string& frame_identifier) {
#if defined(__linux__)
  // In CEF 151, a frame identifier consists of a hexadecimal child_id, '-', and a frame token.
  // child_id is assigned by the browser process and stays invariant across renderer PID namespaces.
  char* end = nullptr;
  const long long child_id = strtoll(frame_identifier.c_str(), &end, 16);
  const auto is_hex = [](char c) {
    return (c >= '0' && c <= '9') || (c >= 'A' && c <= 'F');
  };
  const size_t separator = frame_identifier.find('-');
  if (separator != std::string::npos && separator > 0 &&
      frame_identifier.size() - separator - 1 == 32 &&
      std::all_of(frame_identifier.begin(), frame_identifier.begin() + separator, is_hex) &&
      std::all_of(frame_identifier.begin() + separator + 1, frame_identifier.end(), is_hex) &&
      end == frame_identifier.c_str() + separator && child_id > 0 && child_id <= 0x7fffffff) {
    return int64_t(child_id) << 32;
  }
  // Cannot fall back to the namespace PID on parse failure because multiple sandboxed renderers
  // can share PID 1. Abort the renderer explicitly so Java is notified via the existing
  // termination event rather than risking handle collisions.
  StartupError("", "Linux renderer identity resolution failed: CEF frame identifier does not match the expected format; aborting renderer process to prevent handle collisions.");
  std::abort();
#else
  (void)frame_identifier;
  return CurrentProcessId() << 32;
#endif
}

int64_t ResolveRendererProcessId(const std::string& frame_identifier, int64_t reported_pid) {
#if defined(__linux__)
  const int64_t child_id = RendererHandleSalt(frame_identifier) >> 32;
  const std::string client_switch = "--renderer-client-id=" + std::to_string(child_id);
  auto parent_of = [](int64_t pid) -> int64_t {
    std::ifstream input("/proc/" + std::to_string(pid) + "/stat");
    std::string stat;
    std::getline(input, stat);
    const size_t end = stat.rfind(')');
    if (end == std::string::npos) return 0;
    std::istringstream fields(stat.substr(end + 1));
    char state = 0;
    int64_t parent = 0;
    fields >> state >> parent;
    return fields ? parent : 0;
  };
  std::error_code error;
  std::filesystem::directory_iterator entries("/proc", error);
  for (const auto& entry : entries) {
    const std::string name = entry.path().filename().string();
    if (name.empty() || !std::all_of(name.begin(), name.end(), [](char c) { return c >= '0' && c <= '9'; })) continue;
    // Zygote-forked renderer processes do not re-exec; Chromium rewrites the process title via
    // setproctitle, leaving arguments in /proc/<pid>/cmdline concatenated with spaces instead of
    // NUL bytes. Accept both separators.
    std::ifstream cmdline(entry.path() / "cmdline", std::ios::binary);
    const std::string raw((std::istreambuf_iterator<char>(cmdline)), std::istreambuf_iterator<char>());
    bool renderer = false, client = false;
    size_t start = 0;
    while (start <= raw.size()) {
      size_t end = raw.find_first_of(std::string(" \0", 2), start);
      if (end == std::string::npos) end = raw.size();
      const std::string argument = raw.substr(start, end - start);
      renderer = renderer || argument == "--type=renderer";
      client = client || argument == client_switch;
      start = end + 1;
    }
    if (!renderer || !client) continue;
    const int64_t pid = strtoll(name.c_str(), nullptr, 10);
    int64_t ancestor = pid;
    for (int depth = 0; ancestor > 1 && depth < 64; ++depth) {
      ancestor = parent_of(ancestor);
      if (ancestor == CurrentProcessId()) return pid;
    }
  }
  (void)reported_pid;
  return 0;
#else
  (void)frame_identifier;
  return reported_pid > 0 ? reported_pid : 0;
#endif
}

std::string DirectoryOf(const std::string& path) {
#if defined(_WIN32)
  size_t slash = path.find_last_of("/\\");
#else
  size_t slash = path.find_last_of('/');
#endif
  return slash == std::string::npos ? std::string(".") : path.substr(0, slash);
}

#if defined(_WIN32)

std::wstring Utf8ToWide(const std::string& text) {
  if (text.empty()) {
    return std::wstring();
  }
  int length = MultiByteToWideChar(CP_UTF8, 0, text.data(), int(text.size()), nullptr, 0);
  std::wstring result(size_t(length), L'\0');
  MultiByteToWideChar(CP_UTF8, 0, text.data(), int(text.size()), result.data(), length);
  return result;
}

std::string WideToUtf8(const std::wstring& text) {
  if (text.empty()) {
    return std::string();
  }
  int length = WideCharToMultiByte(CP_UTF8, 0, text.data(), int(text.size()), nullptr, 0,
                                   nullptr, nullptr);
  std::string result(size_t(length), '\0');
  WideCharToMultiByte(CP_UTF8, 0, text.data(), int(text.size()), result.data(), length,
                      nullptr, nullptr);
  return result;
}

std::string Utf8ToAnsi(const std::string& text) {
  std::wstring wide = Utf8ToWide(text);
  if (wide.empty()) {
    return std::string();
  }
  int length = WideCharToMultiByte(CP_ACP, 0, wide.data(), int(wide.size()), nullptr, 0,
                                   nullptr, nullptr);
  std::string result(size_t(length), '\0');
  WideCharToMultiByte(CP_ACP, 0, wide.data(), int(wide.size()), result.data(), length,
                      nullptr, nullptr);
  return result;
}

std::string Win32ErrorText(unsigned long code) {
  wchar_t* buffer = nullptr;
  DWORD length = FormatMessageW(
      FORMAT_MESSAGE_ALLOCATE_BUFFER | FORMAT_MESSAGE_FROM_SYSTEM | FORMAT_MESSAGE_IGNORE_INSERTS,
      nullptr, code, 0, reinterpret_cast<LPWSTR>(&buffer), 0, nullptr);
  std::string text;
  if (length > 0 && buffer != nullptr) {
    text = WideToUtf8(std::wstring(buffer, length));
    LocalFree(buffer);
  }
  while (!text.empty() && (text.back() == '\n' || text.back() == '\r' || text.back() == ' ')) {
    text.pop_back();
  }
  if (text.empty()) {
    text = "Error code " + std::to_string(code);
  }
  return text;
}

#endif  // defined(_WIN32)

bool OpenExternalUrl(const std::string& url) {
#if defined(_WIN32)
  return reinterpret_cast<intptr_t>(ShellExecuteA(nullptr, "open", url.c_str(), nullptr, nullptr,
                                                  SW_SHOWNORMAL)) > 32;
#else
#if defined(__APPLE__)
  const char* opener = "open";
#else
  const char* opener = "xdg-open";
#endif
  const pid_t pid = fork();
  if (pid < 0) {
    return false;
  }
  if (pid == 0) {
    execlp(opener, opener, url.c_str(), static_cast<char*>(nullptr));
    _exit(127);
  }
  return true;
#endif
}

bool MakePrivateDirectory(const std::string& path) {
#if defined(_WIN32)
  return CreateDirectoryW(Utf8ToWide(path).c_str(), nullptr) != 0;
#else
  return mkdir(path.c_str(), 0700) == 0;
#endif
}

#if defined(_WIN32)
// Looks up the friendly display name of the registered default handler for a URL scheme
// (e.g., "Mail" or "Outlook" for mailto:). Returns an empty string if none is registered.
std::string ExternalAppName(const std::string& url) {
  const size_t colon = url.find(':');
  if (colon == std::string::npos || colon == 0) return std::string();
  const std::wstring scheme = Utf8ToWide(url.substr(0, colon));
  wchar_t name[512];
  DWORD size = static_cast<DWORD>(sizeof(name) / sizeof(name[0]));
  if (FAILED(AssocQueryStringW(ASSOCF_IS_PROTOCOL, ASSOCSTR_FRIENDLYAPPNAME, scheme.c_str(), nullptr, name, &size))) {
    return std::string();
  }
  return WideToUtf8(name);
}
#elif defined(__linux__)
// Queries xdg-mime for the scheme's default handler and extracts Name= from its .desktop file
// (e.g., "Thunderbird Mail" for mailto:). Returns an empty string if xdg-utils is absent or
// no default handler is configured.
std::string ExternalAppName(const std::string& url) {
  const size_t colon = url.find(':');
  if (colon == std::string::npos || colon == 0) return std::string();
  const std::string scheme = url.substr(0, colon);
  if (!std::all_of(scheme.begin(), scheme.end(), [](char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '+' || c == '-' || c == '.';
      })) {
    return std::string();
  }
  std::string desktop;
  if (FILE* pipe = popen(("xdg-mime query default x-scheme-handler/" + scheme + " 2>/dev/null").c_str(), "r")) {
    char buffer[512];
    while (fgets(buffer, sizeof(buffer), pipe)) desktop += buffer;
    pclose(pipe);
  }
  while (!desktop.empty() && (desktop.back() == '\n' || desktop.back() == '\r' || desktop.back() == ' ')) desktop.pop_back();
  if (desktop.empty() || desktop.find('/') != std::string::npos) return std::string();
  std::vector<std::string> dirs;
  const char* home = getenv("XDG_DATA_HOME");
  if (home && *home) dirs.push_back(home);
  else if (const char* user = getenv("HOME")) dirs.push_back(std::string(user) + "/.local/share");
  const char* shared = getenv("XDG_DATA_DIRS");
  std::string list = shared && *shared ? shared : "/usr/local/share:/usr/share";
  for (size_t start = 0; start <= list.size();) {
    const size_t end = std::min(list.find(':', start), list.size());
    if (end > start) dirs.push_back(list.substr(start, end - start));
    start = end + 1;
  }
  for (const std::string& dir : dirs) {
    std::ifstream file(dir + "/applications/" + desktop);
    if (!file) continue;
    std::string line;
    bool entry = false;
    while (std::getline(file, line)) {
      if (!line.empty() && line[0] == '[') entry = line == "[Desktop Entry]";
      else if (entry && line.rfind("Name=", 0) == 0) return line.substr(5);
    }
  }
  return std::string();
}
#endif

#if defined(_WIN32)
bool WindowedModeSupported() { return true; }

void* ParkingWindow() {
  static HWND parking = nullptr;
  if (parking) return parking;
  static const wchar_t kClassName[] = L"VlxHostParkingWindow";
  WNDCLASSEXW window_class = {};
  window_class.cbSize = sizeof(window_class);
  window_class.lpfnWndProc = DefWindowProcW;
  window_class.hInstance = GetModuleHandleW(nullptr);
  window_class.lpszClassName = kClassName;
  RegisterClassExW(&window_class);
  // Hidden and excluded from the taskbar; browser windows parked under it remain invisible.
  parking = CreateWindowExW(WS_EX_TOOLWINDOW, kClassName, L"", WS_POPUP | WS_CLIPCHILDREN, 0, 0, 1, 1,
                            nullptr, nullptr, window_class.hInstance, nullptr);
  return parking;
}

void FitChildWindowToParent(void* child) {
  HWND window = static_cast<HWND>(child);
  if (!window) return;
  HWND parent = GetParent(window);
  if (!parent) return;
  RECT area;
  GetClientRect(parent, &area);
  SetWindowPos(window, nullptr, 0, 0, area.right - area.left, area.bottom - area.top,
               SWP_NOZORDER | SWP_NOACTIVATE);
}

bool AttachChildWindow(void* child, uint64_t parent) {
  HWND window = static_cast<HWND>(child);
  HWND target = reinterpret_cast<HWND>(static_cast<uintptr_t>(parent));
  // The parent window lives in the Java process; Windows allows cross-process parent-child
  // windows and attaches the two threads' input queues.
  if (!window || !IsWindow(target)) return false;
  SetParent(window, target);
  FitChildWindowToParent(child);
  ShowWindow(window, SW_SHOWNA);
  return true;
}

void DetachChildWindow(void* child) {
  HWND window = static_cast<HWND>(child);
  if (!window) return;
  ShowWindow(window, SW_HIDE);
  SetParent(window, static_cast<HWND>(ParkingWindow()));
}

void DestroyChildWindow(void* child) {
  HWND window = static_cast<HWND>(child);
  if (window && IsWindow(window)) DestroyWindow(window);
}

bool WindowedCloseReachesTopLevel() { return true; }

void ReturnFocusToTopLevel(void*) {}
bool InputFocusInside(void*) { return true; }
#elif defined(__linux__)
// X11. Window IDs are global, so reparenting across processes (XReparentWindow) requires no
// cooperation from the target process. Uses CEF's Xlib connection (cef_get_xdisplay, which
// Chromium uses solely to send requests without reading events), so we likewise only send
// requests and never select events on it, avoiding unread event buildup.
namespace {

::Display* XDisplayOrNull() { return reinterpret_cast<::Display*>(cef_get_xdisplay()); }

::Window XWindowOf(void* handle) { return static_cast<::Window>(reinterpret_cast<uintptr_t>(handle)); }

// Checks whether the window still exists. Querying a destroyed window triggers BadWindow
// (logged by the X error handler) and returns false here.
bool XWindowExists(::Display* display, ::Window window) {
  XWindowAttributes attributes;
  return window != 0 && XGetWindowAttributes(display, window, &attributes) != 0;
}

// Returns the parent of window, or 0 if unavailable.
::Window XParentOf(::Display* display, ::Window window) {
  ::Window root = 0, parent = 0;
  ::Window* children = nullptr;
  unsigned int count = 0;
  if (!XQueryTree(display, window, &root, &parent, &children, &count)) return 0;
  if (children) XFree(children);
  return parent == root ? 0 : parent;
}

}  // namespace

bool WindowedModeSupported() { return true; }

void* ParkingWindow() {
  static ::Window parking = 0;
  if (parking) return reinterpret_cast<void*>(uintptr_t(parking));
  ::Display* display = XDisplayOrNull();
  if (!display) return nullptr;
  // Unmapped and unmanaged by the window manager (override_redirect); browser windows parked
  // under it remain invisible.
  XSetWindowAttributes attributes = {};
  attributes.override_redirect = True;
  parking = XCreateWindow(display, DefaultRootWindow(display), -100, -100, 1, 1, 0, CopyFromParent,
                          InputOutput, CopyFromParent, CWOverrideRedirect, &attributes);
  XFlush(display);
  return reinterpret_cast<void*>(uintptr_t(parking));
}

void FitChildWindowToParent(void* child) {
  ::Display* display = XDisplayOrNull();
  ::Window window = XWindowOf(child);
  if (!display || !window) return;
  ::Window parent = XParentOf(display, window);
  XWindowAttributes area;
  if (!parent || !XGetWindowAttributes(display, parent, &area)) return;
  // Upon receiving ConfigureNotify, CEF's window resizes the inner Chromium window to match.
  XMoveResizeWindow(display, window, 0, 0, unsigned(std::max(area.width, 1)), unsigned(std::max(area.height, 1)));
  XFlush(display);
}

bool AttachChildWindow(void* child, uint64_t parent) {
  ::Display* display = XDisplayOrNull();
  ::Window window = XWindowOf(child);
  ::Window target = static_cast<::Window>(parent);
  // The parent window lives in the Java process (a GTK X window); X window IDs are global,
  // so cross-process reparenting requires no cooperation from the target.
  if (!display || !window || !XWindowExists(display, target)) return false;
  XReparentWindow(display, window, target, 0, 0);
  FitChildWindowToParent(child);
  XMapWindow(display, window);
  XFlush(display);
  return true;
}

void DetachChildWindow(void* child) {
  ::Display* display = XDisplayOrNull();
  ::Window window = XWindowOf(child);
  if (!display || !window) return;
  XUnmapWindow(display, window);
  XReparentWindow(display, window, XWindowOf(ParkingWindow()), 0, 0);
  XFlush(display);
}

// Unused on Linux: when closing a browser, CEF sends WM_DELETE_WINDOW to its own X window
// (Close in window_x11.cc); destroying the window ourselves prevents CEF from receiving that
// message and completing shutdown.
void DestroyChildWindow(void*) {}

bool WindowedCloseReachesTopLevel() { return false; }

bool InputFocusInside(void* child) {
  ::Display* display = XDisplayOrNull();
  ::Window window = XWindowOf(child);
  if (!display || !window) return false;
  ::Window focused = 0;
  int revert = 0;
  XGetInputFocus(display, &focused, &revert);
  for (::Window current = focused; current > PointerRoot; current = XParentOf(display, current)) {
    if (current == window) return true;
  }
  return false;
}

void ReturnFocusToTopLevel(void* child) {
  ::Display* display = XDisplayOrNull();
  ::Window window = XWindowOf(child);
  if (!display || !window) return;
  // Return focus only if X input focus is still inside the browser window; do nothing if the
  // user has already switched to another application, so we never steal focus back.
  if (!InputFocusInside(child)) return;
  // Walk up to the ancestor carrying WM_STATE: that is the window-manager-managed client
  // top-level window (Java's Shell) rather than its outer frame decoration. When no window
  // manager is running, nothing sets WM_STATE, so fall back to the child right below the root.
  const Atom wm_state = XInternAtom(display, "WM_STATE", False);
  ::Window top = 0;
  for (::Window current = XParentOf(display, window); current; current = XParentOf(display, current)) {
    top = current;
    Atom type = 0;
    int format = 0;
    unsigned long items = 0, remaining = 0;
    unsigned char* data = nullptr;
    const bool managed = XGetWindowProperty(display, current, wm_state, 0, 0, False, AnyPropertyType, &type,
                                            &format, &items, &remaining, &data) == Success && type != None;
    if (data) XFree(data);
    if (managed) break;
  }
  if (!top || top == XWindowOf(ParkingWindow())) return;
  XSetInputFocus(display, top, RevertToParent, CurrentTime);
  XFlush(display);
}
#else
bool WindowedModeSupported() { return false; }
void* ParkingWindow() { return nullptr; }
bool AttachChildWindow(void*, uint64_t) { return false; }
void DetachChildWindow(void*) {}
void FitChildWindowToParent(void*) {}
void DestroyChildWindow(void*) {}
bool WindowedCloseReachesTopLevel() { return false; }
void ReturnFocusToTopLevel(void*) {}
bool InputFocusInside(void*) { return true; }
#endif

}  // namespace vlx
