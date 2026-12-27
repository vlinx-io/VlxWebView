// Platform-specific differences are isolated behind this header: process IDs,
// path splitting, and Windows character encoding conversions.
// Other source files only call these functions and do not touch <unistd.h> or <windows.h> directly.

#ifndef VLXHOST_PLATFORM_H_
#define VLXHOST_PLATFORM_H_

#include <cstdint>
#include <string>
#include <vector>

namespace vlx {

// System process ID of the current process; the network layer uses it to build pass-through tokens.
// Renderer handles use RendererHandleSalt to avoid ID collisions inside Linux PID namespaces.
int64_t CurrentProcessId();

// Upper 32 bits of renderer handles. Inside a Linux PID namespace getpid() may always be 1,
// so use the child_id from the CEF frame identifier (and explicitly abort the renderer process
// if parsing fails); other platforms continue to use the system PID.
int64_t RendererHandleSalt(const std::string& frame_identifier);

// Resolve a renderer process's self-reported identity to a process ID in the host's PID namespace.
// Returns 0 if ownership cannot be confirmed; neither handle salts nor CEF child_ids are system PIDs.
int64_t ResolveRendererProcessId(const std::string& frame_identifier, int64_t reported_pid);

// Return the portion of a path before the last separator. Both `/` and `\` are recognized on Windows,
// because Java passes backslashes while the host builds paths with forward slashes.
std::string DirectoryOf(const std::string& path);

// Create a directory accessible only to the current user (mode 0700 on POSIX). Path is UTF-8.
// Returns false if it already exists or cannot be created.
bool MakePrivateDirectory(const std::string& path);

#if defined(_WIN32)
// Command-line arguments and file paths are always UTF-8 internally and converted to UTF-16
// only when calling Win32 W-suffix APIs.
std::wstring Utf8ToWide(const std::string& text);
std::string WideToUtf8(const std::wstring& text);
// Convert to the system ANSI code page. Used only for AF_UNIX sun_path: on Windows, the JDK
// encodes socket paths using sun.jnu.encoding (the system code page), so the host must match it.
std::string Utf8ToAnsi(const std::string& text);
// Description text for a Win32 error code, in UTF-8 with trailing newlines stripped.
std::string Win32ErrorText(unsigned long code);
#endif

// Native window operations for windowed mode (HARDWARE_ACCELERATED). Handles are HWND on Windows
// and X11 window IDs on Linux; macOS windowed mode does not reparent a native window
// (see surface_message_mac.h), so WindowedModeSupported returns false and the rest are no-ops.
// All functions must be called on the CEF UI thread only.
bool WindowedModeSupported();
// The host's own hidden top-level window. Windowed browsers are initially created under it
// and return here when detached. Created lazily on first call.
void* ParkingWindow();
// Reparent child into parent (the native window of a Java UI component), fill its client area,
// and show it. Returns false if parent is invalid.
bool AttachChildWindow(void* child, uint64_t parent);
// Hide child and move it back to the parking window.
void DetachChildWindow(void* child);
// Resize child to fill its current parent window's client area.
void FitChildWindowToParent(void* child);
// Destroy the browser's own window. Used when closing a windowed browser: by default CEF sends
// WM_CLOSE to the top-level window, which is the Java window or parking window and must not be closed.
// Used only when WindowedCloseReachesTopLevel returns true.
void DestroyChildWindow(void* child);
// Whether closing a windowed browser in CEF also attempts to close its top-level window.
// True on Windows (WM_CLOSE goes to top-level); false on Linux (CEF only sends WM_DELETE_WINDOW
// to the browser's own X window).
bool WindowedCloseReachesTopLevel();
// Return keyboard focus to the top-level window (Java window) containing child. Used on Linux:
// GTK does not know focus entered an embedded foreign X child window, so X input focus must be
// explicitly returned when the web page loses focus so Java controls can receive keyboard input.
// No-op on other platforms.
void ReturnFocusToTopLevel(void* child);
// Whether X input focus is currently inside child or one of its descendants. Used on Linux;
// always returns true on other platforms.
bool InputFocusInside(void* child);

// Ask the OS to open a URL with the default handler (mailto:, tel:, custom schemes, etc.).
// Uses open on macOS, xdg-open on Linux, and ShellExecute on Windows. Returns false on failure.
bool OpenExternalUrl(const std::string& url);

// Name of the default OS application that handles the given URL, used in confirmation prompts
// (e.g., "Mail" for mailto:). Returns an empty string if unavailable.
// Currently supported on macOS only; Windows and Linux return an empty string.
std::string ExternalAppName(const std::string& url);

#if defined(__APPLE__)
// Spelling suggestions from the OS spell checker for a misspelled word, up to max entries
// (matching Chromium's macOS behavior). CEF on macOS omits suggestions in context menu params,
// so we supplement them here.
std::vector<std::string> SpellingGuesses(const std::string& word, size_t max);

// Existing top-level windows of the host process, used by MoveNewWindows to detect newly opened ones.
std::vector<void*> TopLevelWindows();
// Move visible top-level windows not present in `before` to (x, y, w, h). Coordinates match Java AWT:
// origin at the top-left of the primary display, y increasing downward.
// Returns the number of windows moved.
int MoveNewWindows(const std::vector<void*>& before, int x, int y, int w, int h);
#endif

}  // namespace vlx

#endif  // VLXHOST_PLATFORM_H_
