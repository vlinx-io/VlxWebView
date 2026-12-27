// Enumerates available screen and window capture sources and queries OS screen-recording permission.
//
// Uses native OS APIs directly (independent of CEF): CoreGraphics display lists and
// CGWindowListCopyWindowInfo on macOS; EnumDisplayDevices and EnumWindows on Windows;
// and XRandR monitors and the X11 window tree on Linux. Custom enumeration is necessary
// because CEF provides no capture-source enumeration API and defaults to capturing the
// entire primary screen whenever access is granted.
//
// Returned source IDs follow Chromium's internal DesktopMediaID string representation so
// passing them down as `chromeMediaSourceId` instructs the engine to capture that exact source
// (see capture_sources.cc for format details).

#ifndef VLXHOST_CAPTURE_SOURCES_H_
#define VLXHOST_CAPTURE_SOURCES_H_

#include <string>
#include <vector>

namespace vlx {

// A single capturable screen or window source.
struct CaptureSource {
  // 0 = screen, 1 = window (aligned with CaptureSourceType ordinals on the Java side).
  int type = 0;
  // Chromium DesktopMediaID string, e.g., "screen:1:0" or "window:12345:0".
  std::string id;
  // Human-readable display name ("Primary Screen" for screens, window title for windows).
  std::string name;
  // Owning application name for windows; empty for screens.
  std::string owner;
  int width = 0;
  int height = 0;
};

// Returns whether the OS has granted screen-recording permission to this process.
//
// Without permission on macOS, capture fails with errors indistinguishable from missing
// engine support unless checked explicitly beforehand.
bool HasScreenRecordingPermission();

// Actively requests OS screen-recording permission. macOS shows the system prompt only on
// the initial request; subsequent calls return the current authorization status immediately
// (changes require System Settings). Returns the post-request authorization status.
bool RequestScreenRecordingPermission();

// Lists capturable screens and windows.
//
// On macOS without screen-recording permission, screens are still listed (display topology is
// public), while windows report only their IDs and owning application names with empty window titles.
std::vector<CaptureSource> ListCaptureSources();

}  // namespace vlx

#endif  // VLXHOST_CAPTURE_SOURCES_H_
