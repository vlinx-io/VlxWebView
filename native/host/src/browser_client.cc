#include "browser_client.h"

#include "browser_registry.h"

#if defined(__APPLE__)
#include <IOSurface/IOSurface.h>
#include "surface_message_mac.h"
#endif

#include <cctype>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <thread>
#include <utility>

#include "include/base/cef_bind.h"
#include "include/base/cef_callback.h"
#include "include/cef_app.h"   // CefQuitMessageLoop is declared here
#if defined(VLX_CEF_PATCHED)
#include "include/cef_autofill_suggestions.h"
#endif
#include "include/cef_frame.h"
#include "include/cef_menu_model.h"
#include "include/cef_parser.h"
#include "include/cef_print_settings.h"
#include "include/cef_request_context.h"
#include "include/cef_task.h"
#include "include/wrapper/cef_closure_task.h"

#include "touch_input.h"

#include "capture_shim.h"
#include "sandbox_probe.h"
#include "platform.h"

namespace vlx {
namespace {

// Returns the native window handle of a windowed browser for platform window operations.
// HWND on Windows, X11 Window ID on Linux; macOS does not use native child windows.
void* NativeWindowOf(const CefRefPtr<CefBrowser>& browser) {
#if defined(_WIN32)
  return browser ? browser->GetHost()->GetWindowHandle() : nullptr;
#elif defined(__linux__)
  return browser ? reinterpret_cast<void*>(uintptr_t(browser->GetHost()->GetWindowHandle())) : nullptr;
#else
  (void)browser;
  return nullptr;
#endif
}

// Grace period before exiting after control channel disconnect, avoiding premature termination on transient hiccups.
constexpr int64_t kExitGraceMillis = 1000;

// Mouse event kinds in the control protocol.
constexpr int kMouseMove = 0;
constexpr int kMousePress = 1;
constexpr int kMouseRelease = 2;
constexpr int kMouseWheel = 3;
// Pointer leaves the viewport: mouseLeave=true in SendMouseMoveEvent. Entering is a regular move.
constexpr int kMouseLeave = 4;

// Chromium's internal zoom level is logarithmic rather than a linear multiplier:
// each unit increment scales the page by 1.2x. For example, "150%" is a factor of 1.5,
// corresponding to level log(1.5)/log(1.2). CEF's GetZoomLevel/SetZoomLevel operate on
// zoom levels while Java passes linear zoom factors; conversion happens here.
//
// Base 1.2 matches Chromium's blink::kTextSizeMultiplierRatio, aligned with the standard
// 25%, 33%, 50%, ... browser menu zoom presets.
constexpr double kZoomRatio = 1.2;

double ZoomFactorToLevel(double factor) {
  if (factor <= 0.0) {
    return 0.0;
  }
  return std::log(factor) / std::log(kZoomRatio);
}

double ZoomLevelToFactor(double level) {
  return std::pow(kZoomRatio, level);
}

// Extracts the origin (scheme://host:port) from a URL, falling back to the full URL
// when parsing fails so at least identical URLs remain consistent.
std::string OriginOf(const std::string& url) {
  CefURLParts parts;
  if (!CefParseURL(url, parts)) {
    return url;
  }
  std::string scheme = CefString(&parts.scheme).ToString();
  std::string host = CefString(&parts.host).ToString();
  std::string port = CefString(&parts.port).ToString();
  if (scheme.empty() || host.empty()) {
    return url;
  }
  std::string origin = scheme + "://" + host;
  if (!port.empty()) {
    origin += ":" + port;
  }
  return origin;
}

// Callback invoked when PDF printing finishes: replies with OK on success or ERROR on failure.
class PdfPrintDone : public CefPdfPrintCallback {
 public:
  PdfPrintDone(ControlChannel* channel, uint32_t request_id)
      : channel_(channel), request_id_(request_id) {}

  void OnPdfPrintFinished(const CefString& path, bool ok) override {
    if (ok) {
      channel_->SendOk(request_id_);
    } else {
      channel_->SendError(request_id_, "Failed to print to PDF: " + path.ToString());
    }
  }

 private:
  ControlChannel* const channel_;
  const uint32_t request_id_;

  IMPLEMENT_REFCOUNTING(PdfPrintDone);
};

#if defined(__APPLE__)
// Declared directly to avoid pulling in the entire ApplicationServices header.
// Marked weak_import so binaries can still launch on older macOS versions (introduced in 10.15).
extern "C" bool CGPreflightScreenCaptureAccess(void) __attribute__((weak_import));
#endif

// Checks whether the OS has granted screen recording permission to this process.
bool HasScreenCaptureAccess() {
#if defined(__APPLE__)
  if (CGPreflightScreenCaptureAccess) {
    return CGPreflightScreenCaptureAccess();
  }
  return false;
#elif defined(_WIN32) || defined(__linux__)
  return true;   // Windows and Linux do not have an OS-level screen recording permission gate
#else
  return false;
#endif
}

// Serializes the full menu model and records selectable commands within the CEF callback
// without retaining references to params/model. Rejects the model if capacity or depth limits
// are exceeded rather than delivering a truncated menu.
bool WriteMenuModel(BodyWriter& writer, CefRefPtr<CefMenuModel> model,
                    std::set<int>& selectable_commands, size_t& remaining,
                    int depth = 0, bool ancestors_enabled = true) {
  const size_t count = model ? model->GetCount() : 0;
  if (count > remaining || (depth >= 8 && count != 0)) return false;
  remaining -= count;
  writer.I32(int32_t(count));
  for (size_t i = 0; i < count; i++) {
    const int command = model->GetCommandIdAt(i);
    const auto type = model->GetTypeAt(i);
    const bool enabled = model->IsEnabledAt(i);
    const bool visible = model->IsVisibleAt(i);
    const bool selectable = ancestors_enabled && enabled && visible;
    writer.I32(command)
        .Str(model->GetLabelAt(i).ToString())
        .I32(int32_t(type))
        .U8(enabled ? 1 : 0)
        .U8(model->IsCheckedAt(i) ? 1 : 0)
        .U8(visible ? 1 : 0);
    if (selectable && command >= 0 && (type == MENUITEMTYPE_COMMAND ||
        type == MENUITEMTYPE_CHECK || type == MENUITEMTYPE_RADIO)) {
      selectable_commands.insert(command);
    }
    if (type == MENUITEMTYPE_SUBMENU) {
      if (!WriteMenuModel(writer, model->GetSubMenuAt(i), selectable_commands,
                          remaining, depth + 1, selectable)) return false;
    } else {
      writer.I32(0);
    }
  }
  return true;
}

// Waits for an asynchronous CEF operation (such as cache clearing or cookie flushing) to complete and replies OK.
class CompletionThenOk : public CefCompletionCallback {
 public:
  CompletionThenOk(ControlChannel* channel, uint32_t request_id)
      : channel_(channel), request_id_(request_id) {}

  void OnComplete() override { channel_->SendOk(request_id_); }

 private:
  ControlChannel* const channel_;
  const uint32_t request_id_;

  IMPLEMENT_REFCOUNTING(CompletionThenOk);
};

// Milliseconds elapsed since process startup, used for relative timestamps in diagnostic logs.
double MonotonicMillis() {
  static const auto start = std::chrono::steady_clock::now();
  return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - start)
      .count();
}

// Reads DevToolsActivePort from the cache directory. Line 1 is the port; line 2 is the browser-level
// debug endpoint path. Since the DevTools server starts asynchronously after CefInitialize, poll briefly.
void ReadDevToolsActivePort(const std::string& cache_directory,
                            int* port,
                            std::string* browser_path) {
  const std::string path = cache_directory + "/DevToolsActivePort";
  for (int attempt = 0; attempt < 40; attempt++) {
    std::ifstream file(path);
    std::string first;
    std::string second;
    if (file && std::getline(file, first)) {
      std::getline(file, second);
      int parsed = atoi(first.c_str());
      if (parsed > 0) {
        *port = parsed;
        *browser_path = second;
        return;
      }
    }
    std::this_thread::sleep_for(std::chrono::milliseconds(50));
  }
}

// Ranges in the protocol use two int32 values where [-1, -1] means unspecified.
// CefRange is unsigned and uses UINT32_MAX for invalid bounds; convert between the two here.
constexpr uint32_t kInvalidRangeEdge = 0xFFFFFFFFu;

CefRange ToCefRange(int32_t from, int32_t to) {
  if (from < 0 || to < 0) {
    return CefRange(kInvalidRangeEdge, kInvalidRangeEdge);
  }
  return CefRange(uint32_t(from), uint32_t(to));
}

cef_mouse_button_type_t ToCefButton(int button) {
  switch (button) {
    case 1:
      return MBT_MIDDLE;
    case 2:
      return MBT_RIGHT;
    default:
      return MBT_LEFT;
  }
}

}  // namespace

namespace {

// Compares the requested URL against the URL reported by the engine during navigation waits.
// Because the engine canonicalizes URLs (encoding spaces as %20, escaping quotes, etc.),
// decode percent-encoding identically on both sides before comparing.
bool SameNavigationUrl(const std::string& a, const std::string& b) {
  if (a == b) return true;
  const cef_uri_unescape_rule_t rule = static_cast<cef_uri_unescape_rule_t>(
      UU_SPACES | UU_PATH_SEPARATORS | UU_URL_SPECIAL_CHARS_EXCEPT_PATH_SEPARATORS);
  return CefURIDecode(a, true, rule).ToString() == CefURIDecode(b, true, rule).ToString();
}

}  // namespace

BrowserClient::BrowserClient(FrameWriter* frame_writer,
                             ControlChannel* channel,
                             std::string shm_directory,
                             std::string cache_directory,
                             int logical_width,
                             int logical_height,
                             int scale_permille,
                             int devtools_port,
                             bool trace_input)
    : frame_writer_(frame_writer),
      channel_(channel),
      shm_directory_(std::move(shm_directory)),
      cache_directory_(std::move(cache_directory)),
      devtools_port_(devtools_port),
      trace_input_(trace_input),
      js_(channel, &dom_),
      dom_(channel),
      scheme_(channel),
      net_(channel),
      downloads_(new DownloadService(channel)),
      js_dialogs_(new JsDialogService(channel)),
      focus_(new FocusService(channel)),
      spellcheck_(channel),
      autofill_suggestions_(new AutofillSuggestionsService(channel)),
      autofill_(channel, autofill_suggestions_),
      extensions_(channel),
      capture_(channel),
      logical_width_(logical_width),
      logical_height_(logical_height),
      scale_permille_(scale_permille) {}

// Handles messages sent back from the renderer process. CEF guarantees this runs on the UI thread
// (the same thread as the Do* handlers), so JsService tables do not require locking.
bool BrowserClient::OnProcessMessageReceived(CefRefPtr<CefBrowser> browser,
                                             CefRefPtr<CefFrame> frame,
                                             CefProcessId source_process,
                                             CefRefPtr<CefProcessMessage> message) {
  // Multiple services share this IPC channel and dispatch by message name. Unclaimed messages return false.
  const std::string message_name = message->GetName().ToString();
  if (message_name == "vlx.inject.ack") {
    CefRefPtr<CefListValue> args = message->GetArgumentList();
    if (args && args->GetSize() == 1 && args->GetType(0) == VTYPE_STRING &&
        strtoll(args->GetString(0).ToString().c_str(), nullptr, 10) == inject_generation_ &&
        inject_pending_acks_ > 0 && --inject_pending_acks_ == 0) {
      channel_->SendOk(inject_pending_request_);
    }
    return true;
  }
  if (message_name == "vlx.frame.process-result") {
    CefRefPtr<CefListValue> args = message->GetArgumentList();
    if (!frame || !args || args->GetSize() != 2 || args->GetType(0) != VTYPE_STRING ||
        args->GetType(1) != VTYPE_STRING) return true;
    const uint32_t request_id = static_cast<uint32_t>(strtoul(args->GetString(0).ToString().c_str(), nullptr, 10));
    const int64_t reported = strtoll(args->GetString(1).ToString().c_str(), nullptr, 10);
    const int64_t pid = ResolveRendererProcessId(frame->GetIdentifier().ToString(), reported);
    if (pid <= 0) {
      channel_->SendError(request_id, "Unable to resolve the real renderer process PID for this frame");
    } else {
      channel_->Send(Message{msg::kRecordsResult, request_id,
          BodyWriter().I32(1).I32(1).Str("pid").Str(std::to_string(pid)).Take()});
    }
    return true;
  }
  if (message_name == dommsg::kContextMenuInfo) {
    last_context_link_text_ = message->GetArgumentList()->GetString(0).ToString();
    return true;
  }
  if (message_name == dommsg::kDomLoaded) {
    channel_->SendEvent(msg::kFrameDocumentLoaded,
                        BodyWriter()
                            .Str(frame ? frame->GetIdentifier().ToString() : std::string())
                            .U8(frame && frame->IsMain() ? 1 : 0)
                            .Str(frame ? frame->GetURL().ToString() : std::string())
                            .Take());
    return true;
  }
  if (message_name == sandboxmsg::kProbeResult) {
    CefRefPtr<CefListValue> args = message->GetArgumentList();
    const uint32_t request_id =
        static_cast<uint32_t>(strtoul(args->GetString(0).ToString().c_str(), nullptr, 10));
    const int sandboxed = args->GetInt(2);
    BodyWriter writer;
    writer.I32(1).I32(4);
    writer.Str("pid").Str(std::to_string(args->GetInt(1)));
    writer.Str("sandboxed").Str(sandboxed < 0 ? "" : (sandboxed ? "1" : "0"));
    writer.Str("readable").Str(args->GetBool(3) ? "1" : "0");
    writer.Str("detail").Str(args->GetString(4).ToString());
    channel_->Send(Message{msg::kRecordsResult, request_id, writer.Take()});
    return true;
  }
  if (js_.OnProcessMessage(frame, message) || dom_.OnProcessMessage(frame, message)) {
    return true;
  }
  return HandleCaptureMessage(browser, frame, message);
}

// CEF expects logical pixels (DIP), not physical pixels. Physical resolution is determined by
// device_scale_factor in GetScreenInfo: CEF multiplies by it internally and delivers scaled pixels in OnPaint.
void BrowserClient::GetViewRect(CefRefPtr<CefBrowser> browser, CefRect& rect) {
  rect.Set(0, 0, logical_width_, logical_height_);
}

// Popup (e.g., <select> dropdown) positions are computed by Chromium in screen coordinates, so both
// methods below must be implemented. Because off-screen rendering has no native window, treat the viewport
// itself as the screen: view rect equals screen rect, and view coordinates equal screen coordinates.
//
// Omitting these does not merely offset the popup; Chromium refuses to create the popup widget at all
// without a valid root screen rect, and OnPopupShow is never invoked.
bool BrowserClient::GetRootScreenRect(CefRefPtr<CefBrowser> browser, CefRect& rect) {
  rect.Set(0, 0, logical_width_, logical_height_);
  return true;
}

bool BrowserClient::GetScreenPoint(CefRefPtr<CefBrowser> browser,
                                   int view_x,
                                   int view_y,
                                   int& screen_x,
                                   int& screen_y) {
  screen_x = view_x;
  screen_y = view_y;
  return true;
}

// Without overriding GetScreenInfo, device_scale_factor defaults to 1.0, causing blurry upscaled text
// on HiDPI/Retina displays. Reporting the actual scale factor instructs CEF to render at physical pixel
// resolution (e.g., 2560x1600 for a 1280x800 DIP viewport) for 1:1 pixel mapping.
bool BrowserClient::GetScreenInfo(CefRefPtr<CefBrowser> browser, CefScreenInfo& screen_info) {
  screen_info.device_scale_factor = float(scale_permille_) / 1000.0f;
  screen_info.depth = 32;
  screen_info.depth_per_component = 8;
  screen_info.is_monochrome = false;
  // Off-screen rendering has no physical monitor; treat the viewport itself (in DIP) as the screen.
  screen_info.rect = CefRect(0, 0, logical_width_, logical_height_);
  screen_info.available_rect = screen_info.rect;
  return true;
}

// Invoked when the text input caret moves or the IME composition string changes. character_bounds
// contains the bounding rectangle of each composition character in viewport DIP coordinates.
//
// Forwarding these bounds to Java (which converts them to screen coordinates for
// InputMethodRequests.getTextLocation) positions the OS IME candidate window next to the caret.
//
// character_bounds may be empty (e.g., when focusing an empty input field); Java falls back accordingly.
void BrowserClient::OnImeCompositionRangeChanged(CefRefPtr<CefBrowser> browser,
                                                 const CefRange& selected_range,
                                                 const RectList& character_bounds) {
  BodyWriter writer;
  writer.I32(int32_t(selected_range.from)).I32(int32_t(selected_range.to));
  writer.I32(int32_t(character_bounds.size()));
  for (const CefRect& rect : character_bounds) {
    writer.I32(rect.x).I32(rect.y).I32(rect.width).I32(rect.height);
  }
  if (trace_input_) {
    fprintf(stderr, "[vlxhost] %.3f IME composition range changed [%u,%u), %zu character rect(s)%s\n",
            MonotonicMillis(), selected_range.from, selected_range.to, character_bounds.size(),
            character_bounds.empty()
                ? ""
                : (" first=" + std::to_string(character_bounds[0].x) + "," +
                   std::to_string(character_bounds[0].y) + " " +
                   std::to_string(character_bounds[0].width) + "x" +
                   std::to_string(character_bounds[0].height)).c_str());
  }
  channel_->SendEvent(msg::kImeCompositionRange, writer.Take());
}

// Invoked when a popup widget (such as a <select> dropdown or date picker) is shown or hidden.
// CEF renders popups as a separate layer with independent frames, so Java receives its own pixel buffer,
// bounds, and visibility state.
//
// CEF typically calls OnPopupShow(true), then OnPopupSize, and finally OnPaint(PET_POPUP),
// so the Java side handles the intermediate state where the popup is marked visible before pixels arrive.
void BrowserClient::OnPopupShow(CefRefPtr<CefBrowser> browser, bool show) {
  popup_visible_ = show;
#if defined(__APPLE__)
  if (windowed_ && !show) surface_sender_.Send(kVlxSurfacePopupHidden, nullptr, 0, 0, 0, 0, scale_permille_);
#endif
  if (!show) {
    popup_rect_.Set(0, 0, 0, 0);
    // Release the shared memory region so the next popup allocates a fresh one.
    // Reusing the previous region would momentarily flash stale pixels from the old popup at the new
    // location before the first new frame arrives. Allocating a fresh region per user-opened popup
    // cleanly resets Java's frame state with negligible overhead.
    popup_writer_.Close();
    popup_region_.clear();
  }
  if (trace_input_) {
    fprintf(stderr, "[vlxhost] %.3f Popup %s\n", MonotonicMillis(), show ? "shown" : "hidden");
  }
  channel_->SendEvent(msg::kPopupShow, BodyWriter().U8(show ? 1 : 0).Take());
}

void BrowserClient::OnPopupSize(CefRefPtr<CefBrowser> browser, const CefRect& rect) {
  if (rect.width <= 0 || rect.height <= 0) {
    return;
  }
  // Preserve exact coordinates without clamping to the viewport; clamping would desynchronize
  // rendered popup visuals from CEF's internal hit-testing coordinates.
  popup_rect_ = rect;
  if (trace_input_) {
    fprintf(stderr, "[vlxhost] %.3f Popup bounds %d,%d %dx%d DIP\n", MonotonicMillis(),
            rect.x, rect.y, rect.width, rect.height);
  }
  if (!popup_region_.empty()) {
    SendPopupSize();   // Same shared memory region; only the popup position changed
  }
}

// Ensures the popup shared memory region matches the given physical pixel dimensions.
//
// Always size the buffer from OnPaint's exact pixel dimensions rather than multiplying OnPopupSize DIP
// bounds by the scale factor; a 1-pixel rounding mismatch would cause FrameWriter to drop every frame.
bool BrowserClient::EnsurePopupRegion(int physical_width, int physical_height) {
  if (!popup_region_.empty() && popup_writer_.width() == physical_width
      && popup_writer_.height() == physical_height) {
    return false;
  }
  std::string region = "popup-" + std::to_string(++popup_region_serial_) + ".shm";
  std::string error;
  if (!popup_writer_.Recreate(shm_directory_ + "/" + region, physical_width, physical_height,
                              &error)) {
    fprintf(stderr, "[vlxhost] Failed to create popup shared memory: %s\n", error.c_str());
    return false;
  }
  // Do not unlink the old file here; Java may still be reading it and will delete it after mapping the new one.
  popup_region_ = region;
  return true;
}

void BrowserClient::SendPopupSize() {
  channel_->SendEvent(msg::kPopupSize, BodyWriter()
                                           .Str(popup_region_)
                                           .I32(popup_writer_.width())
                                           .I32(popup_writer_.height())
                                           .I32(popup_rect_.x)
                                           .I32(popup_rect_.y)
                                           .I32(popup_rect_.width)
                                           .I32(popup_rect_.height)
                                           .Take());
}

void BrowserClient::OnPaint(CefRefPtr<CefBrowser> browser,
                            PaintElementType type,
                            const RectList& dirty_rects,
                            const void* buffer,
                            int width,
                            int height) {
  if (type == PET_POPUP) {
    if (EnsurePopupRegion(width, height)) {
      SendPopupSize();
    }
    if (trace_input_) {
      fprintf(stderr, "[vlxhost] %.3f Popup painted %dx%d px (bounds %dx%d DIP)\n",
              MonotonicMillis(), width, height, popup_rect_.width, popup_rect_.height);
    }
    popup_writer_.Write(buffer, width, height);
    return;
  }
  if (type != PET_VIEW) {
    return;
  }
  if (trace_input_) {
    fprintf(stderr, "[vlxhost] %.3f OnPaint %dx%d px\n", MonotonicMillis(), width, height);
  }
  frame_writer_->Write(buffer, width, height);
  ReleaseHeldInput();
}

void BrowserClient::HoldInputUntilPainted() {
  awaiting_first_paint_ = true;
  const uint64_t generation = ++paint_wait_generation_;
  // Hidden or static pages may not emit a new paint frame; wait at most 1 second.
  CefPostDelayedTask(TID_UI, base::BindOnce(&BrowserClient::ReleaseHeldInputAfterTimeout, this, generation), 1000);
}

void BrowserClient::ReleaseHeldInputAfterTimeout(uint64_t generation) {
  if (generation == paint_wait_generation_) ReleaseHeldInput();
}

void BrowserClient::ReleaseHeldInput() {
  if (!awaiting_first_paint_) return;
  awaiting_first_paint_ = false;
  std::vector<base::OnceClosure> held;
  held.swap(held_input_);
  if (trace_input_ && !held.empty()) {
    fprintf(stderr, "[vlxhost] %.3f First frame painted, flushing %zu held input(s)\n", MonotonicMillis(), held.size());
  }
  for (auto& task : held) std::move(task).Run();
}

#if defined(__APPLE__)
// In shared-texture mode CEF provides an IOSurface. When GPU handoff is enabled, blit it into the
// ring buffer on the GPU; optional debug dumping maps it read-only via IOSurfaceLock for verification.
void BrowserClient::OnAcceleratedPaint(CefRefPtr<CefBrowser> browser,
                                       PaintElementType type,
                                       const RectList& dirty_rects,
                                       const CefAcceleratedPaintInfo& info) {
  if (windowed_) {
    SendWindowedFrame(type, info);
    return;
  }
  if (type != PET_VIEW) {
    return;
  }
  accelerated_frames_++;
  ReleaseHeldInput();

  IOSurfaceRef surface = reinterpret_cast<IOSurfaceRef>(info.shared_texture_io_surface);
  if (!surface) {
    fprintf(stderr, "[vlxhost] Frame %d OnAcceleratedPaint arrived with a null IOSurface\n",
            accelerated_frames_);
    return;
  }

  const size_t width = IOSurfaceGetWidth(surface);
  const size_t height = IOSurfaceGetHeight(surface);
  const size_t stride = IOSurfaceGetBytesPerRow(surface);
  const OSType pixel_format = IOSurfaceGetPixelFormat(surface);

  if (gpu_handoff_enabled_) {
    std::string error;
    bool recreated = false;
    if (!gpu_ring_.EnsureSize(int(width), int(height), &recreated, &error)) {
      fprintf(stderr, "[vlxhost] Failed to initialize shared texture ring: %s\n", error.c_str());
      gpu_handoff_enabled_ = false;
    } else {
      if (recreated) {
        uint32_t ids[kGpuSurfaceRingSize];
        for (int i = 0; i < kGpuSurfaceRingSize; i++) {
          ids[i] = gpu_ring_.IdAt(i);
        }
        gpu_handoff_.PublishRing(int(width), int(height), ids, kGpuSurfaceRingSize);
        fprintf(stderr, "[vlxhost] Shared texture ring %dx%d, IOSurface IDs: %u %u %u\n",
                int(width), int(height), ids[0], ids[1], ids[2]);
      }
      const int index = gpu_ring_.CopyFrom(surface);
      if (index < 0) {
        fprintf(stderr, "[vlxhost] Failed to blit into shared texture ring\n");
      } else {
        gpu_handoff_.PublishFrame(index);
      }
    }
  }

  if (accelerated_frames_ <= 3 || trace_input_) {
    char fourcc[5] = {char((pixel_format >> 24) & 0xff), char((pixel_format >> 16) & 0xff),
                      char((pixel_format >> 8) & 0xff), char(pixel_format & 0xff), 0};
    fprintf(stderr,
            "[vlxhost] %.3f OnAcceleratedPaint frame %d IOSurface=%p %zux%zu stride=%zu "
            "pixel_format=%u(%s) cef_format=%d dirty_rects=%zu\n",
            MonotonicMillis(), accelerated_frames_, surface, width, height, stride,
            unsigned(pixel_format), fourcc, int(info.format), dirty_rects.size());
  }

  if (gpu_dump_dir_.empty() || gpu_dumped_ >= 3) {
    return;
  }

  // Verify whether IOSurfaceLock succeeds: GPU-private textures cannot be locked for CPU readback.
  IOReturn locked = IOSurfaceLock(surface, kIOSurfaceLockReadOnly, nullptr);
  if (locked != kIOReturnSuccess) {
    fprintf(stderr, "[vlxhost] IOSurfaceLock failed with status %d; texture is not CPU-readable\n",
            int(locked));
    gpu_dumped_ = 3;   // Avoid spamming the same error on every subsequent frame
    return;
  }
  const uint8_t* base = static_cast<const uint8_t*>(IOSurfaceGetBaseAddress(surface));
  if (base) {
    gpu_dumped_++;
    std::string stem = gpu_dump_dir_ + "/accel-" + std::to_string(gpu_dumped_);
    FILE* raw = fopen((stem + ".bin").c_str(), "wb");
    if (raw) {
      fwrite(base, 1, stride * height, raw);
      fclose(raw);
    }
    FILE* meta = fopen((stem + ".txt").c_str(), "w");
    if (meta) {
      fprintf(meta, "width=%zu\nheight=%zu\nstride=%zu\npixel_format=%u\n", width, height,
              stride, unsigned(pixel_format));
      fclose(meta);
    }
    fprintf(stderr, "[vlxhost] Frame %d dumped to disk: %s.bin\n", accelerated_frames_, stem.c_str());
  }
  IOSurfaceUnlock(surface, kIOSurfaceLockReadOnly, nullptr);
}

// Delivers a macOS windowed-mode frame: CEF reclaims its borrowed IOSurface once this callback returns,
// so copy it on the GPU into our own ring buffer (zero CPU readback) and send the ring slot's Mach port
// to Java. Skip copying when Java has not connected a surface receiver yet.
void BrowserClient::SendWindowedFrame(PaintElementType type, const CefAcceleratedPaintInfo& info) {
  if (type == PET_VIEW) {
    accelerated_frames_++;
    ReleaseHeldInput();
  }
  IOSurfaceRef surface = reinterpret_cast<IOSurfaceRef>(info.shared_texture_io_surface);
  if (!surface || !surface_sender_.connected()) return;
  GpuSurfaceRing& ring = type == PET_VIEW ? window_ring_ : popup_ring_;
  std::string error;
  bool recreated = false;
  if ((!ring.initialized() && !ring.Initialize(&error, false)) ||
      !ring.EnsureSize(int(IOSurfaceGetWidth(surface)), int(IOSurfaceGetHeight(surface)), &recreated, &error)) {
    fprintf(stderr, "[vlxhost] Failed to initialize windowed texture ring: %s\n", error.c_str());
    return;
  }
  const int index = ring.CopyFrom(surface);
  if (index < 0) return;
  // Convert popup origin from DIP to physical pixels; dimensions come directly from the texture.
  const double scale = scale_permille_ / 1000.0;
  const bool popup = type == PET_POPUP;
  surface_sender_.Send(popup ? kVlxSurfacePopup : kVlxSurfaceView, ring.SurfaceAt(index),
                       popup ? int(popup_rect_.x * scale + 0.5) : 0, popup ? int(popup_rect_.y * scale + 0.5) : 0,
                       ring.width(), ring.height(), scale_permille_);
}

bool BrowserClient::EnableGpuHandoff(const std::string& handoff_path, std::string* error) {
  if (!gpu_ring_.Initialize(error)) {
    return false;
  }
  if (!gpu_handoff_.Open(handoff_path, error)) {
    return false;
  }
  gpu_handoff_enabled_ = true;
  return true;
}
#endif  // defined(__APPLE__)

void BrowserClient::OnAfterCreated(CefRefPtr<CefBrowser> browser) {
  browser_ = browser;
  BrowserRegistry::Get().Add(browser->GetIdentifier(), scheme_service());
  // Register any injection scripts/styles configured before browser creation so new renderers pick them up.
  BrowserRegistry::Get().SetInject(browser->GetIdentifier(), JoinInject(inject_js_), JoinInject(inject_css_));
  net_.SetRequestContext(browser->GetHost()->GetRequestContext());
  cast_->SetRequestContext(browser->GetHost()->GetRequestContext());
  // Register the autofill suggestions handler on the profile's request context. It remains passive
  // by default until Java explicitly enables takeover (AUTOFILL op 15).
#if defined(VLX_CEF_PATCHED)
  CefAutofillSuggestions::SetHandler(browser->GetHost()->GetRequestContext(),
                                     autofill_suggestions_);
#endif
  // Apply startup preferences (DNS-over-HTTPS, proxy quick check) now that the request context exists.
  engine_.ApplyPreferences(browser->GetHost()->GetRequestContext());
  engine_.ApplyTimeZone(browser->GetHost());
  if (windowed_) {
    fprintf(stderr, "[vlxhost] Windowed browser created, window=%p, pending_parent=%lld\n", NativeWindowOf(browser),
            static_cast<long long>(pending_parent_));
  }
  // Windowed mode: if the Java component became ready before the browser, fulfill the pending attach now.
  if (windowed_ && pending_parent_ != 0) {
    AttachChildWindow(NativeWindowOf(browser), uint64_t(pending_parent_));
    pending_parent_ = 0;
  }
  channel_->SendEvent(msg::kBrowserCreated, {});
}

bool BrowserClient::DoClose(CefRefPtr<CefBrowser> browser) {
  if (!before_unload_close_requested_) {
    // Windowed mode: returning false on Windows causes CEF to send WM_CLOSE to the top-level ancestor,
    // which would close the host Java window (when attached) or the parking window (when detached).
    // Destroy only the browser's own child window instead; CEF will then invoke OnBeforeClose normally.
    // On Linux, CEF sends WM_DELETE_WINDOW only to the browser's own X11 window, so default handling works.
    if (windowed_ && WindowedCloseReachesTopLevel()) {
      fprintf(stderr, "[vlxhost] Closing windowed browser: destroying window %p\n", NativeWindowOf(browser));
      CefPostTask(TID_UI, base::BindOnce(&DestroyChildWindow, NativeWindowOf(browser)));
      return true;
    }
    return false;
  }
  before_unload_close_requested_ = false;
  channel_->SendEvent(msg::kHostExiting,
                     BodyWriter().Str("beforeunload-close-approved").Take());
  // The page approved closing. Wait for Java's SHUTDOWN command to avoid racing cleanup notifications.
  // Connection loss also enters DoShutdown and completes the forced CEF close lifecycle.
  return true;
}

void BrowserClient::OnBeforeClose(CefRefPtr<CefBrowser> browser) {
  if (windowed_) fprintf(stderr, "[vlxhost] Windowed browser closed (OnBeforeClose)\n");
  // Closed by the page itself (e.g., window.close() in a popup) rather than requested by Java.
  // In shared-engine mode the host process stays alive, so explicitly notify Java to finalize this browser.
  if (!shutdown_requested_) {
    channel_->SendEvent(msg::kHostExiting, BodyWriter().Str("closed-by-page").Take());
  }
  reply_owner_.Revoke();
  js_dialogs_->OnResetDialogState(browser);
  CancelFileDialogs(2);
  CancelMenus(3);
  autofill_suggestions_->ResetForBrowser(browser->GetIdentifier());
  net_.SetRequestContext(nullptr);
  // Unregister the autofill suggestions handler so the engine does not retain a callback to a closed browser.
#if defined(VLX_CEF_PATCHED)
  CefAutofillSuggestions::SetHandler(browser->GetHost()->GetRequestContext(),
                                     nullptr);
#endif
  browser_ = nullptr;
  // Multiple browsers may coexist in one host process; quit the message loop only after the last one closes.
  if (BrowserRegistry::Get().RemoveAndShouldQuit(browser->GetIdentifier())) {
    CefQuitMessageLoop();
  }
}

void BrowserClient::OnLoadStart(CefRefPtr<CefBrowser> browser,
                                CefRefPtr<CefFrame> frame,
                                TransitionType transition_type) {
  // InjectCssCallback: once a new document commits, ask Java for custom CSS and adopt it inside a
  // cascade @layer so unlayered page styles always take precedence, matching user-stylesheet semantics.
  if (inject_css_hook_) {
    const std::string css = AskInjectCss(frame);
    if (!css.empty()) {
      std::string literal = "\"";
      for (char c : css) {
        switch (c) {
          case '\\': literal += "\\\\"; break;
          case '"': literal += "\\\""; break;
          case '\n': literal += "\\n"; break;
          case '\r': literal += "\\r"; break;
          case '<': literal += "\\u003c"; break;
          default: literal += c;
        }
      }
      literal += "\"";
      frame->ExecuteJavaScript(
          "(function(css){var s=new CSSStyleSheet();s.replaceSync('@layer vlx-injected-css{'+css+'}');"
          "document.adoptedStyleSheets=document.adoptedStyleSheets.concat([s]);})(" + literal + ");",
          frame->GetURL(), 0);
    }
  }
  if (frame->IsMain()) {
    navigation_pending_ = false;
    is_loading_ = true;
    HoldInputUntilPainted();
  }
  channel_->SendEvent(msg::kLoadStart, BodyWriter()
                                           .Str(frame->GetURL().ToString())
                                           .Str(frame->GetIdentifier().ToString())
                                           .U8(frame->IsMain() ? 1 : 0)
                                           .Str(frame->GetName().ToString())
                                           .Take());
}

void BrowserClient::OnLoadEnd(CefRefPtr<CefBrowser> browser,
                              CefRefPtr<CefFrame> frame,
                              int http_status_code) {
  const std::string url = frame->GetURL().ToString();
  if (frame->IsMain()) {
    is_loading_ = false;
    last_main_url_ = url;
  }
  channel_->SendEvent(msg::kLoadEnd, BodyWriter()
                                         .Str(url)
                                         .I32(http_status_code)
                                         .Str(frame->GetIdentifier().ToString())
                                         .U8(frame->IsMain() ? 1 : 0)
                                         .Str(frame->GetName().ToString())
                                         .Take());
  // Navigation completes here: committed and not same-document.
  channel_->SendEvent(msg::kNavigationFinished, BodyWriter()
                                                    .Str(url)
                                                    .Str(frame->GetIdentifier().ToString())
                                                    .U8(frame->IsMain() ? 1 : 0)
                                                    .U8(0)
                                                    .U8(0)
                                                    .U8(frame->IsMain() && last_navigation_redirect_ ? 1 : 0)
                                                    .U8(1)
                                                    .I32(0)
                                                    .Take());
  if (frame->IsMain() && navigation_wait_started_ && SameNavigationUrl(url, navigation_wait_url_)) {
    navigation_wait_loaded_ = true;
  }
}

// Loading state changed. More comprehensive than OnLoadStart/OnLoadEnd because it also fires on
// failed or canceled navigations, making it authoritative for navigation UI state.
// Includes can_go_back and can_go_forward so Java does not need an extra round-trip.
void BrowserClient::OnLoadingStateChange(CefRefPtr<CefBrowser> browser,
                                         bool is_loading,
                                         bool can_go_back,
                                         bool can_go_forward) {
  channel_->SendEvent(msg::kLoadingState, BodyWriter()
                                              .U8(is_loading ? 1 : 0)
                                              .U8(can_go_back ? 1 : 0)
                                              .U8(can_go_forward ? 1 : 0)
                                              .Take());
  if (!is_loading && navigation_wait_request_ && navigation_wait_loaded_) {
    FinishNavigationWait("");
  }
}

// Load failed (DNS failure, connection refused, aborted, etc.). error_code is a negative Chromium
// network error from net_error_list.h, and error_text is its symbolic name (e.g., ERR_NAME_NOT_RESOLVED).
void BrowserClient::OnLoadError(CefRefPtr<CefBrowser> browser,
                                CefRefPtr<CefFrame> frame,
                                ErrorCode error_code,
                                const CefString& error_text,
                                const CefString& failed_url) {
  channel_->SendEvent(msg::kLoadError, BodyWriter()
                                           .Str(failed_url.ToString())
                                           .I32(int32_t(error_code))
                                           .Str(error_text.ToString())
                                           .Str(frame->GetIdentifier().ToString())
                                           .U8(frame->IsMain() ? 1 : 0)
                                           .Str(frame->GetName().ToString())
                                           .Take());
  if (frame->IsMain()) {
    navigation_pending_ = false;
    is_loading_ = false;
    channel_->SendEvent(msg::kNavigationFinished, BodyWriter()
        .Str(failed_url.ToString()).Str(frame->GetIdentifier().ToString())
        .U8(1).U8(0).U8(0).U8(last_navigation_redirect_ ? 1 : 0).U8(0).I32(int32_t(error_code)).Take());
    if (navigation_wait_started_ && SameNavigationUrl(failed_url.ToString(), navigation_wait_url_)) {
      FinishNavigationWait("Navigation failed: " + error_text.ToString() + " (" + std::to_string(int(error_code)) + ")");
    }
  }
}

// Main-frame URL change for the address bar. May fire multiple times per navigation (redirects);
// subframe address changes are ignored.
void BrowserClient::OnAddressChange(CefRefPtr<CefBrowser> browser,
                                    CefRefPtr<CefFrame> frame,
                                    const CefString& url) {
  if (!frame->IsMain()) {
    return;
  }
  const std::string text = url.ToString();
  // Address changed with no pending navigation or active load: same-document navigation (pushState or fragment change).
  if (!navigation_pending_ && !is_loading_ && !last_main_url_.empty() && text != last_main_url_) {
    const std::string base_new = text.substr(0, text.find('#'));
    const std::string base_old = last_main_url_.substr(0, last_main_url_.find('#'));
    const bool fragment = base_new == base_old;
    const std::string frame_id = frame->GetIdentifier().ToString();
    channel_->SendEvent(msg::kNavigationStarted,
                        BodyWriter().Str(text).Str(frame_id).U8(1).U8(1).U8(0).U8(0).Take());
    channel_->SendEvent(msg::kNavigationFinished,
                        BodyWriter().Str(text).Str(frame_id).U8(1).U8(1).U8(fragment ? 1 : 0).U8(0).U8(1).I32(0).Take());
  }
  const bool completes_navigation_wait = navigation_wait_request_ && !is_loading_ && SameNavigationUrl(text, navigation_wait_url_) &&
      text != last_main_url_ && text.find('#') != std::string::npos &&
      text.substr(0, text.find('#')) == last_main_url_.substr(0, last_main_url_.find('#'));
  last_main_url_ = text;
  channel_->SendEvent(msg::kAddressChange, BodyWriter().Str(text).Take());
  if (completes_navigation_wait) FinishNavigationWait("");
  // Re-apply the configured zoom level for the new origin; CEF resets SetZoomLevel across navigations.
  ApplyZoomForCurrentUrl();
}

void BrowserClient::OnTitleChange(CefRefPtr<CefBrowser> browser, const CefString& title) {
  channel_->SendEvent(msg::kTitleChange, BodyWriter().Str(title.ToString()).Take());
}

// Forwards console.log / warn / error messages from the page.
// Returns false so CEF continues writing them to its native log as well.
bool BrowserClient::OnConsoleMessage(CefRefPtr<CefBrowser> browser,
                                     cef_log_severity_t level,
                                     const CefString& message,
                                     const CefString& source,
                                     int line) {
  channel_->SendEvent(msg::kConsoleMessage, BodyWriter()
                                                .I32(int32_t(level))
                                                .Str(message.ToString())
                                                .Str(source.ToString())
                                                .I32(line)
                                                .Take());
  return false;
}

// Status bar text (link URL on hover, empty string when pointer leaves).
void BrowserClient::OnStatusMessage(CefRefPtr<CefBrowser> browser, const CefString& value) {
  channel_->SendEvent(msg::kStatusMessage, BodyWriter().Str(value.ToString()).Take());
}

// Loading progress from 0.0 to 1.0.
void BrowserClient::OnLoadingProgressChange(CefRefPtr<CefBrowser> browser, double progress) {
  channel_->SendEvent(msg::kLoadProgress, BodyWriter().F64(progress).Take());
}

// Page-declared favicon URLs changed.
// Record the first URL without downloading eagerly; Java fetches the icon on demand.
void BrowserClient::OnFaviconURLChange(CefRefPtr<CefBrowser> browser,
                                       const std::vector<CefString>& icon_urls) {
  favicon_url_ = icon_urls.empty() ? std::string() : icon_urls.front().ToString();
  BodyWriter writer;
  writer.I32(int32_t(icon_urls.size()));
  for (const CefString& url : icon_urls) {
    writer.Str(url.ToString());
  }
  channel_->SendEvent(msg::kFaviconChanged, writer.Take());
}

// Cursor shape change. CEF reports a cursor type enum mapped on the Java side; CT_CUSTOM falls back
// to the default arrow. Returns true to indicate we handled cursor updates in off-screen mode.
bool BrowserClient::OnCursorChange(CefRefPtr<CefBrowser> browser,
                                   CefCursorHandle cursor,
                                   cef_cursor_type_t type,
                                   const CefCursorInfo& custom_cursor_info) {
  channel_->SendEvent(msg::kCursorChange, BodyWriter().I32(int32_t(type)).Take());
  return true;
}

// Content inside the page entered or exited fullscreen (e.g., video player button or Element.requestFullscreen).
// Off-screen rendering has no native window to maximize automatically; notify Java so the embedding application
// can resize its container window if desired, while viewport dimensions remain governed by Java resize negotiation.
void BrowserClient::OnFullscreenModeChange(CefRefPtr<CefBrowser> browser, bool fullscreen) {
  fullscreen_ = fullscreen;
  channel_->SendEvent(msg::kFullscreenChanged,
                      BodyWriter().U8(fullscreen ? 1 : 0).Take());
}

// Find-in-page result. May fire multiple times per query with incremental counts until finalUpdate is true.
void BrowserClient::OnFindResult(CefRefPtr<CefBrowser> browser,
                                 int identifier,
                                 int count,
                                 const CefRect& selectionRect,
                                 int activeMatchOrdinal,
                                 bool finalUpdate) {
  channel_->SendEvent(msg::kFindResult, BodyWriter()
                                           .I32(identifier)
                                           .I32(count)
                                           .I32(activeMatchOrdinal)
                                           .U8(finalUpdate ? 1 : 0)
                                           .I32(selectionRect.x)
                                           .I32(selectionRect.y)
                                           .I32(selectionRect.width)
                                           .I32(selectionRect.height)
                                           .Take());
}

// Page requested camera, microphone, or desktop capture via getUserMedia / getDisplayMedia.
// Returning false uses CEF's default Alloy behavior (deny immediately so the page receives a rejected Promise).
bool BrowserClient::OnRequestMediaAccessPermission(
    CefRefPtr<CefBrowser> browser,
    CefRefPtr<CefFrame> frame,
    const CefString& requesting_origin,
    uint32_t requested_permissions,
    CefRefPtr<CefMediaAccessCallback> callback) {
  const bool desktop_capture =
      (requested_permissions & (CEF_MEDIA_PERMISSION_DESKTOP_VIDEO_CAPTURE |
                                CEF_MEDIA_PERMISSION_DESKTOP_AUDIO_CAPTURE)) != 0;
  // On macOS, desktop capture also requires OS-level Screen Recording permission; log its status for diagnostics.
  if (desktop_capture) {
    fprintf(stderr, "[vlxhost] Page requested screen capture. OS screen recording permission: %s\n",
            HasScreenCaptureAccess() ? "granted" : "not granted");
  }
  // If the caller just approved a source in the screen-capture callback, grant the follow-up desktop
  // media permission automatically instead of prompting twice for the same user action.
  if (desktop_capture && capture_.HasApprovedRequest()) {
    callback->Continue(requested_permissions);
    return true;
  }
  if (!permission_handled_) {
    return false;
  }
  const int64_t id = next_permission_id_++;
  media_permissions_[id] = callback;
  const std::string frame_id = frame ? frame->GetIdentifier().ToString()
                                     : FrameIdForOrigin(browser, requesting_origin.ToString());
  channel_->SendEvent(msg::kPermissionRequest, BodyWriter()
                                                  .I64(id)
                                                  .U8(0)  // 0 = media access
                                                  .Str(requesting_origin.ToString())
                                                  .I32(int32_t(requested_permissions))
                                                  .Str(frame_id)
                                                  .U8(IsMainFrameId(browser, frame_id) ? 1 : 0)
                                                  .Take());
  return true;
}

// Prompt-based permissions such as notifications or geolocation.
bool BrowserClient::OnShowPermissionPrompt(CefRefPtr<CefBrowser> browser,
                                           uint64_t prompt_id,
                                           const CefString& requesting_origin,
                                           uint32_t requested_permissions,
                                           CefRefPtr<CefPermissionPromptCallback> callback) {
  if (!permission_handled_) {
    return false;
  }
  const int64_t id = next_permission_id_++;
  prompt_permissions_[id] = callback;
  prompt_id_map_[prompt_id] = id;
  const std::string frame_id = FrameIdForOrigin(browser, requesting_origin.ToString());
  channel_->SendEvent(msg::kPermissionRequest, BodyWriter()
                                                  .I64(id)
                                                  .U8(1)  // 1 = permission prompt
                                                  .Str(requesting_origin.ToString())
                                                  .I32(int32_t(requested_permissions))
                                                  .Str(frame_id)
                                                  .U8(IsMainFrameId(browser, frame_id) ? 1 : 0)
                                                  .Take());
  return true;
}

// Permission prompt dismissed before our reply arrived (navigation or browser close).
// Drop the pending callback so a late Java response will not invoke Continue on an invalidated callback.
void BrowserClient::OnDismissPermissionPrompt(CefRefPtr<CefBrowser> browser,
                                              uint64_t prompt_id,
                                              cef_permission_request_result_t result) {
  auto mapped = prompt_id_map_.find(prompt_id);
  if (mapped == prompt_id_map_.end()) {
    return;
  }
  prompt_permissions_.erase(mapped->second);
  channel_->SendEvent(msg::kCallbackInvalidated, BodyWriter().U8(2).I64(mapped->second).Take());
  prompt_id_map_.erase(mapped);
}

// Context menu preparation. Sends context menu parameters to Java so the application can render a custom menu.
// Clearing the model when menu_model_provided_ is false suppresses CEF's built-in native context menu.
void BrowserClient::OnBeforeContextMenu(CefRefPtr<CefBrowser> browser,
                                        CefRefPtr<CefFrame> frame,
                                        CefRefPtr<CefContextMenuParams> params,
                                        CefRefPtr<CefMenuModel> model) {
  // Extract the localized "Add to dictionary" label before potentially clearing the model.
  std::string add_to_dictionary;
  if (model && model->GetIndexOf(MENU_ID_ADD_TO_DICTIONARY) >= 0) {
    add_to_dictionary = model->GetLabel(MENU_ID_ADD_TO_DICTIONARY).ToString();
  }
  if (!menu_model_provided_) {
    model->Clear();
  }
  // Misspelled word and dictionary suggestions are provided by CEF for spellcheck context menu integration.
  BodyWriter body;
  body.I32(params->GetXCoord())
      .I32(params->GetYCoord())
      .I32(int32_t(params->GetTypeFlags()))
      .Str(params->GetLinkUrl().ToString())
      .Str(params->GetSourceUrl().ToString())
      .Str(params->GetPageUrl().ToString())
      .Str(params->GetFrameUrl().ToString())
      .Str(params->GetSelectionText().ToString())
      .Str(params->GetTitleText().ToString())
      .I32(int32_t(params->GetMediaType()))
      .I32(int32_t(params->GetMediaStateFlags()))
      .I32(int32_t(params->GetEditStateFlags()))
      .U8(params->IsEditable() ? 1 : 0)
      .U8(params->HasImageContents() ? 1 : 0)
      .Str(params->GetMisspelledWord().ToString());
  std::vector<CefString> suggestions;
  params->GetDictionarySuggestions(suggestions);
#if defined(__APPLE__)
  // On macOS CEF does not pre-populate dictionary suggestions (Chromium queries NSSpellChecker lazily when building the menu).
  if (suggestions.empty() && !params->GetMisspelledWord().empty()) {
    for (const std::string& guess : SpellingGuesses(params->GetMisspelledWord().ToString(), 5)) {
      suggestions.push_back(guess);
    }
  }
#endif
  body.I32(int32_t(suggestions.size()));
  for (const CefString& suggestion : suggestions) {
    body.Str(suggestion.ToString());
  }
  // Extended fields: frame ID, isMain, frame charset, link text under pointer, and "Add to dictionary" label.
  body.Str(frame ? frame->GetIdentifier().ToString() : std::string())
      .U8(frame && frame->IsMain() ? 1 : 0)
      .Str(params->GetFrameCharset().ToString())
      .Str(last_context_link_text_)
      .Str(add_to_dictionary);
  last_context_link_text_.clear();
  channel_->SendEvent(msg::kContextMenu, body.Take());
}

// Custom context menu display path.
// Returning true tells CEF that we render the menu ourselves; Java sends back MENU_RESULT with the
// chosen command ID, and we invoke Continue so CEF executes built-in commands (Back, Copy, View Source, etc.)
// even in off-screen mode where CEF cannot display a native menu window.
bool BrowserClient::RunContextMenu(CefRefPtr<CefBrowser> browser,
                                   CefRefPtr<CefFrame> frame,
                                   CefRefPtr<CefContextMenuParams> params,
                                   CefRefPtr<CefMenuModel> model,
                                   CefRefPtr<CefRunContextMenuCallback> callback) {
  if (!menu_model_provided_) return false;
  CancelMenus(5);
  if (next_menu_id_ == INT64_MAX) {
    callback->Cancel();
    return true;
  }
  const int64_t id = next_menu_id_++;
  BodyWriter writer;
  writer.I64(id);
  std::set<int> selectable_commands;
  size_t remaining = 4096;
  if (!WriteMenuModel(writer, model, selectable_commands, remaining)) {
    callback->Cancel();
    return true;
  }
  // Coordinates from the same CEF request in RenderView logical (DIP) coordinates.
  writer.I64(menu_generation_).I32(params->GetXCoord()).I32(params->GetYCoord());
  pending_menus_.emplace(id, PendingMenu{callback, menu_generation_, frame ? frame->GetIdentifier().ToString() : std::string(),
                                        std::move(selectable_commands)});
  channel_->SendEvent(msg::kContextMenuModel, writer.Take());
  CefPostDelayedTask(TID_UI, base::BindOnce(&BrowserClient::ExpireMenu, this, id), menu_timeout_ms_);
  return true;
}

void BrowserClient::OnContextMenuDismissed(CefRefPtr<CefBrowser> browser,
                                           CefRefPtr<CefFrame> frame) {
  // CEF has already finished the menu request; notify Java to dismiss its UI without re-invoking the callback.
  auto menus = std::move(pending_menus_);
  pending_menus_.clear();
  for (const auto& [id, menu] : menus) {
    // When CEF cancels synchronously, Cancel() -> Continue() re-enters this callback and accesses
    // callback_ after returning, so do not drop the last reference while still on CEF's call stack.
    dismissed_menu_callbacks_.push_back(menu.callback);
    channel_->SendEvent(msg::kContextMenuClosed,
        BodyWriter().I64(id).I64(menu.generation).U8(0).Take());
  }
  if (!menus.empty()) {
    // Retained by BrowserClient until destruction if task posting fails; never released inside CEF's stack frame.
    CefPostTask(TID_UI, base::BindOnce(&BrowserClient::ReleaseDismissedMenus, this));
  }
}

void BrowserClient::ReleaseDismissedMenus() {
  dismissed_menu_callbacks_.clear();
}

// Handles <input type="file"> dialogs. Returning true delegates dialog presentation to Java;
// the callback is stored on the UI thread until DoFileDialogResult invokes Continue or Cancel.
bool BrowserClient::OnFileDialog(CefRefPtr<CefBrowser> browser,
                                 FileDialogMode mode,
                                 const CefString& title,
                                 const CefString& default_file_path,
                                 const std::vector<CefString>& accept_filters,
                                 const std::vector<CefString>& accept_extensions,
                                 const std::vector<CefString>& accept_descriptions,
                                 CefRefPtr<CefFileDialogCallback> callback) {
  const int64_t id = next_file_dialog_id_++;
  file_dialogs_.emplace(id, PendingFileDialog{callback, mode});
  // Capture the timeout at creation time so subsequent config changes only affect future dialogs.
  CefPostDelayedTask(TID_UI, base::BindOnce(&BrowserClient::ExpireFileDialog, this, id),
                     file_dialog_timeout_ms_);

  BodyWriter writer;
  writer.I64(id).I32(int32_t(mode)).Str(title.ToString()).Str(default_file_path.ToString());
  writer.I32(int32_t(accept_filters.size()));
  for (size_t i = 0; i < accept_filters.size(); i++) {
    writer.Str(accept_filters[i].ToString());
    writer.Str(i < accept_extensions.size() ? accept_extensions[i].ToString() : std::string());
    writer.Str(i < accept_descriptions.size() ? accept_descriptions[i].ToString() : std::string());
  }
  channel_->SendEvent(msg::kFileDialog, writer.Take());
  return true;
}

bool IsMainFrameId(CefRefPtr<CefBrowser> browser, const std::string& frame_id) {
  CefRefPtr<CefFrame> main = browser ? browser->GetMainFrame() : nullptr;
  return main && !frame_id.empty() && main->GetIdentifier().ToString() == frame_id;
}

std::string FrameIdForOrigin(CefRefPtr<CefBrowser> browser, const std::string& origin) {
  CefRefPtr<CefFrame> main = browser ? browser->GetMainFrame() : nullptr;
  if (!main) {
    return std::string();
  }
  std::string wanted = origin;
  while (!wanted.empty() && wanted.back() == '/') {
    wanted.pop_back();
  }
  if (OriginOf(main->GetURL().ToString()) == wanted) {
    return main->GetIdentifier().ToString();
  }
  // Permission prompts only provide an origin without a CefFrame; match the first subframe with that origin.
  std::vector<CefString> ids;
  browser->GetFrameIdentifiers(ids);
  for (const CefString& id : ids) {
    CefRefPtr<CefFrame> frame = browser->GetFrameByIdentifier(id);
    if (frame && OriginOf(frame->GetURL().ToString()) == wanted) {
      return id.ToString();
    }
  }
  return std::string();
}

std::string BrowserClient::JoinInject(const std::vector<std::string>& items) const {
  std::string joined;
  for (const std::string& item : items) {
    if (!joined.empty()) {
      joined += ",";
    }
    joined += CefBase64Encode(item.data(), item.size()).ToString();
  }
  return joined;
}

void BrowserClient::AppendInjectSwitches(CefRefPtr<CefCommandLine> command_line) {
  // Pass per-browser injection configs on the renderer command line so each renderer selects its browser's entry.
  std::string all = BrowserRegistry::Get().InjectSwitch();
  if (!all.empty()) {
    command_line->AppendSwitchWithValue("vlx-inject-browsers", all);
  }
}

void BrowserClient::DoInjectConfig(std::vector<std::string> js,
                                   std::vector<std::string> css,
                                   uint32_t request_id) {
  inject_js_ = std::move(js);
  inject_css_ = std::move(css);
  if (browser_) {
    BrowserRegistry::Get().SetInject(browser_->GetIdentifier(), JoinInject(inject_js_), JoinInject(inject_css_));
  }
  inject_configured_ = true;
  // Complete any pending ACK wait from an older config superseded by this update.
  FinishInjectConfig(inject_generation_);
  const int64_t generation = ++inject_generation_;
  // Notify already-running renderers across all frames (cross-site subframes live in separate processes;
  // newly spawned renderers read the command-line switch).
  int sent = 0;
  if (browser_) {
    std::vector<CefString> frame_ids;
    browser_->GetFrameIdentifiers(frame_ids);
    for (const CefString& id : frame_ids) {
      CefRefPtr<CefFrame> frame = browser_->GetFrameByIdentifier(id);
      if (frame && frame->IsValid()) {
        SendInjectUpdate(frame, generation);
        sent++;
      }
    }
  }
  // Wait for renderer ACKs before replying to Java so an immediately following navigation cannot race ahead
  // of the injection update IPC. Unattached frames will not reply, so bound the wait to 1 second.
  if (sent == 0) {
    channel_->SendOk(request_id);
    return;
  }
  inject_pending_request_ = request_id;
  inject_pending_acks_ = sent;
  CefPostDelayedTask(TID_UI, base::BindOnce(&BrowserClient::FinishInjectConfig, this, generation), 1000);
}

void BrowserClient::FinishInjectConfig(int64_t generation) {
  if (generation != inject_generation_ || inject_pending_acks_ <= 0) return;
  inject_pending_acks_ = 0;
  channel_->SendOk(inject_pending_request_);
}

// Messages queued to an unattached frame are lost if that frame is replaced before attaching (e.g., when
// the initial blank document commits into a renderer started prior to config registration). Re-send on
// every OnFrameAttached. When generation != 0, the renderer replies with vlx.inject.ack.
void BrowserClient::SendInjectUpdate(CefRefPtr<CefFrame> frame, int64_t generation) {
  if (!frame) return;
  CefRefPtr<CefProcessMessage> message = CefProcessMessage::Create("vlx.inject.update");
  message->GetArgumentList()->SetString(0, JoinInject(inject_js_));
  message->GetArgumentList()->SetString(1, JoinInject(inject_css_));
  message->GetArgumentList()->SetString(2, std::to_string(generation));
  frame->SendProcessMessage(PID_RENDERER, message);
}

bool BrowserClient::OnBeforeBrowse(CefRefPtr<CefBrowser> browser,
                                   CefRefPtr<CefFrame> frame,
                                   CefRefPtr<CefRequest> request,
                                   bool user_gesture,
                                   bool is_redirect) {
  const std::string url = request ? request->GetURL().ToString() : std::string();
  // StartNavigationCallback: consult Java first; cancel navigation without firing NavigationStarted if ignored (5s timeout defaults to proceed).
  if (start_navigation_hook_) {
    const bool main = frame && frame->IsMain();
    const bool start = AskJava(msg::kStartNavigationRequest, [&](BodyWriter& body) {
      body.Str(url).U8(main ? 1 : 0).U8(is_redirect ? 1 : 0);
    }, true);
    if (!start) {
      if (main && navigation_wait_request_ && !navigation_wait_started_ && SameNavigationUrl(url, navigation_wait_url_)) {
        FinishNavigationWait("Navigation ignored by StartNavigationCallback");
      }
      return true;
    }
  }
  if (frame) CancelMenusForFrame(frame->GetIdentifier().ToString(), 1);
  if (frame && frame->IsMain()) {
    autofill_suggestions_->ResetForBrowser(browser->GetIdentifier());
    CancelFileDialogs(0);
    if (menu_generation_ < INT64_MAX) ++menu_generation_;
    else menu_model_provided_ = false;
    if (navigation_wait_request_) {
      if (!navigation_wait_started_ && SameNavigationUrl(url, navigation_wait_url_)) {
        navigation_wait_started_ = true;
      } else if (navigation_wait_started_ && is_redirect) {
        navigation_wait_url_ = url;
      } else if (navigation_wait_started_ && !SameNavigationUrl(url, navigation_wait_url_)) {
        FinishNavigationWait("Navigation superseded by another main-frame navigation");
      }
    }
    navigation_pending_ = true;
    last_navigation_redirect_ = is_redirect;
    pending_main_url_ = url;
  }
  channel_->SendEvent(msg::kNavigationStarted,
                      BodyWriter()
                          .Str(url)
                          .Str(frame ? frame->GetIdentifier().ToString() : std::string())
                          .U8(frame && frame->IsMain() ? 1 : 0)
                          .U8(0)
                          .U8(is_redirect ? 1 : 0)
                          .U8(user_gesture ? 1 : 0)
                          .Take());
  return false;
}

void BrowserClient::OnMediaAccessChange(CefRefPtr<CefBrowser> browser,
                                        bool has_video_access,
                                        bool has_audio_access) {
  channel_->SendEvent(msg::kMediaAccess,
                      BodyWriter().U8(has_video_access ? 1 : 0).U8(has_audio_access ? 1 : 0).Take());
}

bool BrowserClient::OnContentsBoundsChange(CefRefPtr<CefBrowser> browser,
                                           const CefRect& new_bounds) {
  channel_->SendEvent(msg::kContentsBounds, BodyWriter()
                                                .I32(new_bounds.x)
                                                .I32(new_bounds.y)
                                                .I32(new_bounds.width)
                                                .I32(new_bounds.height)
                                                .Take());
  return false;
}

// Handles target="_blank" links and window.open() calls.
// Depending on PopupPolicy, creates a native engine popup, navigates in place (posted asynchronously to TID_UI),
// or blocks the popup while emitting OPEN_URL so the caller can decide how to handle it.
bool BrowserClient::OnBeforePopup(CefRefPtr<CefBrowser> browser,
                                  CefRefPtr<CefFrame> frame,
                                  int popup_id,
                                  const CefString& target_url,
                                  const CefString& target_frame_name,
                                  CefLifeSpanHandler::WindowOpenDisposition target_disposition,
                                  bool user_gesture,
                                  const CefPopupFeatures& popup_features,
                                  CefWindowInfo& window_info,
                                  CefRefPtr<CefClient>& client,
                                  CefBrowserSettings& settings,
                                  CefRefPtr<CefDictionaryValue>& extra_info,
                                  bool* no_javascript_access) {
  const std::string url = target_url.ToString();
  if (popup_policy_ == PopupPolicy::kCreate && popup_factory_) {
    return !CreateRealPopup(url, target_frame_name.ToString(), popup_features, window_info, client);
  }
  const bool navigate = popup_policy_ == PopupPolicy::kNavigateInPlace && !url.empty();
  channel_->SendEvent(msg::kOpenUrl, BodyWriter()
                                         .Str(url)
                                         .Str(target_frame_name.ToString())
                                         .I32(int32_t(target_disposition))
                                         .U8(user_gesture ? 1 : 0)
                                         .U8(navigate ? 1 : 0)
                                         // Window bounds requested by window.open(); unset fields have flag 0
                                         .I32(popup_features.x).U8(popup_features.xSet ? 1 : 0)
                                         .I32(popup_features.y).U8(popup_features.ySet ? 1 : 0)
                                         .I32(popup_features.width).U8(popup_features.widthSet ? 1 : 0)
                                         .I32(popup_features.height).U8(popup_features.heightSet ? 1 : 0)
                                         .Take());
  if (navigate) {
    CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoOpenUrl, this, url));
  }
  return true;
}

// Synchronous Java callback helper (waits up to 5 seconds on the UI thread; Java callbacks must respond promptly).
bool BrowserClient::AskJava(uint16_t event_type, const std::function<void(BodyWriter&)>& fill, bool on_timeout) {
  int64_t request;
  auto decision = std::make_shared<std::promise<bool>>();
  std::future<bool> answer = decision->get_future();
  {
    std::lock_guard<std::mutex> lock(popup_mutex_);
    request = next_popup_request_++;
    popup_waits_[request] = decision;
  }
  last_ask_request_ = request;
  BodyWriter body;
  body.I64(request);
  fill(body);
  channel_->SendEvent(event_type, body.Take());
  const bool answered = answer.wait_for(std::chrono::seconds(5)) == std::future_status::ready;
  {
    std::lock_guard<std::mutex> lock(popup_mutex_);
    popup_waits_.erase(request);
  }
  return answered ? answer.get() : on_timeout;
}

bool BrowserClient::CreateRealPopup(const std::string& url,
                                    const std::string& name,
                                    const CefPopupFeatures& features,
                                    CefWindowInfo& window_info,
                                    CefRefPtr<CefClient>& client) {
  int64_t request = 0;
  const bool create = AskJava(msg::kPopupRequest, [&](BodyWriter& body) { body.Str(url).Str(name); }, false);
  if (!create) return false;

  const int width = features.widthSet && features.width > 0 ? features.width : logical_width_;
  const int height = features.heightSet && features.height > 0 ? features.height : logical_height_;
  PopupSlot slot;
  std::string error;
  if (!popup_factory_(width, height, scale_permille_, &slot, &error)) {
    fprintf(stderr, "[vlxhost] Failed to create popup: %s\n", error.c_str());
    return false;
  }
  window_info.SetAsWindowless(kNullWindowHandle);
  window_info.shared_texture_enabled = 0;
  client = slot.client;
  request = last_ask_request_;
  channel_->SendEvent(msg::kPopupCreated, BodyWriter()
                                              .I64(request)
                                              .Str(slot.instance_id)
                                              .Str(slot.shm_path)
                                              .Str(slot.socket_path)
                                              .I32(width)
                                              .I32(height)
                                              .I32(features.xSet ? features.x : 0)
                                              .I32(features.ySet ? features.y : 0)
                                              .Take());
  return true;
}

// Handles macOS Cmd+A/C/V/X/Z editing shortcuts that Chromium does not bind directly in Blink on macOS.
//
// On Windows/Linux, Blink's editing command table handles Ctrl+C directly. On macOS, Chromium expects
// these shortcuts to travel through the AppKit responder chain (Edit menu / NSResponder doCommandBySelector),
// which does not exist in windowless off-screen rendering. Handling them in OnKeyEvent (after the page gets
// first chance to preventDefault, unlike OnPreKeyEvent) restores standard clipboard and undo behavior.
bool BrowserClient::OnKeyEvent(CefRefPtr<CefBrowser> browser,
                               const CefKeyEvent& event,
                               CefEventHandle os_event) {
  if (event.type != KEYEVENT_RAWKEYDOWN) {
    return false;
  }
  // Only match Command without Control or Option modifiers to avoid intercepting unrelated shortcuts.
  const bool command = (event.modifiers & EVENTFLAG_COMMAND_DOWN) != 0;
  const bool shift = (event.modifiers & EVENTFLAG_SHIFT_DOWN) != 0;
  const bool other = (event.modifiers & (EVENTFLAG_CONTROL_DOWN | EVENTFLAG_ALT_DOWN)) != 0;
  if (!command || other) {
    return false;
  }

  CefRefPtr<CefFrame> frame = browser->GetFocusedFrame();
  if (!frame) {
    frame = browser->GetMainFrame();
  }
  if (!frame) {
    return false;
  }

  switch (event.windows_key_code) {
    case 'A':
      frame->SelectAll();
      return true;
    case 'C':
      frame->Copy();
      return true;
    case 'V':
      if (shift) {
        frame->PasteAndMatchStyle();
      } else {
        frame->Paste();
      }
      return true;
    case 'X':
      frame->Cut();
      return true;
    case 'Z':
      if (shift) {
        frame->Redo();
      } else {
        frame->Undo();
      }
      return true;
    default:
      return false;
  }
}

// Frame lifecycle events: 0 = created, 1 = destroyed, 2 = detached from renderer process.
// Includes isMain so Java can distinguish a full main-frame replacement from an iframe removal.
namespace {
void SendFrameEvent(ControlChannel* channel,
                    int kind,
                    CefRefPtr<CefFrame> frame) {
  if (!frame) {
    return;
  }
  CefRefPtr<CefFrame> parent = frame->GetParent();
  channel->SendEvent(msg::kFrameChanged,
                     BodyWriter()
                         .I32(kind)
                         .Str(frame->GetIdentifier().ToString())
                         .Str(frame->GetName().ToString())
                         .Str(frame->GetURL().ToString())
                         .U8(frame->IsMain() ? 1 : 0)
                         .Str(parent ? parent->GetIdentifier().ToString() : std::string())
                         .Take());
}
}  // namespace

void BrowserClient::OnFrameCreated(CefRefPtr<CefBrowser> browser, CefRefPtr<CefFrame> frame) {
  SendFrameEvent(channel_, 0, frame);
}

void BrowserClient::OnFrameAttached(CefRefPtr<CefBrowser> browser, CefRefPtr<CefFrame> frame, bool reattached) {
  if (inject_configured_) SendInjectUpdate(frame, 0);
}

void BrowserClient::OnFrameDestroyed(CefRefPtr<CefBrowser> browser, CefRefPtr<CefFrame> frame) {
  SendFrameEvent(channel_, 1, frame);
}

void BrowserClient::OnFrameDetached(CefRefPtr<CefBrowser> browser, CefRefPtr<CefFrame> frame) {
  SendFrameEvent(channel_, 2, frame);
  if (frame) {
    dom_.OnFrameGone(frame->GetIdentifier().ToString());
    js_.OnFrameGone(frame->GetIdentifier().ToString());
  }
}

// Renderer process lifecycle states mapped 1:1 to Java BrowserEvent types:
// 0 = ready, 1 = unresponsive, 2 = responsive again, 3 = terminated.
void BrowserClient::OnRenderViewReady(CefRefPtr<CefBrowser> browser) {
  channel_->SendEvent(msg::kRenderProcess,
                      BodyWriter().I32(0).I32(0).I32(0).Str(std::string()).Take());
}

// Returning false continues waiting by default; Java receives the event to notify the caller if desired.
bool BrowserClient::OnRenderProcessUnresponsive(
    CefRefPtr<CefBrowser> browser,
    CefRefPtr<CefUnresponsiveProcessCallback> callback) {
  channel_->SendEvent(msg::kRenderProcess,
                      BodyWriter().I32(1).I32(0).I32(0).Str(std::string()).Take());
  // Chromium triggers this callback after ~15s of unresponsiveness; terminate if Java configured a hang timeout.
  if (engine_.hang_timeout_ms > 0 && callback) {
    callback->Terminate();
    return true;
  }
  return false;
}

void BrowserClient::OnRenderProcessResponsive(CefRefPtr<CefBrowser> browser) {
  channel_->SendEvent(msg::kRenderProcess,
                      BodyWriter().I32(2).I32(0).I32(0).Str(std::string()).Take());
}

void BrowserClient::OnRenderProcessTerminated(CefRefPtr<CefBrowser> browser,
                                              TerminationStatus status,
                                              int error_code,
                                              const CefString& error_string) {
  autofill_suggestions_->ResetForBrowser(browser->GetIdentifier());
  channel_->SendEvent(msg::kRenderProcess, BodyWriter()
                                               .I32(3)
                                               .I32(int32_t(status))
                                               .I32(error_code)
                                               .Str(error_string.ToString())
                                               .Take());
}

CefRefPtr<CefResourceRequestHandler> BrowserClient::GetResourceRequestHandler(
    CefRefPtr<CefBrowser> browser,
    CefRefPtr<CefFrame> frame,
    CefRefPtr<CefRequest> request,
    bool is_navigation,
    bool is_download,
    const CefString& request_initiator,
    bool& disable_default_handling) {
  // Internal synchronous JS-to-Java bridge request; see sync_call.h.
  if (request->GetURL().ToString().rfind(kSyncCallUrlPrefix, 0) == 0) {
    disable_default_handling = true;
    return new SyncCallRequestHandler(&js_, this);
  }
  // Host-initiated passthrough fetch (used for full-response rewriting) must not intercept itself;
  // strip the internal marker header and pass the request through unchanged.
  if (request->GetHeaderByName(kPassthroughHeader).ToString() == net_.passthrough_token()) {
    return new PassthroughRequestHandler();
  }
  if (is_navigation && frame && frame->IsMain()) {
    std::vector<std::pair<std::string, std::string>> extra;
    {
      std::lock_guard<std::mutex> lock(nav_headers_mutex_);
      if (!nav_headers_.empty() && request->GetURL().ToString() == nav_headers_url_) {
        extra.swap(nav_headers_);
        nav_headers_url_.clear();
      }
    }
    if (!extra.empty()) return net_.CreateRequestHandler(std::move(extra));
  }
  return net_.CreateRequestHandler();
}

bool BrowserClient::GetAuthCredentials(CefRefPtr<CefBrowser> browser,
                                       const CefString& origin_url,
                                       bool isProxy,
                                       const CefString& host,
                                       int port,
                                       const CefString& realm,
                                       const CefString& scheme,
                                       CefRefPtr<CefAuthCallback> callback) {
  return net_.OnAuthChallenge(origin_url.ToString(), isProxy, host.ToString(), port,
                              realm.ToString(), scheme.ToString(), callback);
}

bool BrowserClient::OnCertificateError(CefRefPtr<CefBrowser> browser,
                                       cef_errorcode_t cert_error,
                                       const CefString& request_url,
                                       CefRefPtr<CefSSLInfo> ssl_info,
                                       CefRefPtr<CefCallback> callback) {
  const std::string url = request_url.ToString();
  // Check whether this certificate error belongs to the pending main-frame navigation recorded in OnBeforeBrowse.
  const bool main_frame = !pending_main_url_.empty() && url == pending_main_url_;
  return net_.OnCertError(int(cert_error), url, ssl_info, callback, main_frame);
}

bool BrowserClient::OnSelectClientCertificate(
    CefRefPtr<CefBrowser> browser,
    bool isProxy,
    const CefString& host,
    int port,
    const X509CertificateList& certificates,
    CefRefPtr<CefSelectClientCertificateCallback> callback) {
  return net_.OnClientCert(isProxy, host.ToString(), port, certificates, callback);
}

void BrowserClient::HandleRequest(const Message& message) {
  BodyReader reader(message.body);
  switch (message.type) {
    case msg::kDragConfig: {
      const bool enabled = reader.U8() != 0;
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse drag-and-drop config payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoDragConfig, this, enabled, message.request_id));
      return;
    }
    case msg::kInjectCssConfig: {
      const bool enabled = reader.U8() != 0;
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse inject-CSS callback config payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoInjectCssConfig, this, enabled, message.request_id));
      return;
    }
    case msg::kInjectCssDecision: {
      // Must NOT post to TID_UI: the UI thread is currently blocked in OnLoadStart waiting for this reply.
      const int64_t request = reader.I64();
      const std::string css = reader.Str();
      std::shared_ptr<std::promise<std::string>> waiting;
      {
        std::lock_guard<std::mutex> lock(popup_mutex_);
        auto found = css_waits_.find(request);
        if (found != css_waits_.end()) {
          waiting = found->second;
          css_waits_.erase(found);
        }
      }
      if (waiting) waiting->set_value(reader.ok() ? css : std::string());
      channel_->SendOk(message.request_id);
      return;
    }
    case msg::kStartNavigationConfig: {
      const bool enabled = reader.U8() != 0;
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse start-navigation callback config payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoStartNavigationConfig, this, enabled, message.request_id));
      return;
    }
    case msg::kPopupDecision:
    case msg::kStartNavigationDecision: {
      // Must NOT post to TID_UI: the UI thread is currently blocked in OnBeforePopup/OnBeforeBrowse waiting for this reply.
      const int64_t request = reader.I64();
      const bool create = reader.U8() != 0;
      std::shared_ptr<std::promise<bool>> waiting;
      {
        std::lock_guard<std::mutex> lock(popup_mutex_);
        auto found = popup_waits_.find(request);
        if (found != popup_waits_.end()) {
          waiting = found->second;
          popup_waits_.erase(found);
        }
      }
      if (waiting) waiting->set_value(reader.ok() && create);
      channel_->SendOk(message.request_id);
      return;
    }
    case msg::kNavigateAndWait: {
      const int64_t token = reader.I64();
      const int timeout_ms = reader.I32();
      const std::string url = reader.Str();
      if (!reader.ok() || token <= 0 || timeout_ms <= 0 || url.empty()) {
        channel_->SendError(message.request_id, "Invalid navigate-and-wait parameters");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoNavigateAndWait, this,
          token, timeout_ms, url, message.request_id));
      return;
    }
    case msg::kCancelNavigationWait: {
      const int64_t token = reader.I64();
      if (!reader.ok() || token <= 0) {
        channel_->SendError(message.request_id, "Invalid cancel-navigation token");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoCancelNavigationWait, this,
          token, message.request_id));
      return;
    }
    case msg::kNavigate: {
      std::string url = reader.Str();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse navigate request payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoNavigate, this, url,
                                         message.request_id));
      return;
    }
    case msg::kMouse: {
      int kind = reader.U8();
      int x = reader.I32();
      int y = reader.I32();
      int button = reader.U8();
      int click_count = reader.U8();
      int modifiers = reader.I32();
      int delta_x = reader.I32();
      int delta_y = reader.I32();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse mouse event payload");
        return;
      }
      if (trace_input_) {
        fprintf(stderr, "[vlxhost] %.3f Received mouse event kind=%d (%d,%d) request=%u\n",
                MonotonicMillis(), kind, x, y, message.request_id);
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoMouse, this, kind, x, y, button,
                                         click_count, modifiers, delta_x, delta_y,
                                         message.request_id));
      return;
    }
    case msg::kKey: {
      int kind = reader.U8();
      int windows_key_code = reader.I32();
      int native_key_code = reader.I32();
      int modifiers = reader.I32();
      int character = reader.U16();
      int unmodified_character = reader.U16();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse key event payload");
        return;
      }
      if (trace_input_) {
        fprintf(stderr,
                "[vlxhost] %.3f Received key event kind=%d vk=0x%02X native=0x%02X modifiers=0x%X char=%d/%d request=%u\n",
                MonotonicMillis(), kind, windows_key_code, native_key_code, modifiers, character,
                unmodified_character, message.request_id);
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoKey, this, kind, windows_key_code,
                                         native_key_code, modifiers, character,
                                         unmodified_character, message.request_id));
      return;
    }
    case msg::kWindowAttach: {
      const int64_t parent = reader.I64();
      // On macOS, followed by the Java surface receiver service name
      const std::string surface_service = reader.AtEnd() ? std::string() : reader.Str();
      if (!reader.ok() || parent == 0) {
        channel_->SendError(message.request_id, "Failed to parse window attach payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoAttachWindow, this, parent, surface_service,
                                         message.request_id));
      return;
    }
    case msg::kWindowDetach:
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoDetachWindow, this, message.request_id));
      return;
    case msg::kFocus: {
      bool focused = reader.U8() != 0;
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse focus event payload");
        return;
      }
      if (trace_input_) {
        fprintf(stderr, "[vlxhost] %.3f Received focus event focused=%d request=%u\n", MonotonicMillis(),
                int(focused), message.request_id);
      }
      CefPostTask(TID_UI,
                  base::BindOnce(&BrowserClient::DoFocus, this, focused, message.request_id));
      return;
    }
    case msg::kImeSetComposition: {
      std::string text = reader.Str();
      int count = reader.I32();
      std::vector<CefCompositionUnderline> underlines;
      if (count < 0 || count > 4096) {
        channel_->SendError(message.request_id,
                            "Invalid composition underline count: " + std::to_string(count));
        return;
      }
      underlines.reserve(size_t(count));
      for (int i = 0; i < count; i++) {
        CefCompositionUnderline underline;
        int32_t from = reader.I32();
        int32_t to = reader.I32();
        underline.range = ToCefRange(from, to);
        underline.color = uint32_t(reader.I32());
        underline.background_color = uint32_t(reader.I32());
        underline.thick = reader.U8();
        underline.style = cef_composition_underline_style_t(reader.U8());
        underlines.push_back(underline);
      }
      int32_t replace_from = reader.I32();
      int32_t replace_to = reader.I32();
      int32_t select_from = reader.I32();
      int32_t select_to = reader.I32();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse IME set-composition payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoImeSetComposition, this, text,
                                         underlines, ToCefRange(replace_from, replace_to),
                                         ToCefRange(select_from, select_to),
                                         message.request_id));
      return;
    }
    case msg::kImeCommitText: {
      std::string text = reader.Str();
      int32_t replace_from = reader.I32();
      int32_t replace_to = reader.I32();
      int relative_cursor_pos = reader.I32();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse IME commit-text payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoImeCommitText, this, text,
                                         ToCefRange(replace_from, replace_to),
                                         relative_cursor_pos, message.request_id));
      return;
    }
    case msg::kImeFinishComposing: {
      bool keep_selection = reader.U8() != 0;
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse IME finish-composing payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoImeFinishComposing, this,
                                         keep_selection, message.request_id));
      return;
    }
    case msg::kImeCancelComposition:
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoImeCancelComposition, this,
                                         message.request_id));
      return;
    case msg::kResize: {
      int logical_width = reader.I32();
      int logical_height = reader.I32();
      int scale_permille = reader.I32();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse resize payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoResize, this, logical_width,
                                         logical_height, scale_permille, message.request_id));
      return;
    }
    case msg::kExecuteJs: {
      std::string code = reader.Str();
      std::string source_url = reader.Str();
      int start_line = reader.I32();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse execute-JS payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoExecuteJs, this, code, source_url,
                                         start_line, message.request_id));
      return;
    }
    case msg::kExecuteFrameJs: {
      std::string frame_id = reader.Str();
      std::string code = reader.Str();
      std::string source_url = reader.Str();
      int start_line = reader.I32();
      if (!reader.ok() || start_line < 0) {
        channel_->SendError(message.request_id, "Failed to parse frame execute-JS payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoExecuteFrameJs, this,
          frame_id, code, source_url, start_line, message.request_id));
      return;
    }
    case msg::kCastOp: {
      int op = reader.U8();
      std::string a = reader.Str();
      std::string b = reader.Str();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse cast operation payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoCastOp, this, op, a, b,
                                         message.request_id));
      return;
    }
    case msg::kNavigateRequestAndWait:
    case msg::kNavigateRequest: {
      const bool wait = message.type == msg::kNavigateRequestAndWait;
      const int64_t token = wait ? reader.I64() : 0;
      const int timeout_ms = wait ? reader.I32() : 0;
      std::string url = reader.Str();
      std::string method = reader.Str();
      int32_t header_count = reader.I32();
      if (!reader.ok() || header_count < 0 || header_count > 64 ||
          (wait && (token <= 0 || timeout_ms <= 0 || url.empty()))) {
        channel_->SendError(message.request_id, "Invalid navigation request parameters");
        return;
      }
      std::vector<std::pair<std::string, std::string>> headers;
      for (int32_t i = 0; reader.ok() && i < header_count && i < 64; i++) {
        std::string name = reader.Str();
        std::string value = reader.Str();
        headers.emplace_back(name, value);
      }
      const bool has_body = reader.U8() != 0;
      std::vector<uint8_t> body;
      if (has_body) {
        body = reader.Bytes();
      }
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse navigation request payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoNavigateRequest, this, url, method,
                                         std::move(headers), has_body, std::move(body),
                                         token, timeout_ms, message.request_id));
      return;
    }
    case msg::kInjectConfig: {
      std::vector<std::string> js;
      std::vector<std::string> css;
      int32_t js_count = reader.I32();
      for (int32_t i = 0; reader.ok() && i < js_count && i < 64; i++) {
        js.push_back(reader.Str());
      }
      int32_t css_count = reader.I32();
      for (int32_t i = 0; reader.ok() && i < css_count && i < 64; i++) {
        css.push_back(reader.Str());
      }
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse injection config payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoInjectConfig, this, std::move(js),
                                         std::move(css), message.request_id));
      return;
    }
    case msg::kDevToolsCall: {
      std::string method = reader.Str();
      std::string params_json = reader.Str();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse DevTools call payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoDevToolsCall, this, method, params_json,
                                         message.request_id));
      return;
    }
    case msg::kJsObjectOp: {
      int64_t handle = reader.I64();
      int op = reader.U8();
      std::string name = reader.Str();
      int32_t count = reader.I32();
      std::vector<JsValue> args;
      if (reader.ok() && count >= 0 && count <= 64) {
        for (int32_t i = 0; i < count; i++) {
          JsValue value;
          if (!ReadJsValue(reader, &value)) {
            break;
          }
          args.push_back(value);
        }
      }
      if (!reader.ok() || int32_t(args.size()) != count) {
        channel_->SendError(message.request_id, "Failed to parse JS object operation payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoJsObjectOp, this, handle, op, name,
                                         std::move(args), message.request_id));
      return;
    }
    case msg::kReleaseJsHandle: {
      int64_t handle = reader.I64();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse release-JS-handle payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoReleaseJsHandle, this, handle,
                                         message.request_id));
      return;
    }
    case msg::kJsCallResult: {
      int64_t call_id = reader.I64();
      bool ok = reader.U8() != 0;
      JsValue value;
      std::string error;
      if (ok) {
        if (!ReadJsValue(reader, &value)) {
          channel_->SendError(message.request_id, "Failed to parse JS call return value");
          return;
        }
      } else {
        error = reader.Str();
      }
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse JS call result payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoJsCallResult, this, call_id, ok,
                                         value, error, message.request_id));
      return;
    }
    case msg::kDevTools:
      // Run on the file thread rather than TID_UI because reading DevToolsActivePort may poll/sleep
      // briefly and does not touch any CEF objects.
      CefPostTask(TID_FILE_USER_BLOCKING,
                  base::BindOnce(&BrowserClient::DoDevTools, this, message.request_id));
      return;
    case msg::kGoBack:
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoGoBack, this, message.request_id));
      return;
    case msg::kGoForward:
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoGoForward, this, message.request_id));
      return;
    case msg::kReload: {
      bool ignore_cache = reader.U8() != 0;
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse reload payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoReload, this, ignore_cache,
                                         message.request_id));
      return;
    }
    case msg::kStopLoad:
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoStopLoad, this, message.request_id));
      return;
    case msg::kNetConfig: {
      NetConfig config;
      config.observe_mask = uint32_t(reader.I32());
      int body_count = reader.I32();
      int intercept_count = reader.I32();
      int replace_count = reader.I32();
      int rewrite_count = reader.I32();
      if (body_count < 0 || body_count > 4096 || intercept_count < 0 ||
          intercept_count > 4096 || replace_count < 0 || replace_count > 4096 ||
          rewrite_count < 0 || rewrite_count > 4096) {
        channel_->SendError(message.request_id, "Invalid network subscription rule count");
        return;
      }
      for (int i = 0; i < body_count; i++) {
        config.body_patterns.push_back(reader.Str());
      }
      for (int i = 0; i < intercept_count; i++) {
        config.intercept_patterns.push_back(reader.Str());
      }
      for (int i = 0; i < replace_count; i++) {
        NetConfig::ReplaceRule rule;
        rule.pattern = reader.Str();
        rule.search = reader.Bytes();
        rule.replacement = reader.Bytes();
        config.replace_rules.push_back(std::move(rule));
      }
      for (int i = 0; i < rewrite_count; i++) {
        config.rewrite_patterns.push_back(reader.Str());
      }
      bool has_auth = reader.U8() != 0;
      bool has_cert = reader.U8() != 0;
      bool has_client_cert = reader.U8() != 0;
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse network config payload");
        return;
      }
      net_.SetHandlerFlags(has_auth, has_cert, has_client_cert);
      // Handled directly without posting to TID_UI: NetService synchronizes internally and does not touch browser objects here.
      net_.SetConfig(std::move(config));
      channel_->SendOk(message.request_id);
      return;
    }
    case msg::kNetDecision: {
      int64_t intercept_id = reader.I64();
      InterceptDecision decision;
      decision.action = InterceptDecision::Action(reader.U8());
      decision.has_override = reader.U8() != 0;
      if (decision.has_override) {
        decision.url = reader.Str();
        decision.method = reader.Str();
        int set_count = reader.I32();
        int remove_count = reader.I32();
        if (set_count < 0 || set_count > 4096 || remove_count < 0 || remove_count > 4096) {
          channel_->SendError(message.request_id, "Invalid overridden request header count");
          return;
        }
        for (int i = 0; i < set_count; i++) {
          std::string name = reader.Str();
          std::string value = reader.Str();
          decision.set_headers.emplace_back(std::move(name), std::move(value));
        }
        for (int i = 0; i < remove_count; i++) {
          decision.remove_headers.push_back(reader.Str());
        }
        decision.has_upload = reader.U8() != 0;
        if (decision.has_upload) {
          decision.upload = reader.Bytes();
        }
      }
      if (decision.action == InterceptDecision::Action::kRespond) {
        decision.status = reader.I32();
        decision.status_text = reader.Str();
        decision.mime_type = reader.Str();
        decision.charset = reader.Str();
        int header_count = reader.I32();
        if (header_count < 0 || header_count > 4096) {
          channel_->SendError(message.request_id, "Invalid synthetic response header count");
          return;
        }
        for (int i = 0; i < header_count; i++) {
          std::string name = reader.Str();
          std::string value = reader.Str();
          decision.headers.emplace_back(std::move(name), std::move(value));
        }
        decision.body = reader.Bytes();
        decision.stream_id = reader.I64();
      }
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse intercept decision payload");
        return;
      }
      // Handled directly without posting to TID_UI: NetService locks internally and dispatches CEF work to TID_IO.
      net_.DeliverDecision(intercept_id, std::move(decision));
      channel_->SendOk(message.request_id);
      return;
    }
    case msg::kNetRewriteResult: {
      int64_t rewrite_id = reader.I64();
      RewriteDecision decision;
      decision.handled = reader.U8() != 0;
      if (decision.handled) {
        decision.status = reader.I32();
        decision.status_text = reader.Str();
        decision.mime_type = reader.Str();
        decision.charset = reader.Str();
        int header_count = reader.I32();
        if (header_count < 0 || header_count > 4096) {
          channel_->SendError(message.request_id, "Invalid rewritten response header count");
          return;
        }
        for (int i = 0; i < header_count; i++) {
          std::string name = reader.Str();
          std::string value = reader.Str();
          decision.headers.emplace_back(std::move(name), std::move(value));
        }
        decision.body = reader.Bytes();
      }
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse response rewrite result payload");
        return;
      }
      net_.DeliverRewrite(rewrite_id, std::move(decision));
      channel_->SendOk(message.request_id);
      return;
    }
    case msg::kCookieList: {
      std::string url = reader.Str();
      bool include_http_only = reader.U8() != 0;
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse list-cookies payload");
        return;
      }
      net_.ListCookies(message.request_id, std::move(url), include_http_only);
      return;
    }
    case msg::kCookieSet: {
      std::string url = reader.Str();
      CefCookie cookie;
      CefString(&cookie.name) = reader.Str();
      CefString(&cookie.value) = reader.Str();
      CefString(&cookie.domain) = reader.Str();
      CefString(&cookie.path) = reader.Str();
      cookie.secure = reader.U8() != 0;
      cookie.httponly = reader.U8() != 0;
      bool has_expires = reader.U8() != 0;
      int64_t expires_millis = reader.I64();
      cookie.has_expires = has_expires;
      if (has_expires) {
        // cef_basetime_t measures microseconds since 1601-01-01 UTC rather than Unix epoch (offset: 11644473600s).
        cookie.expires.val = (expires_millis + 11644473600000LL) * 1000;
      }
      cookie.same_site = cef_cookie_same_site_t(reader.I32());
      cookie.priority = cef_cookie_priority_t(reader.I32());
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse set-cookie payload");
        return;
      }
      net_.SetCookie(message.request_id, std::move(url), cookie);
      return;
    }
    case msg::kCookieDelete: {
      std::string url = reader.Str();
      std::string name = reader.Str();
      // Optional trailing filter: 1 = exact match (name/domain/path), 2 = creation timestamp range.
      NetService::CookieFilter filter;
      if (reader.ok() && !reader.AtEnd()) {
        filter.mode = reader.U8();
        if (filter.mode == 1) {
          filter.name = name;
          filter.domain = reader.Str();
          filter.path = reader.Str();
        } else if (filter.mode == 2) {
          filter.start_micros = reader.I64();
          filter.end_micros = reader.I64();
        } else {
          channel_->SendError(message.request_id, "Unknown delete-cookies filter mode");
          return;
        }
      }
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse delete-cookies payload");
        return;
      }
      if (filter.mode != 0) {
        net_.DeleteMatchingCookies(message.request_id, std::move(filter));
      } else {
        net_.DeleteCookies(message.request_id, std::move(url), std::move(name));
      }
      return;
    }
    case msg::kCookieFlush:
      net_.FlushCookies(message.request_id);
      return;
    case msg::kNetProxy: {
      int mode = reader.I32();
      std::string rules = reader.Str();
      std::string bypass = reader.Str();
      std::string pac_url = reader.Str();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse proxy config payload");
        return;
      }
      net_.SetProxy(message.request_id, mode, std::move(rules), std::move(bypass),
                    std::move(pac_url));
      return;
    }
    case msg::kNetAuthResult: {
      int64_t auth_id = reader.I64();
      bool proceed = reader.U8() != 0;
      std::string user = reader.Str();
      std::string password = reader.Str();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse auth result payload");
        return;
      }
      net_.DeliverAuth(auth_id, proceed, std::move(user), std::move(password));
      channel_->SendOk(message.request_id);
      return;
    }
    case msg::kNetCookieFilterConfig: {
      const bool get = reader.U8() != 0;
      const bool set = reader.U8() != 0;
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse cookie filter config payload");
        return;
      }
      net_.SetCookieFilter(get, set);
      channel_->SendOk(message.request_id);
      return;
    }
    case msg::kNetCookieAccessResult: {
      const int64_t id = reader.I64();
      const bool allow = reader.U8() != 0;
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse cookie access result payload");
        return;
      }
      net_.DeliverCookieAccess(id, allow);
      channel_->SendOk(message.request_id);
      return;
    }
    case msg::kNetCertResult: {
      int64_t cert_id = reader.I64();
      // 0 = reject (show error page), 1 = allow, 2 = cancel load (stop without showing error page)
      const uint8_t decision = reader.U8();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse certificate decision payload");
        return;
      }
      if (decision == 2 && browser_) browser_->StopLoad();
      net_.DeliverCertDecision(cert_id, decision == 1);
      channel_->SendOk(message.request_id);
      return;
    }
    case msg::kNetClientCertResult: {
      int64_t cert_id = reader.I64();
      int index = reader.I32();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse client certificate selection payload");
        return;
      }
      net_.DeliverClientCert(cert_id, index);
      channel_->SendOk(message.request_id);
      return;
    }
    case msg::kUrlJobData: {
      int64_t stream_id = reader.I64();
      std::vector<uint8_t> data = reader.Bytes();
      if (!reader.ok() || stream_id == 0) {
        channel_->SendError(message.request_id, "Failed to parse response body chunk payload");
        return;
      }
      // No need to post to TID_UI: JobStream locks internally and invokes CEF's callback safely from any thread.
      JobStream::Get(stream_id)->Append(data);
      channel_->SendOk(message.request_id);
      return;
    }
    case msg::kUrlJobEnd: {
      int64_t stream_id = reader.I64();
      bool ok = reader.U8() != 0;
      if (!reader.ok() || stream_id == 0) {
        channel_->SendError(message.request_id, "Failed to parse response body end payload");
        return;
      }
      JobStream::Get(stream_id)->End(ok);
      channel_->SendOk(message.request_id);
      return;
    }
    case msg::kSchemeResponse: {
      int64_t id = reader.I64();
      SchemeResponse response;
      response.handled = reader.U8() != 0;
      response.status = reader.I32();
      response.mime_type = reader.Str();
      int header_count = reader.I32();
      if (header_count < 0 || header_count > 4096) {
        channel_->SendError(message.request_id,
                            "Invalid custom scheme response header count: " + std::to_string(header_count));
        return;
      }
      for (int i = 0; i < header_count; i++) {
        std::string name = reader.Str();
        std::string value = reader.Str();
        response.headers.emplace_back(std::move(name), std::move(value));
      }
      response.body = reader.Bytes();
      response.stream_id = reader.I64();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse custom scheme response payload");
        return;
      }
      // No need to post to TID_UI: SchemeService locks internally and does not touch browser objects here.
      scheme_.Complete(id, std::move(response));
      channel_->SendOk(message.request_id);
      return;
    }
    case msg::kFileDialogConfig: {
      const int operation = reader.U8();
      const int64_t timeout_ms = operation == 1 ? reader.I64() : 0;
      if (!reader.ok() || (operation != 0 && operation != 1) ||
          message.body.size() != (operation == 1 ? 9u : 1u) ||
          (operation == 1 && (timeout_ms < 1 || timeout_ms > INT32_MAX))) {
        channel_->SendError(message.request_id, "Invalid file dialog config");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoFileDialogConfig, this,
                                       operation, timeout_ms, message.request_id));
      return;
    }
    case msg::kFileDialogResult: {
      int64_t dialog_id = reader.I64();
      int count = reader.I32();
      if (count < 0 || count > 4096) {
        channel_->SendError(message.request_id,
                            "Invalid file dialog path count: " + std::to_string(count));
        return;
      }
      std::vector<CefString> paths;
      paths.reserve(size_t(count));
      for (int i = 0; i < count; i++) {
        paths.push_back(CefString(reader.Str()));
      }
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse file dialog result payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoFileDialogResult, this, dialog_id,
                                         paths, message.request_id));
      return;
    }
    case msg::kSetPopupPolicy: {
      int policy = reader.U8();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse popup policy payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoSetPopupPolicy, this, policy,
                                         message.request_id));
      return;
    }
    case msg::kDragEnter: {
      int x = reader.I32();
      int y = reader.I32();
      int modifiers = reader.I32();
      int allowed = reader.I32();
      int count = reader.I32();
      if (count < 0 || count > 4096) {
        channel_->SendError(message.request_id,
                            "Invalid dragged file count: " + std::to_string(count));
        return;
      }
      std::vector<std::pair<std::string, std::string>> files;
      files.reserve(size_t(count));
      for (int i = 0; i < count; i++) {
        std::string path = reader.Str();
        std::string display_name = reader.Str();
        files.emplace_back(std::move(path), std::move(display_name));
      }
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse drag-enter payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoDragEnter, this, files, x, y,
                                         modifiers, allowed, message.request_id));
      return;
    }
    case msg::kDragOver: {
      int x = reader.I32();
      int y = reader.I32();
      int modifiers = reader.I32();
      int allowed = reader.I32();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse drag-over payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoDragOver, this, x, y, modifiers,
                                         allowed, message.request_id));
      return;
    }
    case msg::kDragLeave:
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoDragLeave, this, message.request_id));
      return;
    case msg::kDragDrop: {
      int x = reader.I32();
      int y = reader.I32();
      int modifiers = reader.I32();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse drag-drop payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoDragDrop, this, x, y, modifiers,
                                         message.request_id));
      return;
    }
    case msg::kDomCall: {
      const int64_t target = reader.I64();
      const uint16_t op = reader.U16();
      const int argc = reader.I32();
      if (argc < 0 || argc > 16) {
        channel_->SendError(message.request_id,
                            "Invalid DOM call argument count: " + std::to_string(argc));
        return;
      }
      std::vector<DomValue> args;
      args.reserve(size_t(argc));
      for (int i = 0; i < argc; i++) {
        DomValue value;
        if (!ReadDomValue(reader, &value)) {
          channel_->SendError(message.request_id,
                              "Failed to parse DOM call argument #" + std::to_string(i + 1));
          return;
        }
        args.push_back(std::move(value));
      }
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse DOM call payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoDomCall, this, target, op, args,
                                         message.request_id));
      return;
    }
    case msg::kDomRelease: {
      const int count = reader.I32();
      if (count < 0 || count > 100000) {
        channel_->SendError(message.request_id,
                            "Invalid node handle release count: " + std::to_string(count));
        return;
      }
      std::vector<int64_t> handles;
      handles.reserve(size_t(count));
      for (int i = 0; i < count; i++) {
        handles.push_back(reader.I64());
      }
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse DOM release payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoDomRelease, this, handles,
                                         message.request_id));
      return;
    }
    case msg::kZoomGet:
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoZoomGet, this, message.request_id));
      return;
    case msg::kZoomSet: {
      double factor = reader.F64();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse zoom-set payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoZoomSet, this, factor,
                                         message.request_id));
      return;
    }
    case msg::kZoomCommand: {
      int command = reader.U8();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse zoom command payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoZoomCommand, this, command,
                                         message.request_id));
      return;
    }
    case msg::kZoomConfig: {
      int mode = reader.I32();
      bool enabled = reader.U8() != 0;
      double default_factor = reader.F64();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse zoom config payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoZoomConfig, this, mode, enabled,
                                         default_factor, message.request_id));
      return;
    }
    case msg::kFind: {
      std::string text = reader.Str();
      bool forward = reader.U8() != 0;
      bool match_case = reader.U8() != 0;
      bool find_next = reader.U8() != 0;
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse find payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoFind, this, text, forward,
                                         match_case, find_next, message.request_id));
      return;
    }
    case msg::kFindStop: {
      bool clear_selection = reader.U8() != 0;
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse stop-find payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoFindStop, this, clear_selection,
                                         message.request_id));
      return;
    }
    case msg::kFullscreenExit:
      CefPostTask(TID_UI,
                  base::BindOnce(&BrowserClient::DoFullscreenExit, this, message.request_id));
      return;
    case msg::kCacheClear:
      CefPostTask(TID_UI,
                  base::BindOnce(&BrowserClient::DoCacheClear, this, message.request_id));
      return;
    case msg::kPermissionConfig: {
      bool handled = reader.U8() != 0;
      int default_result = reader.I32();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse permission config payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoPermissionConfig, this, handled,
                                         default_result, message.request_id));
      return;
    }
    case msg::kPermissionResult: {
      int64_t permission_id = reader.I64();
      int result = reader.I32();
      uint32_t allowed = uint32_t(reader.I32());
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse permission result payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoPermissionResult, this,
                                         permission_id, result, allowed, message.request_id));
      return;
    }
    case msg::kTouch: {
      std::vector<CefTouchEvent> events;
      if (!ParseTouchBody(reader, &events)) {
        channel_->SendError(message.request_id, "Failed to parse touch event payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoTouch, this, std::move(events),
                                         message.request_id));
      return;
    }
    case msg::kBrowserOp: {
      int op = reader.I32();
      std::string argument = reader.Str();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse browser operation payload");
        return;
      }
      if (op < 0 || op > static_cast<int>(BrowserOp::kRepostTexts)) {
        channel_->SendError(message.request_id,
                            "Unknown browser operation: " + std::to_string(op));
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoBrowserOp, this, op, argument,
                                         message.request_id));
      return;
    }
    case msg::kFrameOp: {
      int op = reader.I32();
      std::string frame_id = reader.Str();
      std::string argument = reader.Str();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse frame operation payload");
        return;
      }
      if (op < 0 || op > static_cast<int>(FrameOp::kRenderProcess)) {
        channel_->SendError(message.request_id,
                            "Unknown frame operation: " + std::to_string(op));
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoFrameOp, this, op, frame_id,
                                         argument, message.request_id));
      return;
    }
    case msg::kJsDialogConfig: {
      bool handled = reader.U8() != 0;
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse JS dialog config payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoJsDialogConfig, this, handled,
                                         message.request_id));
      return;
    }
    case msg::kJsDialogResult: {
      int64_t dialog_id = reader.I64();
      int action = reader.I32();
      std::string text = reader.Str();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse JS dialog result payload");
        return;
      }
      if (action < 0 || action > 1) {
        channel_->SendError(message.request_id,
                            "Unknown JS dialog action: " + std::to_string(action));
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoJsDialogResult, this, dialog_id,
                                         action, text, message.request_id));
      return;
    }
    case msg::kCaptureConfig: {
      bool handled = reader.U8() != 0;
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse capture config payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoCaptureConfig, this, handled,
                                         message.request_id));
      return;
    }
    case msg::kCaptureSources:
      CefPostTask(TID_UI,
                  base::BindOnce(&BrowserClient::DoCaptureSources, this, message.request_id));
      return;
    case msg::kCaptureDecision: {
      int64_t call_id = reader.I64();
      int action = reader.I32();
      std::string source_id = reader.Str();
      bool audio = reader.U8() != 0;
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse capture decision payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoCaptureDecision, this, call_id,
                                         action, source_id, audio, message.request_id));
      return;
    }
    case msg::kCaptureStop: {
      int64_t session_id = reader.I64();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse stop-capture payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoCaptureStop, this, session_id,
                                         message.request_id));
      return;
    }
    case msg::kCapturePermission: {
      bool request_access = reader.U8() != 0;
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse screen capture permission query payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoCapturePermission, this,
                                         request_access, message.request_id));
      return;
    }
    case msg::kDownloadConfig: {
      bool handled = reader.U8() != 0;
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse download config payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoDownloadConfig, this, handled,
                                         message.request_id));
      return;
    }
    case msg::kDownloadDecision: {
      int64_t download_id = reader.I64();
      bool proceed = reader.U8() != 0;
      std::string path = reader.Str();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse download decision payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoDownloadDecision, this, download_id,
                                         proceed, path, message.request_id));
      return;
    }
    case msg::kDownloadControl: {
      int64_t download_id = reader.I64();
      int action = reader.U8();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse download control payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoDownloadControl, this, download_id,
                                         action, message.request_id));
      return;
    }
    case msg::kPrintPdf: {
      std::string path = reader.Str();
      CefPdfPrintSettings settings;
      settings.landscape = reader.U8();
      settings.print_background = reader.U8();
      settings.scale = reader.F64();
      settings.paper_width = reader.F64();
      settings.paper_height = reader.F64();
      settings.prefer_css_page_size = reader.U8();
      settings.margin_type = cef_pdf_print_margin_type_t(reader.I32());
      settings.margin_top = reader.F64();
      settings.margin_right = reader.F64();
      settings.margin_bottom = reader.F64();
      settings.margin_left = reader.F64();
      CefString(&settings.page_ranges) = reader.Str();
      settings.display_header_footer = reader.U8();
      CefString(&settings.header_template) = reader.Str();
      CefString(&settings.footer_template) = reader.Str();
      settings.generate_tagged_pdf = reader.U8();
      settings.generate_document_outline = reader.U8();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse print-to-PDF payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoPrintPdf, this, path, settings,
                                         message.request_id));
      return;
    }
    case msg::kPdfViewer: {
      bool enabled = reader.U8() != 0;
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse PDF viewer config payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoPdfViewer, this, enabled,
                                         message.request_id));
      return;
    }
    case msg::kAudioConfig: {
      bool muted = reader.U8() != 0;
      bool observe = reader.U8() != 0;
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Failed to parse audio config payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoAudioConfig, this, muted, observe,
                                         message.request_id));
      return;
    }
    case msg::kMenuConfig:
    case msg::kMenuConfigV2: {
      const int flag = reader.U8();
      const bool versioned = message.type == msg::kMenuConfigV2;
      const int64_t timeout_ms = versioned ? reader.I64() : 120000;
      if (!reader.ok() || message.body.size() != (versioned ? 9u : 1u) ||
          flag > 1 || timeout_ms <= 0 || timeout_ms > INT32_MAX) {
        channel_->SendError(message.request_id, "Invalid context menu config payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoMenuConfig, this, flag != 0,
                                       timeout_ms, message.request_id));
      return;
    }
    case msg::kMenuResult: {
      const int64_t menu_id = reader.I64();
      const int command_id = reader.I32();
      const int event_flags = reader.I32();
      const bool versioned = message.body.size() == 24;
      const int64_t generation = versioned ? reader.I64() : 0;
      if (!reader.ok() || (message.body.size() != 16 && !versioned) ||
          menu_id <= 0 || command_id < -1 || (versioned && generation <= 0)) {
        channel_->SendError(message.request_id, "Invalid context menu result payload");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoMenuResult, this, menu_id,
                          generation, command_id, event_flags, message.request_id));
      return;
    }
    // Spellcheck, autofill, and Chrome extensions are routed here and handled in profile_services.cc.
    case msg::kSpellCheck:
    case msg::kAutofill:
    case msg::kExtensions:
    case msg::kAutofillSuggestionPick:
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoProfileService, this, message));
      return;
    case msg::kShutdown:
      CefPostTask(TID_UI, base::BindOnce(&BrowserClient::DoShutdown, this,
                                         std::string("Shutdown requested"), message.request_id));
      return;
    default:
      channel_->SendError(message.request_id,
                          "Unknown message type: " + std::to_string(message.type));
      return;
  }
}

void BrowserClient::OnControlDisconnected() {
  // Once the Java peer disconnects, shut down this browser client after a brief grace period.
  CefPostDelayedTask(TID_UI,
                     base::BindOnce(&BrowserClient::DoShutdown, this,
                                    std::string("Control channel disconnected"), uint32_t(0)),
                     kExitGraceMillis);
}

void BrowserClient::DoNavigate(std::string url, uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  FinishNavigationWait("Navigation superseded by a new navigation request");
  js_dialogs_->CancelScriptDialogs();
  browser_->GetMainFrame()->LoadURL(url);
  channel_->SendOk(request_id);
}

void BrowserClient::FinishNavigationWait(const std::string& error) {
  const uint32_t request_id = navigation_wait_request_;
  navigation_wait_request_ = 0;
  navigation_wait_token_ = 0;
  navigation_wait_started_ = false;
  navigation_wait_loaded_ = false;
  navigation_wait_url_.clear();
  if (!request_id) return;
  if (error.empty()) channel_->SendOk(request_id);
  else channel_->SendError(request_id, error);
}

bool BrowserClient::BeginNavigationWait(int64_t token, int timeout_ms,
                                        const std::string& url, uint32_t request_id) {
  if (!browser_ || !browser_->GetMainFrame()) {
    channel_->SendError(request_id, "Browser has no main frame available for navigation");
    return false;
  }
  CefURLParts parts;
  if (!CefParseURL(url, parts)) {
    channel_->SendError(request_id, "Invalid navigation URL");
    return false;
  }
  FinishNavigationWait("Navigation superseded by a new navigation request");
  navigation_wait_request_ = request_id;
  navigation_wait_token_ = token;
  navigation_wait_url_ = CefString(&parts.spec).ToString();
  CefPostDelayedTask(TID_UI, base::BindOnce(&BrowserClient::ExpireNavigationWait, this, token), timeout_ms);
  return true;
}

void BrowserClient::DoNavigateAndWait(int64_t token, int timeout_ms,
                                     std::string url, uint32_t request_id) {
  if (BeginNavigationWait(token, timeout_ms, url, request_id)) {
    js_dialogs_->CancelScriptDialogs();
    browser_->GetMainFrame()->LoadURL(url);
  }
}

void BrowserClient::ExpireNavigationWait(int64_t token) {
  if (navigation_wait_request_ && token == navigation_wait_token_) {
    FinishNavigationWait("Navigation timed out");
  }
}

void BrowserClient::DoCancelNavigationWait(int64_t token, uint32_t request_id) {
  if (navigation_wait_request_ && token == navigation_wait_token_) {
    FinishNavigationWait("Navigation wait canceled");
    if (browser_) browser_->StopLoad();
  }
  channel_->SendOk(request_id);
}

void BrowserClient::DoCastOp(int op, std::string a, std::string b, uint32_t request_id) {
  cast_->Handle(op, a, b, request_id);
}

// Navigation with custom HTTP method, headers, and body via CefFrame::LoadRequest.
// Note CEF's LoadRequest restriction: the target URL must share an origin with the current page
// (or the current page must be blank), otherwise the renderer rejects it (see cef_frame.h).
void BrowserClient::DoNavigateRequest(std::string url,
                                      std::string method,
                                      std::vector<std::pair<std::string, std::string>> headers,
                                      bool has_body,
                                      std::vector<uint8_t> body,
                                      int64_t token,
                                      int timeout_ms,
                                      uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  if (token) {
    if (!BeginNavigationWait(token, timeout_ms, url, request_id)) return;
  } else {
    FinishNavigationWait("Navigation superseded by a new navigation request");
  }
  CefRefPtr<CefRequest> request = CefRequest::Create();
  request->SetURL(url);
  request->SetMethod(method.empty() ? "GET" : method);
  // LoadRequest runs as a renderer-initiated navigation where Chromium only permits a small allowlist
  // of headers (terminating the renderer with RFH_INVALID_NAVIGATION_HEADERS otherwise; see
  // VerifyNavigationHeaders in ipc_utils.cc). Defer all other headers to the browser-side request
  // handler in GetResourceRequestHandler.
  static const char* const kRendererAllowed[] = {
      "upgrade-insecure-requests", "origin", "content-type", "user-agent", "sec-purpose", "dnt"};
  CefRequest::HeaderMap header_map;
  std::vector<std::pair<std::string, std::string>> deferred;
  for (const auto& header : headers) {
    std::string lower = header.first;
    for (char& c : lower) c = char(std::tolower(static_cast<unsigned char>(c)));
    bool allowed = false;
    for (const char* name : kRendererAllowed) allowed = allowed || lower == name;
    if (allowed) {
      header_map.insert(std::make_pair(CefString(header.first), CefString(header.second)));
    } else {
      deferred.push_back(header);
    }
  }
  {
    std::lock_guard<std::mutex> lock(nav_headers_mutex_);
    nav_headers_url_ = deferred.empty() ? std::string() : request->GetURL().ToString();
    nav_headers_ = std::move(deferred);
  }
  if (!header_map.empty()) {
    request->SetHeaderMap(header_map);
  }
  if (has_body) {
    CefRefPtr<CefPostData> post_data = CefPostData::Create();
    CefRefPtr<CefPostDataElement> element = CefPostDataElement::Create();
    element->SetToBytes(body.size(), body.data());
    post_data->AddElement(element);
    request->SetPostData(post_data);
  }
  js_dialogs_->CancelScriptDialogs();
  browser_->GetMainFrame()->LoadRequest(request);
  if (!token) channel_->SendOk(request_id);
}

void BrowserClient::SendPrimedWheel(int x, int y, uint32_t modifiers, int delta_x, int delta_y) {
  if (!browser_ || !browser_->IsValid()) return;
  CefMouseEvent event;
  event.x = x;
  event.y = y;
  event.modifiers = modifiers;
  browser_->GetHost()->SendMouseWheelEvent(event, delta_x, delta_y);
}

void BrowserClient::DoMouse(int kind,
                            int x,
                            int y,
                            int button,
                            int click_count,
                            int modifiers,
                            int delta_x,
                            int delta_y,
                            uint32_t request_id) {
  if (awaiting_first_paint_) {
    held_input_.push_back(base::BindOnce(&BrowserClient::DoMouse, this, kind, x, y, button, click_count, modifiers,
                                         delta_x, delta_y, request_id));
    return;
  }
  CefRefPtr<CefBrowser> browser = browser_;
  if (!browser || !browser->IsValid()) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  if (trace_input_) {
    fprintf(stderr, "[vlxhost] %.3f UI thread dispatching mouse kind=%d (%d,%d) request=%u\n", MonotonicMillis(),
            kind, x, y, request_id);
  }
  // Coordinates are in logical pixels (DIP), matching GetViewRect rather than OnPaint physical pixels.
  CefMouseEvent event;
  event.x = x;
  event.y = y;
  event.modifiers = uint32_t(modifiers);

  // A new mouse press inside content dismisses any active context menu first so CEF does not ignore subsequent right-clicks.
  if (kind == kMousePress) CancelMenus(5);
  if (!browser->IsValid()) {
    channel_->SendError(request_id, "Browser is closed");
    return;
  }
  CefRefPtr<CefBrowserHost> host = browser->GetHost();
  if (HandlePageDragMouse(kind, event)) {
    channel_->SendOk(request_id);
    return;
  }
  switch (kind) {
    case kMouseMove:
      host->SendMouseMoveEvent(event, false);
      break;
    case kMousePress:
      host->SetFocus(true);
      host->SendMouseClickEvent(event, ToCefButton(button), false,
                                click_count > 0 ? click_count : 1);
      break;
    case kMouseRelease:
      host->SendMouseClickEvent(event, ToCefButton(button), true,
                                click_count > 0 ? click_count : 1);
      break;
    case kMouseWheel:
      // In off-screen mode, Chromium swallows the very first wheel event per browser instance without
      // scrolling or dispatching a DOM wheel event. Prime with a zero-delta wheel event first and send
      // the real wheel event after a short delay so the two events are not coalesced.
      if (!wheel_primed_) {
        wheel_primed_ = true;
        host->SendMouseWheelEvent(event, 0, 0);
        CefPostDelayedTask(TID_UI, base::BindOnce(&BrowserClient::SendPrimedWheel, this, event.x, event.y,
                                                  event.modifiers, delta_x, delta_y), 100);
        break;
      }
      host->SendMouseWheelEvent(event, delta_x, delta_y);
      break;
    case kMouseLeave:
      host->SendMouseMoveEvent(event, true);
      break;
    default:
      channel_->SendError(request_id, "Unknown mouse event kind: " + std::to_string(kind));
      return;
  }
  channel_->SendOk(request_id);
}

// On macOS, CEF synthesizes an NSEvent from these fields (see browser_platform_delegate_native_mac.mm):
// 1. windows_key_code is ignored on macOS; DOM keyCode is derived from native_key_code.
// 2. When both character and unmodified_character are 0, CEF treats the event as NSEventTypeFlagsChanged
//    (modifier state change), so only pure modifier keys should pass 0 for both character fields.
void BrowserClient::DoKey(int kind,
                          int windows_key_code,
                          int native_key_code,
                          int modifiers,
                          int character,
                          int unmodified_character,
                          uint32_t request_id) {
  if (awaiting_first_paint_) {
    held_input_.push_back(base::BindOnce(&BrowserClient::DoKey, this, kind, windows_key_code, native_key_code, modifiers,
                                         character, unmodified_character, request_id));
    return;
  }
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  CefKeyEvent event;
  event.type = cef_key_event_type_t(kind);
  event.windows_key_code = windows_key_code;
  event.native_key_code = native_key_code;
  event.modifiers = uint32_t(modifiers);
  event.character = char16_t(character);
  event.unmodified_character = char16_t(unmodified_character);
#if defined(_WIN32)
  // On Windows, CEF uses windows_key_code as the WM_CHAR wParam (the UTF-16 character code itself);
  // passing a virtual-key code (e.g., 0x41 for 'A') would turn lowercase 'a' (0x61) into uppercase 'A'.
  if (event.type == KEYEVENT_CHAR && character != 0) event.windows_key_code = character;
#endif
  browser_->GetHost()->SendKeyEvent(event);
  channel_->SendOk(request_id);
}

// Off-screen rendering has no native window for CEF to track focus automatically; Java must forward
// focus gain/loss explicitly via SetFocus so text inputs receive keystrokes.
void BrowserClient::DoFocus(bool focused, uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  // In windowed mode on Linux, CEF's SetFocus(false) is a no-op and X11 keyboard focus remains trapped
  // inside the browser's child window; explicitly return focus to the top-level Java window.
  if (windowed_ && !focused) ReturnFocusToTopLevel(NativeWindowOf(browser_));
  browser_->GetHost()->SetFocus(focused);
  if (!focused) focus_->OnBlurred();
  channel_->SendOk(request_id);
}

// Windowed mode: reparent the browser window into the Java component's native window.
// If the browser is not created yet, record pending_parent_ and attach in OnAfterCreated.
void BrowserClient::DoAttachWindow(int64_t parent, std::string surface_service, uint32_t request_id) {
  if (!windowed_) {
    channel_->SendError(request_id, "This browser is not in windowed mode");
    return;
  }
#if defined(__APPLE__)
  // macOS: the browser renders off-screen and streams IOSurfaces to Java's surface receiver; trigger an immediate paint.
  (void)parent;
  std::string error;
  if (surface_service.empty() || !surface_sender_.Connect(surface_service, &error)) {
    channel_->SendError(request_id, surface_service.empty() ? "macOS windowed mode requires a surface service name" : error);
    return;
  }
  if (browser_) browser_->GetHost()->Invalidate(PET_VIEW);
  channel_->SendOk(request_id);
  return;
#else
  (void)surface_service;
#endif
  if (!browser_) {
    pending_parent_ = parent;
    channel_->SendOk(request_id);
    return;
  }
  if (!AttachChildWindow(NativeWindowOf(browser_), uint64_t(parent))) {
    channel_->SendError(request_id, "Failed to attach window: invalid parent window or browser has no window");
    return;
  }
  browser_->GetHost()->WasResized();
  channel_->SendOk(request_id);
}

// Windowed mode: move the browser window back to the hidden parking window before the Java host container is destroyed or reparented.
void BrowserClient::DoDetachWindow(uint32_t request_id) {
  pending_parent_ = 0;
#if defined(__APPLE__)
  surface_sender_.Disconnect();
#endif
  if (browser_) DetachChildWindow(NativeWindowOf(browser_));
  channel_->SendOk(request_id);
}

// The four handlers below implement IME input across pre-edit composition (ImeSetComposition)
// and final text commitment (ImeCommitText).

// Updates the active IME pre-edit composition string, underline styles, and highlighted selection range.
void BrowserClient::DoImeSetComposition(std::string text,
                                        std::vector<CefCompositionUnderline> underlines,
                                        CefRange replacement_range,
                                        CefRange selection_range,
                                        uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  browser_->GetHost()->ImeSetComposition(text, underlines, replacement_range, selection_range);
  channel_->SendOk(request_id);
}

// Commits the finalized IME text. replacement_range and relative_cursor_pos take effect on macOS.
void BrowserClient::DoImeCommitText(std::string text,
                                    CefRange replacement_range,
                                    int relative_cursor_pos,
                                    uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  browser_->GetHost()->ImeCommitText(text, replacement_range, relative_cursor_pos);
  channel_->SendOk(request_id);
}

// Commits the current pre-edit composition string in place as finalized text.
void BrowserClient::DoImeFinishComposing(bool keep_selection, uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  browser_->GetHost()->ImeFinishComposingText(keep_selection);
  channel_->SendOk(request_id);
}

// Cancels the active pre-edit composition and discards uncommitted composition text (e.g., on Esc).
void BrowserClient::DoImeCancelComposition(uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  browser_->GetHost()->ImeCancelComposition();
  channel_->SendOk(request_id);
}

// Resize negotiation: allocate and switch to a new shared memory region, reply with the new region name
// to Java, and only then notify CEF to render at the new dimensions so resized frames never write into
// an undersized buffer.
void BrowserClient::DoResize(int logical_width,
                             int logical_height,
                             int scale_permille,
                             uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  if (logical_width <= 0 || logical_height <= 0 || scale_permille < 500 ||
      scale_permille > 8000) {
    channel_->SendError(request_id, "Invalid size or scale factor: " + std::to_string(logical_width) +
                                        "x" + std::to_string(logical_height) + " @" +
                                        std::to_string(scale_permille) + " permille");
    return;
  }

  const int physical_width = PhysicalPixels(logical_width, scale_permille);
  const int physical_height = PhysicalPixels(logical_height, scale_permille);

  std::string region = "frame-" + std::to_string(++region_serial_) + ".shm";
  std::string error;
  if (!frame_writer_->Recreate(shm_directory_ + "/" + region, physical_width, physical_height,
                               &error)) {
    channel_->SendError(request_id, "Failed to recreate shared memory: " + error);
    return;
  }

  const bool scale_changed = scale_permille != scale_permille_;
  logical_width_ = logical_width;
  logical_height_ = logical_height;
  scale_permille_ = scale_permille;

  // Do not unlink the old shared memory file here; Java may still be reading it and deletes it after remapping.
  channel_->Send(Message{msg::kResized, request_id,
                         BodyWriter()
                             .Str(region)
                             .I32(physical_width)
                             .I32(physical_height)
                             .I32(logical_width)
                             .I32(logical_height)
                             .I32(scale_permille)
                             .Take()});

  if (scale_changed) {
    // Triggered when moving between HiDPI and standard monitors so CEF re-queries GetScreenInfo.
    browser_->GetHost()->NotifyScreenInfoChanged();
  }
  browser_->GetHost()->WasResized();
  // Windowed mode: fit the native child window to the Java host container while keeping shared-memory resize unified.
  if (windowed_) FitChildWindowToParent(NativeWindowOf(browser_));
}

void BrowserClient::DoExecuteJs(std::string code,
                                std::string source_url,
                                int start_line,
                                uint32_t request_id) {
  js_.ExecuteJavaScript(browser_, code, source_url, start_line, request_id);
}

void BrowserClient::DoExecuteFrameJs(std::string frame_id, std::string code,
                                     std::string source_url, int start_line,
                                     uint32_t request_id) {
  CefRefPtr<CefFrame> frame = !browser_ ? nullptr : frame_id.empty()
      ? browser_->GetMainFrame() : browser_->GetFrameByIdentifier(frame_id);
  js_.ExecuteFrameJavaScript(frame, code, source_url, start_line, request_id);
}

void BrowserClient::DoDevToolsCall(std::string method,
                                   std::string params_json,
                                   uint32_t request_id) {
  devtools_->Call(browser_, method, params_json, request_id);
}

void BrowserClient::DoJsObjectOp(int64_t handle,
                                 int op,
                                 std::string name,
                                 std::vector<JsValue> args,
                                 uint32_t request_id) {
  js_.ObjectOp(browser_, handle, op, name, args, request_id);
}

void BrowserClient::DoReleaseJsHandle(int64_t handle, uint32_t request_id) {
  js_.ReleaseHandle(browser_, handle, request_id);
}

void BrowserClient::DoDomCall(int64_t target,
                              uint16_t op,
                              std::vector<DomValue> args,
                              uint32_t request_id) {
  dom_.Call(browser_, target, op, args, request_id);
}

void BrowserClient::DoDomRelease(std::vector<int64_t> handles, uint32_t request_id) {
  dom_.Release(browser_, handles, request_id);
}

void BrowserClient::DoJsCallResult(int64_t call_id,
                                   bool ok,
                                   JsValue value,
                                   std::string error,
                                   uint32_t request_id) {
  js_.CompleteCall(browser_, call_id, ok, value, error, request_id);
}

// Runs on the file thread without touching CEF objects. Reads the actual bound remote debugging port
// from DevToolsActivePort in the cache directory (Chromium may pick an alternate port if the requested one is busy).
void BrowserClient::DoDevTools(uint32_t request_id) {
  if (devtools_port_ <= 0) {
    channel_->Send(Message{msg::kDevToolsInfo, request_id,
                           BodyWriter().I32(0).Str("").Str("").Take()});
    return;
  }
  int port = devtools_port_;
  std::string browser_path;
  ReadDevToolsActivePort(cache_directory_, &port, &browser_path);
  const std::string url = "http://127.0.0.1:" + std::to_string(port);
  channel_->Send(Message{msg::kDevToolsInfo, request_id,
                         BodyWriter().I32(port).Str(url).Str(browser_path).Take()});
}

// ---------------------------------------------------------------- History navigation & reload

void BrowserClient::DoGoBack(uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  // CEF safely ignores GoBack() when history cannot go back; UI button state is driven by LOADING_STATE events.
  FinishNavigationWait("Navigation superseded by a history navigation request");
  if (browser_->CanGoBack()) js_dialogs_->CancelScriptDialogs();
  browser_->GoBack();
  channel_->SendOk(request_id);
}

void BrowserClient::DoGoForward(uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  FinishNavigationWait("Navigation superseded by a history navigation request");
  if (browser_->CanGoForward()) js_dialogs_->CancelScriptDialogs();
  browser_->GoForward();
  channel_->SendOk(request_id);
}

// ignore_cache=true performs a hard reload (equivalent to Shift+Reload, bypassing HTTP cache).
void BrowserClient::DoReload(bool ignore_cache, uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  FinishNavigationWait("Navigation superseded by a reload request");
  js_dialogs_->CancelScriptDialogs();
  if (ignore_cache) {
    browser_->ReloadIgnoreCache();
  } else {
    browser_->Reload();
  }
  channel_->SendOk(request_id);
}

void BrowserClient::DoStopLoad(uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  FinishNavigationWait("Navigation loading stopped");
  browser_->StopLoad();
  channel_->SendEvent(msg::kNavigationStopped, BodyWriter().Str(last_main_url_).Take());
  channel_->SendOk(request_id);
}

// Executes the deferred in-place navigation scheduled from OnBeforePopup.
void BrowserClient::DoOpenUrl(std::string url) {
  if (!browser_) {
    return;
  }
  browser_->GetMainFrame()->LoadURL(url);
}

// ---------------------------------------------------------------- Zoom

// Re-applies the remembered zoom level for the current URL whenever the main-frame address changes.
// CefBrowserHost::SetZoomLevel applies only to the active page and resets across cross-origin navigations,
// so we persist per-origin and per-browser zoom factors here and restore them on navigation.
void BrowserClient::ApplyZoomForCurrentUrl() {
  if (!browser_) {
    return;
  }
  double factor = zoom_default_factor_;
  if (zoom_mode_ == ZoomMode::kPerBrowser) {
    factor = zoom_browser_factor_;
  } else {
    const std::string origin = OriginOf(browser_->GetMainFrame()->GetURL().ToString());
    auto found = zoom_by_origin_.find(origin);
    if (found != zoom_by_origin_.end()) {
      factor = found->second;
    }
  }
  browser_->GetHost()->SetZoomLevel(ZoomFactorToLevel(factor));
  if (std::abs(factor - zoom_last_reported_) > 1e-9) {
    zoom_last_reported_ = factor;
    channel_->SendEvent(msg::kZoomChanged, BodyWriter().F64(factor).Take());
  }
}

// Sends ZOOM_LEVEL using the live zoom level queried from the engine so external adjustments
// (such as Ctrl+Wheel) are accurately reflected.
void BrowserClient::SendZoomLevel(uint32_t request_id) {
  const double factor = ZoomLevelToFactor(browser_->GetHost()->GetZoomLevel());
  Message response;
  response.type = msg::kZoomLevel;
  response.request_id = request_id;
  response.body = BodyWriter()
                      .F64(factor)
                      .F64(zoom_default_factor_)
                      .U8(zoom_enabled_ ? 1 : 0)
                      .I32(int32_t(zoom_mode_))
                      .Take();
  channel_->Send(response);
}

void BrowserClient::DoZoomGet(uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  SendZoomLevel(request_id);
}

// factor <= 0.0 resets to the configured default zoom factor.
void BrowserClient::DoZoomSet(double factor, uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  if (!zoom_enabled_) {
    // When zoom is disabled, leave the level unchanged and report the current zoom state.
    SendZoomLevel(request_id);
    return;
  }
  if (factor <= 0.0) {
    factor = zoom_default_factor_;
  }
  if (zoom_mode_ == ZoomMode::kPerBrowser) {
    zoom_browser_factor_ = factor;
  } else {
    zoom_by_origin_[OriginOf(browser_->GetMainFrame()->GetURL().ToString())] = factor;
  }
  browser_->GetHost()->SetZoomLevel(ZoomFactorToLevel(factor));
  if (std::abs(factor - zoom_last_reported_) > 1e-9) {
    zoom_last_reported_ = factor;
    channel_->SendEvent(msg::kZoomChanged, BodyWriter().F64(factor).Take());
  }
  SendZoomLevel(request_id);
}

// Zoom in, zoom out, or reset using CEF's standard browser menu zoom presets, then record the resulting
// engine zoom factor so subsequent navigations preserve it.
void BrowserClient::DoZoomCommand(int command, uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  if (!zoom_enabled_) {
    SendZoomLevel(request_id);
    return;
  }
  cef_zoom_command_t cef_command;
  switch (command) {
    case 0:
      cef_command = CEF_ZOOM_COMMAND_OUT;
      break;
    case 1:
      cef_command = CEF_ZOOM_COMMAND_RESET;
      break;
    case 2:
      cef_command = CEF_ZOOM_COMMAND_IN;
      break;
    default:
      channel_->SendError(request_id, "Unknown zoom command: " + std::to_string(command));
      return;
  }
  browser_->GetHost()->Zoom(cef_command);
  const double factor = ZoomLevelToFactor(browser_->GetHost()->GetZoomLevel());
  if (zoom_mode_ == ZoomMode::kPerBrowser) {
    zoom_browser_factor_ = factor;
  } else {
    zoom_by_origin_[OriginOf(browser_->GetMainFrame()->GetURL().ToString())] = factor;
  }
  if (std::abs(factor - zoom_last_reported_) > 1e-9) {
    zoom_last_reported_ = factor;
    channel_->SendEvent(msg::kZoomChanged, BodyWriter().F64(factor).Take());
  }
  SendZoomLevel(request_id);
}

// Updates zoom mode, enabled flag, and default zoom factor in a single atomic request.
// Disabling zoom resets the active zoom level back to the default factor.
void BrowserClient::DoZoomConfig(int mode,
                                 bool enabled,
                                 double default_factor,
                                 uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  zoom_mode_ = mode == 1 ? ZoomMode::kPerBrowser : ZoomMode::kPerOrigin;
  zoom_enabled_ = enabled;
  if (default_factor > 0.0) {
    zoom_default_factor_ = default_factor;
  }
  if (!enabled) {
    zoom_by_origin_.clear();
    zoom_browser_factor_ = zoom_default_factor_;
    browser_->GetHost()->SetZoomLevel(ZoomFactorToLevel(zoom_default_factor_));
    if (std::abs(zoom_default_factor_ - zoom_last_reported_) > 1e-9) {
      zoom_last_reported_ = zoom_default_factor_;
      channel_->SendEvent(msg::kZoomChanged, BodyWriter().F64(zoom_default_factor_).Take());
    }
  } else {
    ApplyZoomForCurrentUrl();
  }
  SendZoomLevel(request_id);
}

// ---------------------------------------------------------------- Find in page

// Tracks the active search query and case-sensitivity flag for incremental find-next operations.
void BrowserClient::DoFind(std::string text,
                           bool forward,
                           bool match_case,
                           bool find_next,
                           uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  find_text_ = text;
  find_match_case_ = match_case;
  find_active_ = !text.empty();
  browser_->GetHost()->Find(text, forward, match_case, find_next);
  channel_->SendOk(request_id);
}

void BrowserClient::DoFindStop(bool clear_selection, uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  find_active_ = false;
  find_text_.clear();
  browser_->GetHost()->StopFinding(clear_selection);
  channel_->SendOk(request_id);
}

// ---------------------------------------------------------------- Fullscreen & HTTP cache

void BrowserClient::DoFullscreenExit(uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  // Pass will_cause_resize=false: in off-screen mode viewport dimensions are negotiated separately by Java.
  browser_->GetHost()->ExitFullscreen(false);
  channel_->SendOk(request_id);
}

// Clears the HTTP cache asynchronously and replies OK upon completion.
void BrowserClient::DoCacheClear(uint32_t request_id) {
  CefRefPtr<CefRequestContext> context = RequestContext();
  if (!context) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  context->ClearHttpCache(new CompletionThenOk(channel_, request_id));
}

void BrowserClient::AttachRequestContext(CefRefPtr<CefRequestContext> context) {
  service_context_ = context;
  autofill_.SetServiceContext(context);
  extensions_.SetServiceContext(context);
  net_.SetRequestContext(context);
  cast_->SetRequestContext(context);
}

void BrowserClient::DetachRequestContext() {
  service_context_ = nullptr;
  autofill_.SetServiceContext(nullptr);
  extensions_.SetServiceContext(nullptr);
  net_.SetRequestContext(nullptr);
  cast_->SetRequestContext(nullptr);
}

CefRefPtr<CefRequestContext> BrowserClient::RequestContext() {
  if (browser_) return browser_->GetHost()->GetRequestContext();
  return service_context_;
}

// ---------------------------------------------------------------- Permissions

void BrowserClient::DoPermissionConfig(bool handled, int default_result, uint32_t request_id) {
  permission_handled_ = handled;
  permission_default_result_ = default_result;
  channel_->SendOk(request_id);
}

// result matches cef_permission_request_result_t: 0 = ACCEPT, 1 = DENY, 2 = DISMISS, 3 = IGNORE.
// Media access permissions support ACCEPT (with bitmask `allowed`) and DENY.
void BrowserClient::DoPermissionResult(int64_t permission_id,
                                       int result,
                                       uint32_t allowed,
                                       uint32_t request_id) {
  auto media = media_permissions_.find(permission_id);
  if (media != media_permissions_.end()) {
    CefRefPtr<CefMediaAccessCallback> callback = media->second;
    media_permissions_.erase(media);
    if (result == 0) {
      callback->Continue(allowed);
    } else {
      callback->Cancel();
    }
    channel_->SendOk(request_id);
    return;
  }
  auto prompt = prompt_permissions_.find(permission_id);
  if (prompt != prompt_permissions_.end()) {
    CefRefPtr<CefPermissionPromptCallback> callback = prompt->second;
    prompt_permissions_.erase(prompt);
    for (auto it = prompt_id_map_.begin(); it != prompt_id_map_.end(); ++it) {
      if (it->second == permission_id) {
        prompt_id_map_.erase(it);
        break;
      }
    }
    callback->Continue(cef_permission_request_result_t(result));
    channel_->SendOk(request_id);
    return;
  }
  // If not found, the prompt was already invalidated (navigation or browser close); simply reply OK.
  channel_->SendOk(request_id);
}

// ---------------------------------------------------------------- Audio

// Returning true activates CEF audio stream interception.
// Note: once CefAudioHandler intercepts the stream, CEF mutes default system speaker output for this
// browser, so GetAudioHandler returns this handler only when Java explicitly enables audio observation.
bool BrowserClient::GetAudioParameters(CefRefPtr<CefBrowser> browser,
                                       CefAudioParameters& params) {
  return true;
}

void BrowserClient::OnAudioStreamStarted(CefRefPtr<CefBrowser> browser,
                                         const CefAudioParameters& params,
                                         int channels) {
  audio_playing_ = true;
  channel_->SendEvent(msg::kAudioState, BodyWriter()
                                           .U8(1)
                                           .I32(params.sample_rate)
                                           .I32(channels)
                                           .Take());
}

// Called at audio packet rate (tens to hundreds of times per second); intentionally a no-op because
// we only observe stream start/stop state rather than forwarding raw PCM buffers over IPC.
void BrowserClient::OnAudioStreamPacket(CefRefPtr<CefBrowser> browser,
                                        const float** data,
                                        int frames,
                                        int64_t pts) {}

void BrowserClient::OnAudioStreamStopped(CefRefPtr<CefBrowser> browser) {
  audio_playing_ = false;
  channel_->SendEvent(msg::kAudioState, BodyWriter().U8(0).I32(0).I32(0).Take());
}

void BrowserClient::OnAudioStreamError(CefRefPtr<CefBrowser> browser,
                                       const CefString& message) {
  audio_playing_ = false;
  fprintf(stderr, "[vlxhost] Audio stream error: %s\n", message.ToString().c_str());
  channel_->SendEvent(msg::kAudioState, BodyWriter().U8(0).I32(0).I32(0).Take());
}

// ---------------------------------------------------------------- Screen capture
//
// See capture_service.h and capture_shim.h for architecture details. BrowserClient simply routes
// control requests from Java and IPC notifications from the renderer to CaptureService.

bool BrowserClient::HandleCaptureMessage(CefRefPtr<CefBrowser> browser,
                                         CefRefPtr<CefFrame> frame,
                                         CefRefPtr<CefProcessMessage> message) {
  const std::string name = message->GetName().ToString();
  CefRefPtr<CefListValue> args = message->GetArgumentList();
  if (name == capmsg::kRequest) {
    capture_.OnPageRequest(frame, std::strtoll(args->GetString(0).ToString().c_str(), nullptr, 10),
                           args->GetString(1).ToString() == "1");
    return true;
  }
  if (name == capmsg::kStarted) {
    capture_.OnSessionStarted(std::strtoll(args->GetString(0).ToString().c_str(), nullptr, 10),
                              args->GetString(1).ToString() == "1");
    return true;
  }
  if (name == capmsg::kEnded) {
    capture_.OnSessionEnded(std::strtoll(args->GetString(0).ToString().c_str(), nullptr, 10));
    return true;
  }
  if (name == capmsg::kFailed) {
    capture_.OnRequestFailed(std::strtoll(args->GetString(0).ToString().c_str(), nullptr, 10),
                             args->GetString(1).ToString(), args->GetString(2).ToString());
    return true;
  }
  return false;
}

void BrowserClient::DoCaptureConfig(bool handled, uint32_t request_id) {
  capture_.SetHandled(handled);
  channel_->SendOk(request_id);
}

void BrowserClient::DoCaptureSources(uint32_t request_id) {
  capture_.SendSources(request_id);
}

void BrowserClient::DoCaptureDecision(int64_t call_id, int action, std::string source_id,
                                      bool audio, uint32_t request_id) {
  capture_.DeliverDecision(browser_, call_id, action, source_id, audio, request_id);
}

void BrowserClient::DoCaptureStop(int64_t session_id, uint32_t request_id) {
  capture_.Stop(browser_, session_id, request_id);
}

void BrowserClient::DoCapturePermission(bool request_access, uint32_t request_id) {
  capture_.SendPermission(request_id, request_access);
}

void BrowserClient::SendAudioInfo(uint32_t request_id) {
  Message response;
  response.type = msg::kAudioInfo;
  response.request_id = request_id;
  response.body = BodyWriter()
                      .U8(browser_->GetHost()->IsAudioMuted() ? 1 : 0)
                      .U8(audio_playing_ ? 1 : 0)
                      .U8(audio_observed_ ? 1 : 0)
                      .Take();
  channel_->Send(response);
}

void BrowserClient::DoAudioConfig(bool muted, bool observe, uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  browser_->GetHost()->SetAudioMuted(muted);
  if (observe != audio_observed_) {
    audio_observed_ = observe;
    if (!observe) {
      // Clear audio_playing_ when disabling observation since OnAudioStreamStopped will no longer fire.
      audio_playing_ = false;
    }
    // Note: CEF queries GetAudioHandler when creating the browser; toggling observation should be configured before loading pages.
  }
  SendAudioInfo(request_id);
}

// ---------------------------------------------------------------- Context menu item model

void BrowserClient::DoMenuConfig(bool provide_model, int64_t timeout_ms, uint32_t request_id) {
  if (menu_generation_ == INT64_MAX) {
    channel_->SendError(request_id, "Menu generation counter exhausted");
    return;
  }
  CancelMenus(4);
  ++menu_generation_;
  menu_model_provided_ = provide_model;
  menu_timeout_ms_ = timeout_ms;
  // Include the new generation in the ACK so Java can discard stale menu model events queued prior to this update.
  channel_->Send(Message{msg::kOk, request_id, BodyWriter().I64(menu_generation_).Take()});
}

void BrowserClient::DoMenuResult(int64_t menu_id, int64_t generation,
                                 int command_id, int event_flags, uint32_t request_id) {
  auto found = pending_menus_.find(menu_id);
  if (found == pending_menus_.end() ||
      (generation != 0 && found->second.generation != generation)) {
    channel_->SendError(request_id, "Context menu request has ended or generation is stale");
    return;
  }
  if (command_id != -1 && found->second.selectable_commands.count(command_id) == 0) {
    channel_->SendError(request_id, "Command is not selectable in the current context menu");
    return;
  }
  const PendingMenu menu = std::move(found->second);
  pending_menus_.erase(found);
  channel_->SendEvent(msg::kContextMenuClosed,
      BodyWriter().I64(menu_id).I64(menu.generation).U8(0).Take());
  if (command_id == -1) menu.callback->Cancel();
  else menu.callback->Continue(command_id, cef_event_flags_t(event_flags));
  channel_->SendOk(request_id);
}

void BrowserClient::ExpireMenu(int64_t menu_id) {
  auto found = pending_menus_.find(menu_id);
  if (found == pending_menus_.end()) return;
  const PendingMenu menu = std::move(found->second);
  pending_menus_.erase(found);
  channel_->SendEvent(msg::kContextMenuClosed,
      BodyWriter().I64(menu_id).I64(menu.generation).U8(2).Take());
  menu.callback->Cancel();
}

void BrowserClient::CancelMenus(uint8_t reason) {
  // Remove entries from pending_menus_ before emitting events or invoking CEF to prevent re-entrant double completion.
  auto menus = std::move(pending_menus_);
  pending_menus_.clear();
  for (const auto& [id, menu] : menus) {
    channel_->SendEvent(msg::kContextMenuClosed,
        BodyWriter().I64(id).I64(menu.generation).U8(reason).Take());
    menu.callback->Cancel();
  }
}

void BrowserClient::CancelMenusForFrame(const std::string& frame_id, uint8_t reason) {
  std::vector<std::pair<int64_t, PendingMenu>> canceled;
  for (auto it = pending_menus_.begin(); it != pending_menus_.end();) {
    if (it->second.frame_id != frame_id) { ++it; continue; }
    canceled.emplace_back(it->first, std::move(it->second));
    it = pending_menus_.erase(it);
  }
  for (const auto& [id, menu] : canceled) {
    channel_->SendEvent(msg::kContextMenuClosed,
        BodyWriter().I64(id).I64(menu.generation).U8(reason).Take());
    menu.callback->Cancel();
  }
}

// ---------------------------------------------------------------- Profile-level services

// Dispatches profile-level services (spellcheck, autofill, Chrome extensions) implemented in profile_services.cc.
void BrowserClient::DoProfileService(const Message& message) {
  switch (message.type) {
    case msg::kSpellCheck:
      spellcheck_.Handle(browser_, message);
      return;
    case msg::kAutofill:
      autofill_.Handle(browser_, message, reply_owner_);
      return;
    case msg::kExtensions:
      extensions_.Handle(browser_, message);
      return;
    case msg::kAutofillSuggestionPick: {
      BodyReader reader(message.body);
      const int32_t index = reader.I32();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Incomplete parameters");
        return;
      }
      autofill_suggestions_->Pick(index, message.request_id);
      return;
    }
    default:
      channel_->SendError(message.request_id,
                          "Unexpected message type: " + std::to_string(message.type));
      return;
  }
}

// ---------------------------------------------------------------- Built-in PDF viewer

// Controlled via Chromium's plugins.always_open_pdf_externally preference: when true,
// PDFs trigger a download instead of rendering inline.
void BrowserClient::DoPdfViewer(bool enabled, uint32_t request_id) {
  // Profile service channels have no CefBrowser; use the profile's CefRequestContext directly.
  CefRefPtr<CefRequestContext> context = RequestContext();
  if (!context) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  const CefString name = "plugins.always_open_pdf_externally";
  if (!context->HasPreference(name)) {
    channel_->SendError(request_id,
                        "Preference plugins.always_open_pdf_externally is not available in this Chromium version");
    return;
  }
  if (!context->CanSetPreference(name)) {
    channel_->SendError(request_id, "Preference plugins.always_open_pdf_externally cannot be modified");
    return;
  }
  // Always construct a typed boolean CefValue rather than an untyped CefValue::Create() (VTYPE_NULL),
  // which SetPreference rejects with "Trying to set a preference of type BOOLEAN to value of type NULL".
  CefString error;
  CefRefPtr<CefValue> value = CefValue::Create();
  value->SetBool(!enabled);
  if (!context->SetPreference(name, value, error)) {
    channel_->SendError(request_id, "Failed to set PDF preference: " + error.ToString());
    return;
  }
  channel_->SendOk(request_id);
}

// ---------------------------------------------------------------- Miscellaneous browser operations

void BrowserClient::DoTouch(std::vector<CefTouchEvent> events, uint32_t request_id) {
  if (awaiting_first_paint_) {
    held_input_.push_back(base::BindOnce(&BrowserClient::DoTouch, this, std::move(events), request_id));
    return;
  }
  RunTouch(channel_, browser_, events, request_id);
}

void BrowserClient::DoBrowserOp(int op, std::string argument, uint32_t request_id) {
  // Also clear NetService's cached auth credentials so future challenges prompt again.
  if (op == static_cast<int>(BrowserOp::kClearHttpAuth)) net_.ClearAuthCache();
  // Profile service channels without a browser only support clearing HTTP auth cache and reading/writing preferences.
  if (!browser_ && service_context_ && op == static_cast<int>(BrowserOp::kClearHttpAuth)) {
    service_context_->ClearHttpAuthCredentials(new CompletionThenOk(channel_, request_id));
    return;
  }
  // Preferences are profile-scoped; operate on service_context_ when invoked on a profile service channel.
  if (!browser_ && service_context_ &&
      (op == static_cast<int>(BrowserOp::kPrefGet) || op == static_cast<int>(BrowserOp::kPrefSet))) {
    RunPreferenceOp(channel_, service_context_, BrowserOp(op), argument, request_id);
    return;
  }
  if (op == static_cast<int>(BrowserOp::kCloseWithBeforeUnload) && browser_) {
    before_unload_close_requested_ = true;
  }
  RunBrowserOp(channel_, browser_, BrowserOp(op), argument, favicon_url_, request_id);
}

// ---------------------------------------------------------------- Frame operations

void BrowserClient::DoFrameOp(int op,
                              std::string frame_id,
                              std::string argument,
                              uint32_t request_id) {
  if (op == static_cast<int>(FrameOp::kLoadUrl) && browser_) {
    CefRefPtr<CefFrame> frame = frame_id.empty() ? browser_->GetMainFrame()
        : browser_->GetFrameByIdentifier(frame_id);
    if (frame && frame->IsMain()) FinishNavigationWait("Navigation superseded by a frame navigation request");
  }
  RunFrameOp(channel_, browser_, FrameOp(op), frame_id, argument, request_id);
}

// ---------------------------------------------------------------- JavaScript dialogs

void BrowserClient::DoJsDialogConfig(bool handled, uint32_t request_id) {
  js_dialogs_->SetHandled(handled);
  channel_->SendOk(request_id);
}

void BrowserClient::DoJsDialogResult(int64_t dialog_id,
                                     int action,
                                     std::string text,
                                     uint32_t request_id) {
  if (action == static_cast<int>(JsDialogAction::kCancel)
      && js_dialogs_->IsBeforeUnloadDialog(dialog_id)) {
    before_unload_close_requested_ = false;
  }
  js_dialogs_->DeliverResult(dialog_id, JsDialogAction(action), text);
  channel_->SendOk(request_id);
}

// ---------------------------------------------------------------- Downloads & PDF printing

void BrowserClient::DoDownloadConfig(bool handled, uint32_t request_id) {
  downloads_->SetHandled(handled);
  channel_->SendOk(request_id);
}

void BrowserClient::DoDownloadDecision(int64_t download_id,
                                       bool proceed,
                                       std::string path,
                                       uint32_t request_id) {
  downloads_->DeliverDecision(download_id, proceed, path);
  channel_->SendOk(request_id);
}

void BrowserClient::DoDownloadControl(int64_t download_id, int action, uint32_t request_id) {
  if (action < 0 || action > 2) {
    channel_->SendError(request_id, "Unknown download action: " + std::to_string(action));
    return;
  }
  downloads_->Control(download_id, DownloadAction(action));
  channel_->SendOk(request_id);
}

// Asynchronous print-to-PDF; replies once the output file has been written.
void BrowserClient::DoPrintPdf(std::string path,
                               CefPdfPrintSettings settings,
                               uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  browser_->GetHost()->PrintToPDF(CefString(path), settings,
                                  new PdfPrintDone(channel_, request_id));
}

// ---------------------------------------------------------------- File dialogs & popup policy

// An empty paths list indicates user cancellation, which must be reported explicitly via Cancel()
// so the <input type="file"> element in the page does not stay blocked.
void BrowserClient::DoFileDialogResult(int64_t dialog_id,
                                       std::vector<CefString> paths,
                                       uint32_t request_id) {
  auto found = file_dialogs_.find(dialog_id);
  if (found == file_dialogs_.end()) {
    channel_->SendError(request_id, "No file dialog with ID " + std::to_string(dialog_id));
    return;
  }
  if (paths.size() > 1 && found->second.mode != FILE_DIALOG_OPEN_MULTIPLE) {
    channel_->SendError(request_id, "Current file dialog mode does not accept multiple paths");
    return;
  }
  CefRefPtr<CefFileDialogCallback> callback = found->second.callback;
  const FileDialogMode mode = found->second.mode;
  file_dialogs_.erase(found);
#if !defined(VLX_CEF_PATCHED)
  // On stock unpatched CEF, selecting a folder triggers a tab-modal upload confirmation dialog that
  // has no host window in off-screen mode (hanging on macOS and crashing on Linux). Patched CEF
  // (Chromium patch 0004) bypasses that modal prompt; on unpatched builds, cancel cleanly instead.
  if (mode == FILE_DIALOG_OPEN_FOLDER && !paths.empty()) {
    callback->Cancel();
    channel_->SendError(request_id, "The current engine does not support this capability: folder upload requires the patched engine; canceled");
    return;
  }
#else
  (void)mode;
#endif
  if (paths.empty()) {
    callback->Cancel();
  } else {
    callback->Continue(paths);
  }
  channel_->SendOk(request_id);
}

void BrowserClient::DoFileDialogConfig(int operation, int64_t timeout_ms,
                                       uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is closed; cannot configure file dialog");
    return;
  }
  if (operation == 1) file_dialog_timeout_ms_ = timeout_ms;
  // op=0 probes async file dialog capability; manual reply handling is always supported.
  channel_->SendOk(request_id);
}

void BrowserClient::ExpireFileDialog(int64_t dialog_id) {
  auto found = file_dialogs_.find(dialog_id);
  if (found == file_dialogs_.end()) return;
  CefRefPtr<CefFileDialogCallback> callback = found->second.callback;
  file_dialogs_.erase(found);
  channel_->SendEvent(msg::kFileDialogClosed, BodyWriter().I64(dialog_id).U8(1).Take());
  callback->Cancel();
}

void BrowserClient::CancelFileDialogs(uint8_t reason) {
  // Clear file_dialogs_ before emitting events or invoking CEF to prevent re-entrant or late double completion.
  auto dialogs = std::move(file_dialogs_);
  file_dialogs_.clear();
  for (const auto& [id, dialog] : dialogs) {
    channel_->SendEvent(msg::kFileDialogClosed, BodyWriter().I64(id).U8(reason).Take());
    dialog.callback->Cancel();
  }
}

bool BrowserClient::StartDragging(CefRefPtr<CefBrowser> browser,
                                  CefRefPtr<CefDragData> drag_data,
                                  DragOperationsMask allowed_ops,
                                  int x,
                                  int y) {
  if (!drag_enabled_ || !drag_data) return false;   // Drag-and-drop disabled: tell the engine to abort the drag
  // Mirror cefclient's OSR drag flow: clone a mutable copy of drag_data and reset file contents.
  page_drag_data_ = drag_data->Clone();
  page_drag_data_->ResetFileContents();
  page_drag_allowed_ = allowed_ops;
  page_drag_operation_ = DRAG_OPERATION_NONE;
  page_drag_ = true;
  CefMouseEvent event;
  event.x = x;
  event.y = y;
  browser->GetHost()->DragTargetDragEnter(page_drag_data_, event, allowed_ops);
  browser->GetHost()->DragTargetDragOver(event, allowed_ops);
  return true;
}

void BrowserClient::UpdateDragCursor(CefRefPtr<CefBrowser> browser, DragOperation operation) {
  page_drag_operation_ = operation;
}

bool BrowserClient::HandlePageDragMouse(int kind, const CefMouseEvent& event) {
  if (!page_drag_ || !browser_) return false;
  CefRefPtr<CefBrowserHost> host = browser_->GetHost();
  if (kind == kMouseMove) {
    host->DragTargetDragOver(event, page_drag_allowed_);
    return true;
  }
  if (kind == kMouseRelease || kind == kMouseLeave) {
    if (kind == kMouseRelease) {
      host->DragTargetDragOver(event, page_drag_allowed_);
      host->DragTargetDrop(event);
    } else {
      host->DragTargetDragLeave();
    }
    host->DragSourceEndedAt(event.x, event.y, kind == kMouseRelease ? page_drag_operation_ : DRAG_OPERATION_NONE);
    host->DragSourceSystemDragEnded();
    page_drag_ = false;
    page_drag_data_ = nullptr;
    return true;
  }
  return false;
}

void BrowserClient::DoDragConfig(bool enabled, uint32_t request_id) {
  drag_enabled_ = enabled;
  if (!enabled && page_drag_ && browser_) {
    // Disabled mid-drag: treat as drag-leave and finalize the drag source.
    browser_->GetHost()->DragTargetDragLeave();
    browser_->GetHost()->DragSourceSystemDragEnded();
    page_drag_ = false;
    page_drag_data_ = nullptr;
  }
  channel_->SendOk(request_id);
}

void BrowserClient::DoInjectCssConfig(bool enabled, uint32_t request_id) {
  inject_css_hook_ = enabled;
  channel_->SendOk(request_id);
}

std::string BrowserClient::AskInjectCss(CefRefPtr<CefFrame> frame) {
  int64_t request;
  auto decision = std::make_shared<std::promise<std::string>>();
  std::future<std::string> answer = decision->get_future();
  {
    std::lock_guard<std::mutex> lock(popup_mutex_);
    request = next_popup_request_++;
    css_waits_[request] = decision;
  }
  channel_->SendEvent(msg::kInjectCssRequest, BodyWriter()
                                                  .I64(request)
                                                  .Str(frame->GetIdentifier().ToString())
                                                  .U8(frame->IsMain() ? 1 : 0)
                                                  .Str(frame->GetURL().ToString())
                                                  .Str(frame->GetName().ToString())
                                                  .Take());
  const bool answered = answer.wait_for(std::chrono::seconds(5)) == std::future_status::ready;
  {
    std::lock_guard<std::mutex> lock(popup_mutex_);
    css_waits_.erase(request);
  }
  return answered ? answer.get() : std::string();
}

void BrowserClient::DoStartNavigationConfig(bool enabled, uint32_t request_id) {
  start_navigation_hook_ = enabled;
  channel_->SendOk(request_id);
}

void BrowserClient::DoSetPopupPolicy(int policy, uint32_t request_id) {
  if (policy == int(PopupPolicy::kCreate) && !popup_factory_) {
    channel_->SendError(request_id, "Only engine-managed browsers can create native popups");
    return;
  }
  if (policy != int(PopupPolicy::kNavigateInPlace) && policy != int(PopupPolicy::kBlock) &&
      policy != int(PopupPolicy::kCreate)) {
    channel_->SendError(request_id, "Unknown popup policy: " + std::to_string(policy));
    return;
  }
  popup_policy_ = PopupPolicy(policy);
  channel_->SendOk(request_id);
}

// ---------------------------------------------------------------- Drag & drop (OS files dragged into page)

// Handles external OS file drag-and-drop into the page via CEF's four-phase target sequence:
// DragTargetDragEnter -> DragTargetDragOver -> DragTargetDrop (or DragTargetDragLeave).
void BrowserClient::DoDragEnter(std::vector<std::pair<std::string, std::string>> files,
                                int x, int y, int modifiers, int allowed_operations,
                                uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  drag_data_ = CefDragData::Create();
  for (const auto& file : files) {
    drag_data_->AddFile(file.first, file.second);
  }
  drag_allowed_operations_ = cef_drag_operations_mask_t(allowed_operations);

  CefMouseEvent event;
  event.x = x;
  event.y = y;
  event.modifiers = uint32_t(modifiers);
  browser_->GetHost()->DragTargetDragEnter(drag_data_, event, drag_allowed_operations_);
  channel_->SendOk(request_id);
}

void BrowserClient::DoDragOver(int x, int y, int modifiers, int allowed_operations,
                               uint32_t request_id) {
  if (!browser_ || !drag_data_) {
    channel_->SendError(request_id, "No active drag-enter session");
    return;
  }
  CefMouseEvent event;
  event.x = x;
  event.y = y;
  event.modifiers = uint32_t(modifiers);
  browser_->GetHost()->DragTargetDragOver(event, cef_drag_operations_mask_t(allowed_operations));
  channel_->SendOk(request_id);
}

void BrowserClient::DoDragLeave(uint32_t request_id) {
  if (!browser_) {
    channel_->SendError(request_id, "Browser is not created yet");
    return;
  }
  if (drag_data_) {
    browser_->GetHost()->DragTargetDragLeave();
    drag_data_ = nullptr;
  }
  channel_->SendOk(request_id);
}

void BrowserClient::DoDragDrop(int x, int y, int modifiers, uint32_t request_id) {
  if (!browser_ || !drag_data_) {
    channel_->SendError(request_id, "No active drag-enter session");
    return;
  }
  CefMouseEvent event;
  event.x = x;
  event.y = y;
  event.modifiers = uint32_t(modifiers);
  browser_->GetHost()->DragTargetDrop(event);
  // DragSourceSystemDragEnded is only for drags initiated inside the page; for external drops, DragTargetDrop completes the session.
  drag_data_ = nullptr;
  channel_->SendOk(request_id);
}

void BrowserClient::DoShutdown(std::string reason, uint32_t request_id) {
  before_unload_close_requested_ = false;
  shutdown_requested_ = true;
  FinishNavigationWait("Browser is closing");
  if (request_id != 0) {
    channel_->SendOk(request_id);
  }
  channel_->SendEvent(msg::kHostExiting, BodyWriter().Str(reason).Take());
  fprintf(stderr, "[vlxhost] Shutting down: %s\n", reason.c_str());

  if (browser_) {
    // Close the browser cleanly and quit the message loop from OnBeforeClose.
    browser_->GetHost()->CloseBrowser(true);
  } else if (BrowserRegistry::Get().ShouldQuitWhenIdle()) {
    CefQuitMessageLoop();
  }
}

}  // namespace vlx
