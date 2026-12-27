// Browser-process CefApp: registers custom schemes, forwards switches to child processes,
// and creates the browser once CEF finishes initialization.
// Shared across macOS, Windows, and Linux; platform entry points handle OS-specific startup details.

#ifndef VLXHOST_HOST_APP_H_
#define VLXHOST_HOST_APP_H_

#include <cstdio>
#include <functional>
#include <map>
#include <string>
#include <utility>
#include <vector>

#include "include/cef_app.h"
#include "include/cef_preference.h"
#include "include/cef_request_context.h"
#include "include/cef_browser.h"
#include "include/cef_command_line.h"
#include "include/cef_scheme.h"

#include "browser_client.h"
#include "browser_settings_spec.h"
#include "engine_spec.h"
#include "feature_switches.h"
#include "platform.h"
#include "scheme_service.h"
#include "sync_call.h"

namespace vlx {

// Browsers can only be created once CEF initialization completes; HostApp handles that lifecycle hook.
// When `client` is null, the host runs in engine mode: no browser is created at startup, `on_ready`
// fires once CEF is ready, and the engine channel calls CreateBrowserFor on demand.
class HostApp : public CefApp, public CefBrowserProcessHandler {
 public:
  HostApp(CefRefPtr<BrowserClient> client,
          std::string url,
          std::string js_object_name,
          std::vector<std::string> custom_schemes,
          bool shared_texture,
          int frame_rate,
          BrowserSettingsSpec settings,
          EngineSpec engine)
      : client_(client),
        url_(std::move(url)),
        js_object_name_(std::move(js_object_name)),
        custom_schemes_(std::move(custom_schemes)),
        shared_texture_(shared_texture),
        frame_rate_(frame_rate),
        settings_(std::move(settings)),
        engine_(std::move(engine)) {
    if (client_) client_->SetEngine(engine_);
  }

  // Invoked once on the UI thread after CEF initializes (OnContextInitialized) in engine mode.
  void SetOnReady(std::function<void()> on_ready) { on_ready_ = std::move(on_ready); }

  const EngineSpec& engine() const { return engine_; }

  // Engine mode: creates a profile (a CefRequestContext) and returns its ID. An empty `cache_path`
  // creates an incognito profile; otherwise it must reside under `root_cache_path`. UI thread only.
  int AddProfile(const std::string& cache_path) {
    CefRequestContextSettings context_settings;
    CefString(&context_settings.cache_path) = cache_path;
    const int id = next_profile_id_++;
    profiles_[id] = CefRequestContext::CreateContext(context_settings, nullptr);
    return id;
  }

  // Returns the request context for `id`; 0 denotes the default profile (shared incognito context
  // when the engine is incognito, otherwise the global context). Returns nullptr if unknown.
  CefRefPtr<CefRequestContext> ContextFor(int id) {
    if (id == 0) {
      if (engine_.incognito) {
        if (!incognito_context_) {
          CefRequestContextSettings context_settings;
          incognito_context_ = CefRequestContext::CreateContext(context_settings, nullptr);
        }
        return incognito_context_;
      }
      return CefRequestContext::GetGlobalContext();
    }
    auto found = profiles_.find(id);
    return found == profiles_.end() ? nullptr : found->second;
  }

  // Releases a profile. All browsers using this profile must be closed first.
  bool RemoveProfile(int id) { return profiles_.erase(id) > 0; }

  CefRefPtr<CefBrowserProcessHandler> GetBrowserProcessHandler() override { return this; }

  // Current macOS policy uses Chromium's mock keychain rather than accessing the user's real
  // system Keychain. Because pinned Chromium 151 returns a fixed test secret in mock mode,
  // restart read-back does not constitute OS-level key isolation; persistent profiles still
  // store data on disk, and switching to the real Keychain requires explicit service identity,
  // authorization UX, and ciphertext migration.
  void OnBeforeCommandLineProcessing(const CefString& process_type,
                                     CefRefPtr<CefCommandLine> command_line) override {
    if (process_type.empty()) {   // Only the browser process accesses the keychain.
      command_line->AppendSwitch("use-mock-keychain");
      // Skip Chrome's first-run flow. On Linux, first-run opens an EULA dialog inside
      // CefInitialize and blocks in a nested loop waiting for user input, which hangs forever
      // in off-screen rendering (PreMainMessageLoopRunImpl in chrome_browser_main.cc).
      // On macOS and Windows there is no EULA dialog, and this simply skips first-run housekeeping.
      command_line->AppendSwitch("no-first-run");
      // Apply settings that lack fields in CefBrowserSettings and must be passed via CLI switches.
      settings_.ApplySwitches(command_line);
      engine_.ApplySwitches(command_line);
      // Disable spare renderer pre-spawning. A spare renderer starts before injection scripts
      // are configured on the command line, and browser-process update messages only reach
      // renderers that already host frames, which would cause subsequent navigations using the
      // spare renderer to miss injected scripts.
      AddFeatureToSwitch(command_line, "disable-features", "SpareRendererForSitePerProcess");
#if defined(__APPLE__)
      // Chrome creates an APFS clone of its app bundle under $TMPDIR/../X/<bundle id>.code_sign_clone
      // on every launch so in-place auto-updates keep code signatures valid (code_sign_clone_manager.mm).
      // The host does not perform in-place updates, and abnormal termination leaves stale clones behind.
      AddFeatureToSwitch(command_line, "disable-features", "MacAppCodeSignClone");
#endif
#if defined(_WIN32)
      // In windowed mode the browser HWND is parented under a Java HWND, causing Chromium's native
      // window occlusion tracker to classify it as permanently occluded: document.visibilityState
      // stays "hidden", requestAnimationFrame pauses, timers throttle to ~1 Hz, and animation-driven
      // popups/menus fail to open even when focused. Off-screen browsers have no native window and
      // do not use occlusion tracking either, so disable it engine-wide (at the cost of continuing
      // to render frames while covered by other windows).
      AddFeatureToSwitch(command_line, "disable-features", "CalculateNativeWinOcclusion");
#endif
#if defined(__linux__)
      // Rely on unprivileged user-namespace sandboxing rather than an SUID sandbox helper.
      command_line->AppendSwitch("disable-setuid-sandbox");
      // Use the basic password store by default (note: its fixed v10 key does not provide OS
      // user-keyring isolation). In desktop sessions Chromium otherwise queries GNOME Keyring
      // over D-Bus for cookie encryption keys, stalling initial network requests for the full
      // 25-second D-Bus timeout whenever the keyring is locked.
      if (!command_line->HasSwitch("password-store")) {
        command_line->AppendSwitchWithValue("password-store", "basic");
      }
      // Force X11 (via XWayland under Wayland sessions). Windowed mode embeds the browser's
      // X11 window inside Java's X11 window, CEF windowed browsers on Linux only implement X11,
      // and other host subsystems (X error handling, monitor enumeration) also require X11.
      if (!command_line->HasSwitch("ozone-platform")) {
        command_line->AppendSwitchWithValue("ozone-platform", "x11");
      }
#endif
    }
  }

  // Forward the injected page global object name and custom schemes to child processes,
  // since Chromium spawns renderer processes without inheriting our custom main-process argv.
  void OnBeforeChildProcessLaunch(CefRefPtr<CefCommandLine> command_line) override {
    command_line->AppendSwitchWithValue("vlx-js-object", js_object_name_);
    BrowserClient::AppendInjectSwitches(command_line);
    // Custom schemes must be registered identically in every process (including renderers)
    // so URLs like app://... are parsed as valid standard origins. Join multiple schemes
    // with commas because duplicate switch names on a command line overwrite earlier values.
    if (!custom_schemes_.empty()) {
      std::string joined;
      for (const std::string& scheme : custom_schemes_) {
        if (!joined.empty()) {
          joined += ",";
        }
        joined += scheme;
      }
      command_line->AppendSwitchWithValue("vlx-scheme", joined);
    }
  }

  // Registers custom schemes during CEF initialization (the only point where CEF allows
  // adding schemes). Every process runs this callback and must register the exact same list.
  //
  // Options treat custom schemes like HTTPS: standard origin semantics, secure context,
  // CORS support, and Fetch API support (without CORS and FETCH, fetch() against the same
  // custom scheme would be rejected).
  void OnRegisterCustomSchemes(CefRawPtr<CefSchemeRegistrar> registrar) override {
    RegisterSyncCallScheme(registrar);
    for (const std::string& scheme : custom_schemes_) {
      registrar->AddCustomScheme(scheme, CEF_SCHEME_OPTION_STANDARD | CEF_SCHEME_OPTION_SECURE |
                                             CEF_SCHEME_OPTION_CORS_ENABLED |
                                             CEF_SCHEME_OPTION_FETCH_ENABLED);
    }
  }

  void OnContextInitialized() override {
    // Disable Chromium's built-in HTTP authentication UI: the Chrome runtime otherwise pops up
    // a standalone native "Sign in" window on 401/407 responses even in off-screen mode and
    // bypasses CefRequestHandler::GetAuthCredentials. Authentication is handled uniformly by
    // NetRequestHandler::MaybeAuthenticate via Java callbacks, passing 401/407 through when unset.
    CefRefPtr<CefPreferenceManager> global = CefPreferenceManager::GetGlobalPreferenceManager();
    if (!global || !global->HasPreference("auth.schemes")) {
      fprintf(stderr, "[vlxhost] Global preferences do not contain auth.schemes\n");
    } else if (!global->CanSetPreference("auth.schemes")) {
      fprintf(stderr, "[vlxhost] auth.schemes preference is not modifiable\n");
    } else {
      CefRefPtr<CefValue> none = CefValue::Create();
      none->SetString("");
      CefString error;
      const bool done = global->SetPreference("auth.schemes", none, error);
      CefRefPtr<CefValue> now = global->GetPreference("auth.schemes");
      fprintf(stderr, "[vlxhost] Disable built-in HTTP auth: %s, current auth.schemes='%s' %s\n",
              done ? "succeeded" : "failed",
              now ? now->GetString().ToString().c_str() : "", error.ToString().c_str());
    }
    // Scheme handler factories can only be registered after CEF context initialization,
    // whereas scheme names had to be registered earlier in OnRegisterCustomSchemes.
    for (const std::string& scheme : custom_schemes_) {
      if (!CefRegisterSchemeHandlerFactory(
              scheme, "", new SchemeHandlerFactory(client_ ? client_->scheme_service() : nullptr))) {
        fprintf(stderr, "[vlxhost] Failed to register custom scheme %s\n", scheme.c_str());
      } else {
        fprintf(stderr, "[vlxhost] Custom scheme %s:// is ready\n", scheme.c_str());
      }
    }

    if (client_) {
      CreateBrowserFor(client_, url_, settings_, frame_rate_, 0);
    }
    if (on_ready_) {
      on_ready_();
    }
  }

  // Creates a browser for `client` on the UI thread. Falls back to the startup frame_rate_ when
  // `frame_rate` <= 0. `profile_id` is an ID from AddProfile (0 = default profile); returns false
  // if `profile_id` is unknown.
  bool CreateBrowserFor(CefRefPtr<BrowserClient> client,
                        const std::string& url,
                        const BrowserSettingsSpec& settings,
                        int frame_rate,
                        int profile_id) {
    CefRefPtr<CefRequestContext> profile_context;
    if (profile_id != 0) {
      auto found = profiles_.find(profile_id);
      if (found == profiles_.end()) return false;
      profile_context = found->second;
    }
    if (frame_rate <= 0) frame_rate = frame_rate_;
    CefWindowInfo window_info;
    if (client->windowed()) {
#if defined(_WIN32) || defined(__linux__)
      // Windowed mode: initially parent under a hidden parking window, then reparent and resize
      // into the Java UI component's native window upon receiving WINDOW_ATTACH.
#if defined(_WIN32)
      window_info.SetAsChild(static_cast<HWND>(ParkingWindow()), CefRect(0, 0, 1, 1));
#else
      window_info.SetAsChild(static_cast<CefWindowHandle>(reinterpret_cast<uintptr_t>(ParkingWindow())),
                             CefRect(0, 0, 1, 1));
#endif
      // Windowed CEF browsers default to Chrome runtime style; switch explicitly to Alloy to match
      // windowless browsers (SetAsWindowless implies Alloy). Chrome style records used profiles in
      // Local State and reopens them automatically on subsequent launches, recreating deleted dirs.
      window_info.runtime_style = CEF_RUNTIME_STYLE_ALLOY;
#else
      // macOS cannot embed an NSView across processes. Keep the browser windowless with GPU shared
      // textures (IOSurface) enabled, deliver surfaces over Mach ports to a native CALayer inside
      // the Java window, and forward input events from Java (see SendWindowedFrame).
      window_info.SetAsWindowless(kNullWindowHandle);
      window_info.shared_texture_enabled = 1;
      // Off-screen defaults to 30 FPS; use 60 FPS in windowed mode for smooth scrolling and animations.
      if (frame_rate <= 0) frame_rate = 60;
#endif
    } else {
      // Off-screen mode: do not create a native window.
      window_info.SetAsWindowless(kNullWindowHandle);
    }
    // When shared_texture_enabled is set, frames arrive as IOSurfaces in OnAcceleratedPaint instead of OnPaint.
    if (!client->windowed()) window_info.shared_texture_enabled = shared_texture_ ? 1 : 0;

    CefBrowserSettings browser_settings;
    if (frame_rate > 0) {
      browser_settings.windowless_frame_rate = frame_rate;
    }
    // Windowless rendering defaults to a transparent background (alpha = 0 where the page sets no
    // background); default to opaque white unless overridden below by explicit BrowserSettingsSpec.
    browser_settings.background_color = CefColorSetARGB(255, 255, 255, 255);
    // Apply host defaults first, then let explicit user settings override matching fields.
    browser_settings.javascript_close_windows = STATE_DISABLED;
    browser_settings.javascript_access_clipboard = STATE_DISABLED;
    browser_settings.local_storage = STATE_ENABLED;
    settings.ApplyTo(browser_settings);

    // Incognito request contexts use an empty cache_path so page data lives in CEF's in-memory context.
    // Note that root_cache_path still points to the runtime directory (for IPC, logs, etc.), so this
    // does not guarantee zero disk writes across the process; cookies, web storage, profiles, and
    // preferences each have their own persistence and isolation boundaries.
    // Browsers in the same engine share this incognito context just as non-incognito browsers share the default profile.
    if (engine_.incognito && !incognito_context_) {
      CefRequestContextSettings context_settings;
      incognito_context_ = CefRequestContext::CreateContext(context_settings, nullptr);
    }
    CefBrowserHost::CreateBrowser(window_info, client, url, browser_settings, nullptr,
                                  profile_context ? profile_context : incognito_context_);
    return true;
  }

 private:
  CefRefPtr<BrowserClient> client_;
  std::string url_;
  std::string js_object_name_;
  std::vector<std::string> custom_schemes_;
  bool shared_texture_ = false;
  int frame_rate_ = 0;
  BrowserSettingsSpec settings_;
  EngineSpec engine_;
  std::function<void()> on_ready_;
  CefRefPtr<CefRequestContext> incognito_context_;
  std::map<int, CefRefPtr<CefRequestContext>> profiles_;
  int next_profile_id_ = 1;

  IMPLEMENT_REFCOUNTING(HostApp);
};

}  // namespace vlx

#endif  // VLXHOST_HOST_APP_H_
