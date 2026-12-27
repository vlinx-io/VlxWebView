// VlxWebView host process (macOS entry point).
//
// Launched by Browser.launch on the Java side, one process per instance. It handles three tasks:
// rendering pages off-screen via CEF and writing frame pixels into shared memory, receiving
// commands from Java over a Unix domain socket, and pushing lifecycle events back to Java.
// Paths, dimensions, and the initial URL are all passed via command-line arguments.

#import <Cocoa/Cocoa.h>

#include <signal.h>

#include <cstdio>
#include <string>
#include <utility>
#include <vector>

#include "include/cef_app.h"
#include "include/cef_application_mac.h"
#include "include/cef_browser.h"
#include "include/cef_command_line.h"
#include "include/cef_scheme.h"
#include "include/wrapper/cef_library_loader.h"

#include "browser_client.h"
#include "control_channel.h"
#include "engine_host.h"
#include "frame_writer.h"
#include "host_app.h"
#include "host_options.h"
#include "platform.h"
#include "protocol.h"
#include "scheme_service.h"
#include "startup_error.h"

namespace {

// Java should connect immediately after spawning the host. If no connection arrives within
// this timeout, startup failed on the Java side and the host exits to avoid becoming an orphan.
constexpr int kAcceptTimeoutSeconds = 30;

}  // namespace

// CEF requires NSApp to conform to CefAppProtocol, even for windowless rendering.
@interface VlxApplication : NSApplication <CefAppProtocol> {
 @private
  BOOL handlingSendEvent_;
}
@end

@implementation VlxApplication
- (BOOL)isHandlingSendEvent {
  return handlingSendEvent_;
}
- (void)setHandlingSendEvent:(BOOL)handlingSendEvent {
  handlingSendEvent_ = handlingSendEvent;
}
- (void)sendEvent:(NSEvent*)event {
  CefScopedSendingEvent sendingEventScoper;
  [super sendEvent:event];
}
@end

namespace {

// Populates CefSettings shared by both standalone and engine modes.
void FillSettings(CefSettings* settings, vlx::HostOptions* options) {
  // Second half of enabling windowless rendering (paired with SetAsWindowless in HostApp).
  settings->windowless_rendering_enabled = true;
  // The host bundle may be nested inside another app bundle (e.g.,
  // MyApp.app/Contents/app/webview/vlxhost.app). When these two paths are left empty, CEF treats
  // the outermost .app on the path as the main bundle, looks there for the framework and helper
  // executables, and hits a CHECK failure (exit code 133) inside CefInitialize when not found.
  // Point explicitly to the host's own bundle; CEF passes the same switches when spawning helpers.
  NSString* bundle = [[NSBundle mainBundle] bundlePath];
  CefString(&settings->main_bundle_path) = bundle.UTF8String;
  CefString(&settings->framework_dir_path) =
      [bundle stringByAppendingPathComponent:@"Contents/Frameworks/Chromium Embedded Framework.framework"]
          .UTF8String;
  // Use a dedicated cache directory per instance. If shared, a second process hands the request
  // off to the first and exits immediately without logging anything, which is easy to misdiagnose.
  options->engine.ApplyTo(*settings, options->cache_path);
  // Sandbox is enabled by default: renderer, GPU, network, and other helper processes are
  // launched by CEF with --seatbelt-client and enter the sandbox in process_helper_mac.cc.
  // If Java called EngineOptions.disableSandbox(), ApplyTo above sets no_sandbox to true.
#if !defined(CEF_USE_SANDBOX)
  settings->no_sandbox = true;
#endif
  // When remote debugging is enabled, Chromium writes the actual bound port to DevToolsActivePort
  // inside the cache directory, which is treated as authoritative when queried from Java.
  if (options->devtools_port > 0) {
    settings->remote_debugging_port = options->devtools_port;
    fprintf(stderr, "[vlxhost] Remote debugging port %d\n", options->devtools_port);
  }
}

// Engine mode: start without creating a browser and listen on the engine channel for requests
// from Java (see engine_host.h).
int RunEngine(int argc, char* argv[], vlx::HostOptions& options) {
  CefMainArgs main_args(argc, argv);
  fprintf(stderr, "[vlxhost] Engine %s, engine channel %s\n", options.instance_id.c_str(),
          options.engine_socket.c_str());
  @autoreleasepool {
    [VlxApplication sharedApplication];
    CefSettings settings;
    FillSettings(&settings, &options);
    CefRefPtr<vlx::HostApp> app(new vlx::HostApp(nullptr, options.url, options.js_object_name,
                                                 options.custom_schemes, false, options.frame_rate,
                                                 options.settings, options.engine));
    vlx::EngineHost engine(options, app);
    app->SetOnReady([&engine]() {
      std::string error;
      if (!engine.Start(kAcceptTimeoutSeconds, &error)) {
        fprintf(stderr, "[vlxhost] %s\n", error.c_str());
        CefQuitMessageLoop();
      }
    });
    if (!CefInitialize(main_args, settings, app.get(), nullptr)) {
      fprintf(stderr, "[vlxhost] CefInitialize failed\n");
      return CefGetExitCode();
    }
    CefRunMessageLoop();
    fprintf(stderr, "[vlxhost] Engine message loop exited, stopping channel\n");
    engine.Stop();
    fprintf(stderr, "[vlxhost] Engine channel stopped, shutting down CEF\n");
    CefShutdown();
  }
  fprintf(stderr, "[vlxhost] Engine exited\n");
  return 0;
}

}  // namespace

int main(int argc, char* argv[]) {
  // Writing to a disconnected socket raises SIGPIPE, whose default disposition terminates the process.
  signal(SIGPIPE, SIG_IGN);

  vlx::HostOptions options;
  std::string error;
  if (!vlx::HostOptions::Parse(argc, argv, &options, &error)) {
    fprintf(stderr, "[vlxhost] Invalid arguments: %s\n\n%s", error.c_str(), vlx::HostOptions::Usage());
    return 2;
  }

#if !defined(CEF_USE_SANDBOX)
  if (!options.engine.no_sandbox) {
    return vlx::StartupError(
        options.engine_socket.empty() ? options.shm_path : options.engine_socket,
        "The current macOS host was built without sandbox support and default startup was rejected; "
        "use a sandbox-enabled host, or explicitly call disableSandbox()");
  }
#endif

  // On macOS the CEF framework is loaded dynamically at runtime rather than linked directly.
  CefScopedLibraryLoader library_loader;
  if (!library_loader.LoadInMain()) {
    fprintf(stderr, "[vlxhost] Failed to load CEF framework\n");
    return 1;
  }

  if (!options.engine_socket.empty()) {
    return RunEngine(argc, argv, options);
  }

  // Shared memory is sized in physical pixels while viewport dimensions use logical pixels (2x on Retina).
  const int physical_width = vlx::PhysicalPixels(options.width, options.scale_permille);
  const int physical_height = vlx::PhysicalPixels(options.height, options.scale_permille);

  vlx::FrameWriter frame_writer;
  if (!frame_writer.Open(options.shm_path, physical_width, physical_height, &error)) {
    fprintf(stderr, "[vlxhost] %s\n", error.c_str());
    return 1;
  }
  fprintf(stderr, "[vlxhost] Instance %s, logical %dx%d @ %.2fx = physical %dx%d, shm %s\n",
          options.instance_id.c_str(), options.width, options.height,
          options.scale_permille / 1000.0, physical_width, physical_height,
          options.shm_path.c_str());

  // On resize, allocate the next buffer in the same directory; the host generates the filename and reports it back to Java.
  std::string shm_directory = vlx::DirectoryOf(options.shm_path);

  vlx::ControlChannel channel;
  CefRefPtr<vlx::BrowserClient> client(new vlx::BrowserClient(
      &frame_writer, &channel, shm_directory, options.cache_path, options.width, options.height,
      options.scale_permille, options.devtools_port, options.trace_input));
  client->SetWindowed(options.windowed);
  if (!options.gpu_dump_dir.empty()) {
    client->EnableGpuProbe(options.gpu_dump_dir);
  }
  if (!options.gpu_handoff_path.empty()) {
    if (!client->EnableGpuHandoff(options.gpu_handoff_path, &error)) {
      fprintf(stderr, "[vlxhost] Failed to initialize shared-texture handoff: %s\n", error.c_str());
      return 1;
    }
    fprintf(stderr, "[vlxhost] Shared-texture handoff file %s\n", options.gpu_handoff_path.c_str());
  }

  CefMainArgs main_args(argc, argv);
  int exit_code = 0;

  @autoreleasepool {
    [VlxApplication sharedApplication];

    CefSettings settings;
    FillSettings(&settings, &options);

    CefRefPtr<vlx::HostApp> app(new vlx::HostApp(client, options.url, options.js_object_name,
                                       options.custom_schemes, options.shared_texture,
                                       options.frame_rate, options.settings, options.engine));
    if (!CefInitialize(main_args, settings, app.get(), nullptr)) {
      fprintf(stderr, "[vlxhost] CefInitialize failed\n");
      return CefGetExitCode();
    }

    // Start the control channel only after CEF initializes. Events emitted earlier are queued in the channel and flushed once Java connects.
    if (!channel.Start(
            options.socket_path, kAcceptTimeoutSeconds,
            [client](const vlx::Message& message) { client->HandleRequest(message); },
            [client]() { client->OnControlDisconnected(); }, &error)) {
      fprintf(stderr, "[vlxhost] %s\n", error.c_str());
      CefShutdown();
      return 1;
    }
    fprintf(stderr, "[vlxhost] Control channel listening on %s\n", options.socket_path.c_str());

    CefRunMessageLoop();

    channel.Stop();
    CefShutdown();
  }

  frame_writer.Close();
  fprintf(stderr, "[vlxhost] Exited\n");
  return exit_code;
}
