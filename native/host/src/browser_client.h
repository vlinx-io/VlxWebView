// CEF client: handles off-screen frame rendering, forwards lifecycle events to Java,
// and dispatches requests from Java into CEF calls.

#ifndef VLXHOST_BROWSER_CLIENT_H_
#define VLXHOST_BROWSER_CLIENT_H_

#include <atomic>
#include <cstdint>
#include <functional>
#include <future>
#include <map>
#include <set>
#include <mutex>
#include <string>
#include <vector>

#include "include/base/cef_callback.h"
#include "include/cef_audio_handler.h"
#include "include/cef_client.h"
#include "include/cef_context_menu_handler.h"
#include "include/cef_dialog_handler.h"
#include "include/cef_display_handler.h"
#include "include/cef_download_handler.h"
#include "include/cef_drag_data.h"
#include "include/cef_find_handler.h"
#include "include/cef_focus_handler.h"
#include "include/cef_frame_handler.h"
#include "include/cef_keyboard_handler.h"
#include "include/cef_life_span_handler.h"
#include "include/cef_load_handler.h"
#include "include/cef_permission_handler.h"
#include "include/cef_render_handler.h"
#include "include/cef_request_handler.h"

#include "browser_ops.h"
#include "capture_service.h"
#include "control_channel.h"
#include "dom_service.h"
#include "download_service.h"
#include "focus_service.h"
#include "frame_ops.h"
#include "frame_writer.h"
#if defined(__APPLE__)
#include "gpu_surface_mac.h"
#endif
#include "js_dialog_service.h"
#include "include/cef_command_line.h"

#include "cast_service.h"
#include "devtools_service.h"
#include "engine_spec.h"
#include "js_service.h"
#include "sync_call.h"
#include "net_service.h"
#include "profile_services.h"
#include "scheme_service.h"

namespace vlx {

// Returns the main frame identifier if the origin is same-origin with the main frame;
// otherwise returns the first matching same-origin frame, or an empty string if none matches.
// Used by origin-only callbacks (such as permissions) to resolve an associated frame.
std::string FrameIdForOrigin(CefRefPtr<CefBrowser> browser, const std::string& origin);

// Returns whether the given frame identifier refers to the main frame.
bool IsMainFrameId(CefRefPtr<CefBrowser> browser, const std::string& frame_id);

// Action to take when a page attempts to open a new window (target=_blank, window.open).
// Corresponds 1-to-1 with PopupPolicy on the Java side.
enum class PopupPolicy {
  // Navigate within the current browser instance. Default behavior that avoids
  // unresponsive clicks when popups are not hosted separately.
  kNavigateInPlace = 0,
  // Block the popup and notify Java so the caller can decide how to handle it
  // (e.g., by opening a separate Browser instance).
  kBlock = 1,
  // Engine mode: ask Java whether to create the popup; if approved, create a real
  // popup in the same process (preserving window.opener). Requires a popup factory.
  kCreate = 2,
};

// Scope at which zoom levels are remembered. Corresponds 1-to-1 with ZoomMode in Java.
enum class ZoomMode {
  // Remember per origin: setting a.com to 150%, navigating to b.com uses 100%,
  // and returning to a.com restores 150%.
  kPerOrigin = 0,
  // Remember per browser instance: every site opened in this browser uses the same zoom level.
  kPerBrowser = 1,
};

class BrowserClient : public CefClient,
                      public CefRenderHandler,
                      public CefLifeSpanHandler,
                      public CefLoadHandler,
                      public CefDisplayHandler,
                      public CefContextMenuHandler,
                      public CefDialogHandler,
                      public CefFrameHandler,
                      public CefRequestHandler,
                      public CefFindHandler,
                      public CefAudioHandler,
                      public CefPermissionHandler,
                      public CefKeyboardHandler {
 public:
  // shm_directory is the directory holding shared-memory files; a new region is
  // allocated here whenever the viewport size changes.
  // logical_width / logical_height are dimensions in logical pixels (DIP), and
  // scale_permille is the scale factor in thousandths (1000 = 1x, 2000 = 2x Retina).
  // cache_directory is the CEF cache directory; when remote debugging is enabled,
  // the active port is written to DevToolsActivePort under it. devtools_port is
  // the port requested on the command line (0 means disabled).
  // Supplied by HostApp before creating the browser.
  void SetEngine(const EngineSpec& engine) { engine_ = engine; }
  // Windowed mode (--vlx-windowed): set before browser creation. HostApp::CreateBrowserFor
  // creates a native child window instead of off-screen rendering when enabled.
  void SetWindowed(bool windowed) {
    windowed_ = windowed;
    focus_->SetWindowed(windowed);
  }
  bool windowed() const { return windowed_; }

  // Profile service client in engine mode: this client does not host a browser,
  // and instead performs page-independent operations on behalf of a Profile
  // (cookies, proxy, preferences, clearing HTTP and auth caches). Called on the UI thread.
  void AttachRequestContext(CefRefPtr<CefRequestContext> context);
  // Releases the context attached via AttachRequestContext (when the Profile is deleted),
  // after which profile services on this client are no longer available.
  void DetachRequestContext();

  // Used to create popups in engine mode: given logical size and scale factor,
  // allocates the popup's frame writer, control channel, and client (with the channel
  // already listening), and populates instance_id and both paths. Returns false and
  // writes error on failure. Called on the UI thread.
  struct PopupSlot {
    CefRefPtr<BrowserClient> client;
    std::string instance_id;
    std::string shm_path;
    std::string socket_path;
  };
  using PopupFactory = std::function<bool(int width, int height, int scale_permille, PopupSlot* out, std::string* error)>;
  void SetPopupFactory(PopupFactory factory) { popup_factory_ = std::move(factory); }

  // Returns the browser's request context when hosting a browser, or the context
  // supplied via AttachRequestContext for a profile-service client.
  CefRefPtr<CefRequestContext> RequestContext();

  // This token belongs to this BrowserClient's real Browser lifetime. It must
  // not be used as a future Profile service owner's token.
  const ControlChannel::ReplyOwner& reply_owner() const { return reply_owner_; }

  // Encodes injection rules as child-process command-line switches (comma-separated base64 entries).
  // Called by HostApp when spawning renderer processes.
  static void AppendInjectSwitches(CefRefPtr<CefCommandLine> command_line);

  BrowserClient(FrameWriter* frame_writer,
                ControlChannel* channel,
                std::string shm_directory,
                std::string cache_directory,
                int logical_width,
                int logical_height,
                int scale_permille,
                int devtools_port,
                bool trace_input);

  // CefClient
  CefRefPtr<CefRenderHandler> GetRenderHandler() override { return this; }
  CefRefPtr<CefLifeSpanHandler> GetLifeSpanHandler() override { return this; }
  CefRefPtr<CefLoadHandler> GetLoadHandler() override { return this; }
  CefRefPtr<CefDisplayHandler> GetDisplayHandler() override { return this; }
  CefRefPtr<CefContextMenuHandler> GetContextMenuHandler() override { return this; }
  CefRefPtr<CefDialogHandler> GetDialogHandler() override { return this; }
  CefRefPtr<CefKeyboardHandler> GetKeyboardHandler() override { return this; }
  CefRefPtr<CefFocusHandler> GetFocusHandler() override { return focus_; }
  CefRefPtr<CefFrameHandler> GetFrameHandler() override { return this; }
  CefRefPtr<CefRequestHandler> GetRequestHandler() override { return this; }
  CefRefPtr<CefFindHandler> GetFindHandler() override { return this; }
  CefRefPtr<CefDownloadHandler> GetDownloadHandler() override { return downloads_; }
  CefRefPtr<CefJSDialogHandler> GetJSDialogHandler() override { return js_dialogs_; }
  // Returned only when Java explicitly requests audio playback observation; see OnAudioStreamStarted.
  CefRefPtr<CefAudioHandler> GetAudioHandler() override {
    return audio_observed_ ? this : nullptr;
  }
  CefRefPtr<CefPermissionHandler> GetPermissionHandler() override { return this; }
  // Receives IPC messages sent from the renderer process (the browser <-> renderer channel,
  // distinct from the Java <-> host channel handled in HandleRequest).
  bool OnProcessMessageReceived(CefRefPtr<CefBrowser> browser,
                                CefRefPtr<CefFrame> frame,
                                CefProcessId source_process,
                                CefRefPtr<CefProcessMessage> message) override;

  // CefRenderHandler
  void GetViewRect(CefRefPtr<CefBrowser> browser, CefRect& rect) override;
  // Screen rectangle containing the view. In off-screen mode there is no native window,
  // so report the viewport rectangle itself.
  bool GetRootScreenRect(CefRefPtr<CefBrowser> browser, CefRect& rect) override;
  // Converts view coordinates to screen coordinates. In off-screen mode they are identical.
  bool GetScreenPoint(CefRefPtr<CefBrowser> browser,
                      int view_x,
                      int view_y,
                      int& screen_x,
                      int& screen_y) override;
  bool GetScreenInfo(CefRefPtr<CefBrowser> browser, CefScreenInfo& screen_info) override;
  // Invoked whenever the input caret or IME composition range moves in the page.
  // character_bounds gives the bounding rectangle of each character in logical pixels,
  // forwarded to Java so the IME candidate window can be positioned beside the caret.
  void OnImeCompositionRangeChanged(CefRefPtr<CefBrowser> browser,
                                    const CefRange& selected_range,
                                    const RectList& character_bounds) override;
  // Called when a popup widget (such as a <select> dropdown) is shown or hidden.
  // CEF renders popup widgets as a separate layer from the main view.
  void OnPopupShow(CefRefPtr<CefBrowser> browser, bool show) override;
  // Position and size of the popup layer within the page in logical pixels (DIP),
  // using the same coordinate space as GetViewRect.
  void OnPopupSize(CefRefPtr<CefBrowser> browser, const CefRect& rect) override;
  // HTML5 drag initiated inside the page. In off-screen mode there is no native OS drag loop,
  // so the host drives it internally: subsequent mouse moves become DragTargetDragOver, and
  // mouse release triggers DragTargetDrop followed by ending the drag source.
  // Returns false to cancel the drag when drag-and-drop is disabled.
  bool StartDragging(CefRefPtr<CefBrowser> browser,
                     CefRefPtr<CefDragData> drag_data,
                     DragOperationsMask allowed_ops,
                     int x,
                     int y) override;
  void UpdateDragCursor(CefRefPtr<CefBrowser> browser, DragOperation operation) override;

  void OnPaint(CefRefPtr<CefBrowser> browser,
               PaintElementType type,
               const RectList& dirty_rects,
               const void* buffer,
               int width,
               int height) override;
  // In shared-texture mode CEF delivers frames here as an IOSurface handle instead of
  // a pixel buffer pointer. Mutually exclusive with OnPaint: once
  // CefWindowInfo::shared_texture_enabled is set, only OnAcceleratedPaint is invoked.
  //
  // The IOSurface is borrowed from CEF's surface pool and is **valid only for the duration
  // of this callback** before returning to the pool for subsequent frames. It must be read
  // or blitted into our own texture immediately rather than retained for deferred rendering
  // (see the OnAcceleratedPaint documentation in cef_render_handler.h).
  //
  // Shared-texture rendering is currently implemented on macOS only.
#if defined(__APPLE__)
  void OnAcceleratedPaint(CefRefPtr<CefBrowser> browser,
                          PaintElementType type,
                          const RectList& dirty_rects,
                          const CefAcceleratedPaintInfo& info) override;

  // Diagnostic GPU probe: dumps the first few IOSurface frames to disk in shared-texture
  // mode to verify that the host receives valid rendered textures.
  void EnableGpuProbe(std::string dump_dir) { gpu_dump_dir_ = std::move(dump_dir); }

  // Enables shared-texture handoff: blits each frame into a host-owned IOSurface ring
  // and writes the ring surface IDs into the handoff file so Java can look up the shared
  // textures. On failure, writes the reason to error and returns false.
  bool EnableGpuHandoff(const std::string& handoff_path, std::string* error);
#endif

  // CefLifeSpanHandler
  void OnAfterCreated(CefRefPtr<CefBrowser> browser) override;
  bool DoClose(CefRefPtr<CefBrowser> browser) override;
  void OnBeforeClose(CefRefPtr<CefBrowser> browser) override;
  // Invoked for target=_blank links and window.open calls.
  bool OnBeforePopup(CefRefPtr<CefBrowser> browser,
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
                     bool* no_javascript_access) override;

  // CefLoadHandler
  void OnLoadingStateChange(CefRefPtr<CefBrowser> browser,
                            bool is_loading,
                            bool can_go_back,
                            bool can_go_forward) override;
  void OnLoadStart(CefRefPtr<CefBrowser> browser,
                   CefRefPtr<CefFrame> frame,
                   TransitionType transition_type) override;
  void OnLoadEnd(CefRefPtr<CefBrowser> browser,
                 CefRefPtr<CefFrame> frame,
                 int http_status_code) override;
  void OnLoadError(CefRefPtr<CefBrowser> browser,
                   CefRefPtr<CefFrame> frame,
                   ErrorCode error_code,
                   const CefString& error_text,
                   const CefString& failed_url) override;

  // CefDisplayHandler
  void OnMediaAccessChange(CefRefPtr<CefBrowser> browser,
                           bool has_video_access,
                           bool has_audio_access) override;
  bool OnContentsBoundsChange(CefRefPtr<CefBrowser> browser, const CefRect& new_bounds) override;
  bool OnBeforeBrowse(CefRefPtr<CefBrowser> browser,
                      CefRefPtr<CefFrame> frame,
                      CefRefPtr<CefRequest> request,
                      bool user_gesture,
                      bool is_redirect) override;
  void OnAddressChange(CefRefPtr<CefBrowser> browser,
                       CefRefPtr<CefFrame> frame,
                       const CefString& url) override;
  void OnTitleChange(CefRefPtr<CefBrowser> browser, const CefString& title) override;
  // Page content entered or exited fullscreen mode (e.g., via a video player's fullscreen button).
  void OnFullscreenModeChange(CefRefPtr<CefBrowser> browser, bool fullscreen) override;
  // Reports cursor shape changes (e.g., pointer over links, I-beam over text).
  bool OnCursorChange(CefRefPtr<CefBrowser> browser,
                      CefCursorHandle cursor,
                      cef_cursor_type_t type,
                      const CefCursorInfo& custom_cursor_info) override;
  // Invoked for each console.log / warn / error call in the page. Returning false allows
  // the engine to continue writing the message to its own log as usual.
  bool OnConsoleMessage(CefRefPtr<CefBrowser> browser,
                        cef_log_severity_t level,
                        const CefString& message,
                        const CefString& source,
                        int line) override;
  // Status bar text: link hover URLs as well as window.status assignments.
  void OnStatusMessage(CefRefPtr<CefBrowser> browser, const CefString& value) override;
  // Page loading progress, from 0.0 to 1.0.
  void OnLoadingProgressChange(CefRefPtr<CefBrowser> browser, double progress) override;
  // Page-declared favicon URLs changed. Records the first URL for on-demand download when Java requests it.
  void OnFaviconURLChange(CefRefPtr<CefBrowser> browser,
                          const std::vector<CefString>& icon_urls) override;

  // CefContextMenuHandler
  // Sends menu parameters to Java and suppresses CEF's built-in menu by clearing the model.
  void OnBeforeContextMenu(CefRefPtr<CefBrowser> browser,
                           CefRefPtr<CefFrame> frame,
                           CefRefPtr<CefContextMenuParams> params,
                           CefRefPtr<CefMenuModel> model) override;
  // Custom context menu rendering. Takes over only when Java explicitly requests the menu
  // item model; otherwise returns false to fall back to the default path (where the model
  // was already cleared in OnBeforeContextMenu, resulting in no native menu).
  bool RunContextMenu(CefRefPtr<CefBrowser> browser,
                      CefRefPtr<CefFrame> frame,
                      CefRefPtr<CefContextMenuParams> params,
                      CefRefPtr<CefMenuModel> model,
                      CefRefPtr<CefRunContextMenuCallback> callback) override;
  void OnContextMenuDismissed(CefRefPtr<CefBrowser> browser,
                              CefRefPtr<CefFrame> frame) override;

  // CefDialogHandler
  // Triggered by <input type=file> in the page. Returns true to handle the dialog ourselves
  // and retains the callback until Java replies.
  bool OnFileDialog(CefRefPtr<CefBrowser> browser,
                    FileDialogMode mode,
                    const CefString& title,
                    const CefString& default_file_path,
                    const std::vector<CefString>& accept_filters,
                    const std::vector<CefString>& accept_extensions,
                    const std::vector<CefString>& accept_descriptions,
                    CefRefPtr<CefFileDialogCallback> callback) override;

  // CefFrameHandler
  // A new frame (such as an iframe) was created in the page.
  void OnFrameCreated(CefRefPtr<CefBrowser> browser, CefRefPtr<CefFrame> frame) override;
  // Frame attached to a renderer process. Re-sends injection config here; see SendInjectUpdate.
  void OnFrameAttached(CefRefPtr<CefBrowser> browser, CefRefPtr<CefFrame> frame, bool reattached) override;
  // Frame was destroyed.
  void OnFrameDestroyed(CefRefPtr<CefBrowser> browser, CefRefPtr<CefFrame> frame) override;
  // Frame detached from its renderer process. Acts as the fallback for DOM handle cleanup:
  // during cross-process navigation the old renderer process is swapped out and cannot send
  // messages, so only the browser process observes detachment.
  void OnFrameDetached(CefRefPtr<CefBrowser> browser, CefRefPtr<CefFrame> frame) override;

  // CefRequestHandler
  // Renderer view is ready to receive messages for the page.
  void OnRenderViewReady(CefRefPtr<CefBrowser> browser) override;
  // Renderer process has not processed input events for 15 seconds. Returning false uses
  // default behavior (keep waiting) unless configured otherwise.
  bool OnRenderProcessUnresponsive(
      CefRefPtr<CefBrowser> browser,
      CefRefPtr<CefUnresponsiveProcessCallback> callback) override;
  void OnRenderProcessResponsive(CefRefPtr<CefBrowser> browser) override;
  // Renderer process crashed or was killed. Distinct from the host process exiting
  // (which reports HOST_EXITING).
  void OnRenderProcessTerminated(CefRefPtr<CefBrowser> browser,
                                 TerminationStatus status,
                                 int error_code,
                                 const CefString& error_string) override;
  // Consulted per resource request to obtain a custom handler. Returning nullptr uses
  // the default network path. Invoked on the IO thread.
  CefRefPtr<CefResourceRequestHandler> GetResourceRequestHandler(
      CefRefPtr<CefBrowser> browser,
      CefRefPtr<CefFrame> frame,
      CefRefPtr<CefRequest> request,
      bool is_navigation,
      bool is_download,
      const CefString& request_initiator,
      bool& disable_default_handling) override;
  // Server or proxy requested authentication. Invoked on the IO thread.
  bool GetAuthCredentials(CefRefPtr<CefBrowser> browser,
                          const CefString& origin_url,
                          bool isProxy,
                          const CefString& host,
                          int port,
                          const CefString& realm,
                          const CefString& scheme,
                          CefRefPtr<CefAuthCallback> callback) override;
  // TLS certificate error encountered. Invoked on the **UI thread** (unlike GetAuthCredentials).
  bool OnCertificateError(CefRefPtr<CefBrowser> browser,
                          cef_errorcode_t cert_error,
                          const CefString& request_url,
                          CefRefPtr<CefSSLInfo> ssl_info,
                          CefRefPtr<CefCallback> callback) override;
  // Server requested a client TLS certificate. Invoked on the UI thread.
  bool OnSelectClientCertificate(CefRefPtr<CefBrowser> browser,
                                 bool isProxy,
                                 const CefString& host,
                                 int port,
                                 const X509CertificateList& certificates,
                                 CefRefPtr<CefSelectClientCertificateCallback> callback)
      override;

  // CefFindHandler
  // Find-in-page result callback on the UI thread. Invoked multiple times per search;
  // finalUpdate is true on the final notification.
  void OnFindResult(CefRefPtr<CefBrowser> browser,
                    int identifier,
                    int count,
                    const CefRect& selectionRect,
                    int activeMatchOrdinal,
                    bool finalUpdate) override;

  // CefPermissionHandler
  // Page called getUserMedia requesting camera or microphone access. UI thread.
  bool OnRequestMediaAccessPermission(CefRefPtr<CefBrowser> browser,
                                      CefRefPtr<CefFrame> frame,
                                      const CefString& requesting_origin,
                                      uint32_t requested_permissions,
                                      CefRefPtr<CefMediaAccessCallback> callback) override;
  // Page requested permissions such as notifications or geolocation. UI thread.
  bool OnShowPermissionPrompt(CefRefPtr<CefBrowser> browser,
                              uint64_t prompt_id,
                              const CefString& requesting_origin,
                              uint32_t requested_permissions,
                              CefRefPtr<CefPermissionPromptCallback> callback) override;
  void OnDismissPermissionPrompt(CefRefPtr<CefBrowser> browser,
                                 uint64_t prompt_id,
                                 cef_permission_request_result_t result) override;

  // CefAudioHandler
  // Configures audio stream parameters; returning true starts delivering audio packets. UI thread.
  bool GetAudioParameters(CefRefPtr<CefBrowser> browser, CefAudioParameters& params) override;
  // Page started playing audio. Invoked on the **audio capture thread**, not the UI thread.
  void OnAudioStreamStarted(CefRefPtr<CefBrowser> browser,
                            const CefAudioParameters& params,
                            int channels) override;
  // One packet of PCM audio data. Invoked very frequently on the audio stream thread --
  // not forwarded to Java; used only to track whether audio is actively playing.
  void OnAudioStreamPacket(CefRefPtr<CefBrowser> browser,
                           const float** data,
                           int frames,
                           int64_t pts) override;
  void OnAudioStreamStopped(CefRefPtr<CefBrowser> browser) override;
  void OnAudioStreamError(CefRefPtr<CefBrowser> browser, const CefString& message) override;

  // CefKeyboardHandler
  // Receives only key events not consumed by the page, so shortcuts where the page
  // called preventDefault are not intercepted by us.
  bool OnKeyEvent(CefRefPtr<CefBrowser> browser,
                  const CefKeyEvent& event,
                  CefEventHandle os_event) override;

  // Handles an incoming request from Java. Called on the control channel reader thread
  // and posts work onto CEF's UI thread internally.
  void HandleRequest(const Message& message);

  // Invoked when the control channel disconnects: exits after a brief grace period
  // to avoid leaving orphaned host processes behind.
  void OnControlDisconnected();

  // Custom scheme service. main.mm registers its scheme factories after CEF initialization.
  SchemeService* scheme_service() { return &scheme_; }

 private:
  void DoNavigate(std::string url, uint32_t request_id);
  void DoNavigateAndWait(int64_t token, int timeout_ms, std::string url, uint32_t request_id);
  void DoCancelNavigationWait(int64_t token, uint32_t request_id);
  void ExpireNavigationWait(int64_t token);
  void FinishNavigationWait(const std::string& error);
  bool BeginNavigationWait(int64_t token, int timeout_ms, const std::string& url,
                            uint32_t request_id);
  uint32_t navigation_wait_request_ = 0;
  int64_t navigation_wait_token_ = 0;
  bool navigation_wait_started_ = false;
  bool navigation_wait_loaded_ = false;
  std::string navigation_wait_url_;
  // First mouse wheel event is sent with a short delay after priming with a zero-delta event; see DoMouse.
  void SendPrimedWheel(int x, int y, uint32_t modifiers, int delta_x, int delta_y);
  void DoMouse(int kind,
               int x,
               int y,
               int button,
               int click_count,
               int modifiers,
               int delta_x,
               int delta_y,
               uint32_t request_id);
  void DoKey(int kind, int windows_key_code, int native_key_code, int modifiers,
             int character, int unmodified_character, uint32_t request_id);
  void DoFocus(bool focused, uint32_t request_id);
  // surface_service is macOS-only: the Mach surface service name registered by Java; see surface_message_mac.h.
  void DoAttachWindow(int64_t parent, std::string surface_service, uint32_t request_id);
  void DoDetachWindow(uint32_t request_id);
  void DoImeSetComposition(std::string text,
                           std::vector<CefCompositionUnderline> underlines,
                           CefRange replacement_range,
                           CefRange selection_range,
                           uint32_t request_id);
  void DoImeCommitText(std::string text,
                       CefRange replacement_range,
                       int relative_cursor_pos,
                       uint32_t request_id);
  void DoImeFinishComposing(bool keep_selection, uint32_t request_id);
  void DoImeCancelComposition(uint32_t request_id);
  void DoResize(int logical_width, int logical_height, int scale_permille, uint32_t request_id);
  void DoExecuteJs(std::string code, std::string source_url, int start_line,
                    uint32_t request_id);
  void DoExecuteFrameJs(std::string frame_id, std::string code, std::string source_url,
                         int start_line, uint32_t request_id);
  void DoReleaseJsHandle(int64_t handle, uint32_t request_id);
  void DoJsCallResult(int64_t call_id, bool ok, JsValue value, std::string error,
                      uint32_t request_id);
  void DoDevTools(uint32_t request_id);
  void DoShutdown(std::string reason, uint32_t request_id);
  // Navigation history controls (back, forward, reload, stop); see protocol.h for action values.
  void DoGoBack(uint32_t request_id);
  void DoGoForward(uint32_t request_id);
  void DoReload(bool ignore_cache, uint32_t request_id);
  void DoStopLoad(uint32_t request_id);
  void DoFileDialogResult(int64_t dialog_id, std::vector<CefString> paths, uint32_t request_id);
  void DoFileDialogConfig(int operation, int64_t timeout_ms, uint32_t request_id);
  void ExpireFileDialog(int64_t dialog_id);
  void CancelFileDialogs(uint8_t reason);
  void DoSetPopupPolicy(int policy, uint32_t request_id);
  void DoDragEnter(std::vector<std::pair<std::string, std::string>> files,
                   int x, int y, int modifiers, int allowed_operations, uint32_t request_id);
  void DoDragOver(int x, int y, int modifiers, int allowed_operations, uint32_t request_id);
  void DoDragLeave(uint32_t request_id);
  void DoDragDrop(int x, int y, int modifiers, uint32_t request_id);
  void DoDomCall(int64_t target, uint16_t op, std::vector<DomValue> args, uint32_t request_id);
  void DoDomRelease(std::vector<int64_t> handles, uint32_t request_id);
  void DoOpenUrl(std::string url);
  void DoZoomGet(uint32_t request_id);
  void DoZoomSet(double factor, uint32_t request_id);
  void DoZoomCommand(int command, uint32_t request_id);
  void DoZoomConfig(int mode, bool enabled, double default_factor, uint32_t request_id);
  void DoFind(std::string text, bool forward, bool match_case, bool find_next,
              uint32_t request_id);
  void DoFindStop(bool clear_selection, uint32_t request_id);
  void DoFullscreenExit(uint32_t request_id);
  void DoCacheClear(uint32_t request_id);
  void DoPermissionConfig(bool handled, int default_result, uint32_t request_id);
  void DoPermissionResult(int64_t permission_id, int result, uint32_t allowed, uint32_t request_id);
  void DoFrameOp(int op, std::string frame_id, std::string argument,
                 uint32_t request_id);
  void DoBrowserOp(int op, std::string argument, uint32_t request_id);
  void DoTouch(std::vector<CefTouchEvent> events, uint32_t request_id);
  void DoJsObjectOp(int64_t handle, int op, std::string name, std::vector<JsValue> args,
                    uint32_t request_id);
  void DoDevToolsCall(std::string method, std::string params_json, uint32_t request_id);
  void DoInjectConfig(std::vector<std::string> js, std::vector<std::string> css, uint32_t request_id);
  void SendInjectUpdate(CefRefPtr<CefFrame> frame, int64_t generation);
  void FinishInjectConfig(int64_t generation);
  void DoCastOp(int op, std::string a, std::string b, uint32_t request_id);
  void DoNavigateRequest(std::string url, std::string method,
                         std::vector<std::pair<std::string, std::string>> headers,
                         bool has_body, std::vector<uint8_t> body, int64_t token,
                         int timeout_ms, uint32_t request_id);
  // Navigation state: the window between OnBeforeBrowse and OnLoadStart indicates a navigation
  // is in flight, used to distinguish same-document navigations.
  bool navigation_pending_ = false;
  bool last_navigation_redirect_ = false;
  bool is_loading_ = false;
  std::string last_main_url_;
  std::string pending_main_url_;
  // Whether this browser instance has sent any wheel event yet; a zero-delta event must be
  // sent before the first real wheel event (see DoMouse).
  bool wheel_primed_ = false;
  // Input events sent before the main frame's new document produces its first paint may be
  // dropped by the engine (observed roughly half the time in off-screen mode). Mouse, key,
  // and touch events during this window are queued and replayed in order once the first
  // frame arrives (or after a 1-second timeout).
  bool awaiting_first_paint_ = true;
  uint64_t paint_wait_generation_ = 0;
  std::vector<base::OnceClosure> held_input_;
  void HoldInputUntilPainted();
  void ReleaseHeldInput();
  void ReleaseHeldInputAfterTimeout(uint64_t generation);
  // Headers in parameterized navigation that Chromium forbids the renderer from setting:
  // attached on the IO thread when the main-frame navigation request goes out.
  // Written on the UI thread and consumed on the IO thread, so guarded by a mutex.
  std::mutex nav_headers_mutex_;
  std::string nav_headers_url_;
  std::vector<std::pair<std::string, std::string>> nav_headers_;
  // Link text reported by the renderer at right-click time, consumed immediately in OnBeforeContextMenu.
  std::string last_context_link_text_;
  std::vector<std::string> inject_js_;
  std::vector<std::string> inject_css_;
  // Whether Java has ever sent an injection configuration; if not, newly attached frames need no replay.
  bool inject_configured_ = false;
  // Generation counter for injection configurations, remaining frame ack count, and pending request ID.
  int64_t inject_generation_ = 0;
  int inject_pending_acks_ = 0;
  uint32_t inject_pending_request_ = 0;
  std::string JoinInject(const std::vector<std::string>& items) const;
  void DoJsDialogConfig(bool handled, uint32_t request_id);
  void DoJsDialogResult(int64_t dialog_id, int action, std::string text,
                        uint32_t request_id);
  void DoDownloadConfig(bool handled, uint32_t request_id);
  void DoDownloadDecision(int64_t download_id, bool proceed, std::string path,
                          uint32_t request_id);
  void DoDownloadControl(int64_t download_id, int action, uint32_t request_id);
  void DoPrintPdf(std::string path, CefPdfPrintSettings settings, uint32_t request_id);
  void DoPdfViewer(bool enabled, uint32_t request_id);
  void DoMenuConfig(bool provide_model, int64_t timeout_ms, uint32_t request_id);
  void DoMenuResult(int64_t menu_id, int64_t generation, int command_id,
                    int event_flags, uint32_t request_id);
  void ExpireMenu(int64_t menu_id);
  void CancelMenus(uint8_t reason);
  void CancelMenusForFrame(const std::string& frame_id, uint8_t reason);
  void ReleaseDismissedMenus();
  // Dispatches spellcheck, autofill, and extensions messages to their respective services.
  void DoProfileService(const Message& message);
  void DoAudioConfig(bool muted, bool observe, uint32_t request_id);
  void SendAudioInfo(uint32_t request_id);
  // Handles screen-capture shim messages from the renderer process. Returns true if handled.
  bool HandleCaptureMessage(CefRefPtr<CefBrowser> browser,
                            CefRefPtr<CefFrame> frame,
                            CefRefPtr<CefProcessMessage> message);
  void DoCaptureConfig(bool handled, uint32_t request_id);
  void DoCaptureSources(uint32_t request_id);
  void DoCaptureDecision(int64_t call_id, int action, std::string source_id, bool audio,
                         uint32_t request_id);
  void DoCaptureStop(int64_t session_id, uint32_t request_id);
  void DoCapturePermission(bool request_access, uint32_t request_id);

  // Applies the stored zoom level for the current URL to the engine. Called after navigating
  // to a new URL to enforce per-origin zoom persistence. UI thread only.
  void ApplyZoomForCurrentUrl();
  // Sends a ZOOM_LEVEL response carrying the engine's current effective zoom level. UI thread only.
  void SendZoomLevel(uint32_t request_id);

  // Popup layer: ensures a shared-memory region matching the physical pixel dimensions,
  // doing nothing if unchanged. Returns true if a new region was allocated (caller must
  // notify Java of the new region name). UI thread only.
  bool EnsurePopupRegion(int physical_width, int physical_height);
  // Reports the popup layer's current region name, pixel dimensions, and page rect to Java.
  void SendPopupSize();

  // Read and written on the UI thread only.
  CefRefPtr<CefBrowser> browser_;
  // Request context used by profile services (AttachRequestContext); null on regular browser clients.
  CefRefPtr<CefRequestContext> service_context_;
  // Hands off final cleanup to Java only after the page approves closing; UI is not torn down prematurely.
  bool before_unload_close_requested_ = false;
  // Whether Java requested shutdown (DoShutdown). If false, the page closed itself (e.g., window.close() in a popup) and Java must be notified.
  bool shutdown_requested_ = false;

  FrameWriter* const frame_writer_;
  ControlChannel* const channel_;
  ControlChannel::ReplyOwner reply_owner_;
  const std::string shm_directory_;
  const std::string cache_directory_;
  const int devtools_port_;
  const bool trace_input_;
  bool windowed_ = false;
  // WINDOW_ATTACH parent handle received before browser creation, attached once created (0 = none).
  int64_t pending_parent_ = 0;
  // UI thread only.
  JsService js_;
  CefRefPtr<DevToolsService> devtools_ = new DevToolsService(channel_);
  CefRefPtr<CastService> cast_ = new CastService(channel_);
  // Engine-level runtime options (e.g., unresponsive renderer termination and startup preferences).
  EngineSpec engine_;
  DomService dom_;
  // Internally synchronized; safe to access from any thread.
  SchemeService scheme_;
  // Internally synchronized: resource callbacks run on the IO thread, Java replies arrive on
  // the reader thread, and cookie callbacks run on the UI thread.
  NetService net_;
  // UI thread only: all CefDownloadHandler callbacks run on the UI thread, and Java commands are posted there.
  CefRefPtr<DownloadService> downloads_;
  // JavaScript dialogs. UI thread only.
  CefRefPtr<JsDialogService> js_dialogs_;
  // Focus state tracking. UI thread only.
  CefRefPtr<FocusService> focus_;
  // Profile feature services (spellcheck, autofill, extensions). UI thread only; underlying CEF APIs enforce thread checks.
  SpellCheckService spellcheck_;
  // Declaration order governs initialization order: autofill_ takes autofill_suggestions_
  // in its constructor, so autofill_suggestions_ must be declared first.
  CefRefPtr<AutofillSuggestionsService> autofill_suggestions_;
  AutofillService autofill_;
  ExtensionsService extensions_;
  // Screen capture service. UI thread only: renderer IPC arrives on the UI thread and Java commands are posted there.
  CaptureService capture_;

#if defined(__APPLE__)
  // GPU shared-texture probe: dump directory (empty = disabled) and count of dumped frames. UI thread only.
  std::string gpu_dump_dir_;
  // Shared-texture handoff state. Blitting runs only when handoff is enabled.
  GpuSurfaceRing gpu_ring_;
  GpuHandoffFile gpu_handoff_;
  bool gpu_handoff_enabled_ = false;
  // macOS windowed mode: off-screen rendering produces shared textures blitted into our own ring
  // and delivered via Mach messages to the CALayer in the Java process. Separate rings for main view and popup.
  void SendWindowedFrame(PaintElementType type, const CefAcceleratedPaintInfo& info);
  GpuSurfaceRing window_ring_;
  GpuSurfaceRing popup_ring_;
  SurfaceSender surface_sender_;
  int gpu_dumped_ = 0;
  int accelerated_frames_ = 0;
#endif

  // Accessed on the UI thread only (GetViewRect, GetScreenInfo, OnPaint, and DoResize all run on the UI thread).
  //
  // Relationship between logical (DIP) and physical dimensions: physical = logical * scale_factor.
  // CEF's GetViewRect expects logical dimensions, OnPaint delivers physical pixel buffers, and
  // mouse event coordinates use logical dimensions.
  int logical_width_;
  int logical_height_;
  int scale_permille_;
  // Monotonic suffix for new shared-memory region filenames, incremented on each resize negotiation.
  int region_serial_ = 0;

  // Dedicated shared-memory writer for popup widgets. Main-view shared memory is owned by main.mm,
  // whereas popup memory is managed by BrowserClient directly because its size is dictated solely
  // by CEF rather than viewport resize negotiation.
  FrameWriter popup_writer_;
  int popup_region_serial_ = 0;
  std::string popup_region_;
  // Popup position within the page in logical pixels. Preserved verbatim as reported by CEF
  // without clamping to the viewport -- clamping would desynchronize rendered coordinates from
  // CEF's hit-testing coordinates and offset mouse clicks.
  CefRect popup_rect_;
  bool popup_visible_ = false;

  // Unanswered file chooser dialogs. UI thread only.
  struct PendingFileDialog {
    CefRefPtr<CefFileDialogCallback> callback;
    FileDialogMode mode;
  };
  int64_t next_file_dialog_id_ = 1;
  int64_t file_dialog_timeout_ms_ = 120000;
  std::map<int64_t, PendingFileDialog> file_dialogs_;

  // Active external drag payload retained between DragTargetDragEnter and Drop/Leave. UI thread only.
  CefRefPtr<CefDragData> drag_data_;
  cef_drag_operations_mask_t drag_allowed_operations_ = DRAG_OPERATION_NONE;

  // Creates a real popup browser in engine mode; see OnBeforePopup. Returns true if created
  // (with client and window_info populated).
  bool CreateRealPopup(const std::string& url,
                       const std::string& name,
                       const CefPopupFeatures& features,
                       CefWindowInfo& window_info,
                       CefRefPtr<CefClient>& client);

  // Whether Java registered StartNavigationCallback (consult Java in OnBeforeBrowse). UI thread only.
  bool start_navigation_hook_ = false;
  // Whether Java registered InjectCssCallback (query CSS when each frame starts loading). UI thread only.
  bool inject_css_hook_ = false;
  // Drag-and-drop toggle (DragAndDrop.enable/disable) and active in-page drag state. UI thread only.
  bool drag_enabled_ = true;
  bool page_drag_ = false;
  CefRefPtr<CefDragData> page_drag_data_;
  cef_drag_operations_mask_t page_drag_allowed_ = DRAG_OPERATION_NONE;
  cef_drag_operations_mask_t page_drag_operation_ = DRAG_OPERATION_NONE;
  void DoDragConfig(bool enabled, uint32_t request_id);
  // Routes mouse events during an active in-page drag (move = drag over, release = drop). Returns true if consumed.
  bool HandlePageDragMouse(int kind, const CefMouseEvent& event);
  void DoInjectCssConfig(bool enabled, uint32_t request_id);
  // Queries Java for custom CSS to inject into this frame, waiting up to 5 seconds; returns empty string on skip or timeout.
  std::string AskInjectCss(CefRefPtr<CefFrame> frame);
  std::map<int64_t, std::shared_ptr<std::promise<std::string>>> css_waits_;
  void DoStartNavigationConfig(bool enabled, uint32_t request_id);
  // Request ID used by the most recent AskJava call (included in popup-created events). UI thread only.
  int64_t last_ask_request_ = 0;
  // Sends an event carrying a request ID and waits up to 5 seconds on the UI thread for Java's
  // decision (kPopupDecision / kStartNavigationDecision); returns on_timeout if unanswered.
  // `fill` writes the remainder of the body after the request ID.
  bool AskJava(uint16_t event_type, const std::function<void(BodyWriter&)>& fill, bool on_timeout);

  PopupPolicy popup_policy_ = PopupPolicy::kNavigateInPlace;
  PopupFactory popup_factory_;
  // Synchronizes OnBeforePopup waiting on the UI thread for Java's decision delivered on the reader thread.
  std::mutex popup_mutex_;
  std::map<int64_t, std::shared_ptr<std::promise<bool>>> popup_waits_;
  int64_t next_popup_request_ = 1;

  // Zoom state. Read and written on the UI thread only.
  //
  // Tracked explicitly here rather than relying solely on CEF because CEF does not expose
  // built-in per-origin zoom persistence: CefBrowserHost::SetZoomLevel applies only to the
  // current page and resets across navigations. Re-applying from this table on address changes
  // gives well-defined behavior in both per-origin and per-browser modes.
  ZoomMode zoom_mode_ = ZoomMode::kPerOrigin;
  bool zoom_enabled_ = true;
  // Zoom factor where 1.0 = 100%. Default factor serves as fallback for origins without an explicit entry.
  double zoom_default_factor_ = 1.0;
  double zoom_browser_factor_ = 1.0;
  std::map<std::string, double> zoom_by_origin_;
  // Last zoom factor reported to Java, used to suppress duplicate notifications.
  double zoom_last_reported_ = 1.0;

  // Find-in-page state. UI thread only. CEF's Find requires a findNext flag, determined by
  // checking whether both search text and case-sensitivity match the active query.
  std::string find_text_;
  bool find_match_case_ = false;
  bool find_active_ = false;

  bool fullscreen_ = false;

  // Context menu model state. UI thread only.
  bool menu_model_provided_ = false;
  int64_t next_menu_id_ = 1;
  int64_t menu_generation_ = 1;
  int64_t menu_timeout_ms_ = 120000;
  struct PendingMenu {
    CefRefPtr<CefRunContextMenuCallback> callback;
    int64_t generation;
    std::string frame_id;
    std::set<int> selectable_commands;
  };
  std::map<int64_t, PendingMenu> pending_menus_;
  std::vector<CefRefPtr<CefRunContextMenuCallback>> dismissed_menu_callbacks_;

  // Audio observation state. `audio_observed_` is written on the UI thread while GetAudioHandler
  // may be queried from other threads; `audio_playing_` is written on the audio thread and read
  // on the UI thread, so both are atomic.
  std::atomic<bool> audio_observed_{false};
  std::atomic<bool> audio_playing_{false};

  // Permission requests. When Java has not installed a handler, `permission_handled_` is false
  // and requests fall through to CEF's default handling. UI thread only.
  // First icon URL from the latest OnFaviconURLChange callback. UI thread only.
  std::string favicon_url_;
  bool permission_handled_ = false;
  int permission_default_result_ = 3;  // CEF_PERMISSION_RESULT_IGNORE
  int64_t next_permission_id_ = 1;
  std::map<int64_t, CefRefPtr<CefMediaAccessCallback>> media_permissions_;
  std::map<int64_t, CefRefPtr<CefPermissionPromptCallback>> prompt_permissions_;
  // Maps CEF's prompt_id to our internal permission ID so pending callbacks can be cleaned up
  // when CEF revokes a prompt using only its own prompt_id.
  std::map<uint64_t, int64_t> prompt_id_map_;

  IMPLEMENT_REFCOUNTING(BrowserClient);
};

}  // namespace vlx

#endif  // VLXHOST_BROWSER_CLIENT_H_
