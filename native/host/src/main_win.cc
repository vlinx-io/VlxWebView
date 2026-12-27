// Windows entry point for the VlxWebView host process. Performs the same role as main.mm:
// renders pages off-screen via CEF and writes frame pixels into shared memory, receives
// commands from Java over a Unix domain socket, and pushes lifecycle events back to Java.
//
// Two differences from macOS:
// 1. Loaded by default via the official bootstrap (vlxhost.exe) into vlxhost.dll. Helper
//    processes enter through the same entry point, and the sandbox_info supplied by the
//    bootstrap is forwarded unchanged to CEF in both browser and helper processes.
// 2. Built for the WINDOWS subsystem (no console window). Logs still go to stderr; Java's
//    ProcessBuilder passes standard handles to this process and controls where they are routed.

#include <windows.h>
#include <shellapi.h>

#include <cstddef>
#include <cstdio>
#include <string>
#include <vector>

#include "include/cef_app.h"
#include "include/cef_command_line.h"
#include "include/cef_sandbox_win.h"
#include "include/cef_version_info.h"

#include "browser_client.h"
#include "control_channel.h"
#include "engine_host.h"
#include "frame_writer.h"
#include "host_app.h"
#include "host_options.h"
#include "platform.h"
#include "protocol.h"
#include "render_app.h"
#include "startup_error.h"

namespace {

// Java should connect immediately after spawning the host. If no connection arrives within
// this timeout, startup failed on the Java side and the host exits to avoid becoming an orphan.
constexpr int kAcceptTimeoutSeconds = 30;

// Fetch the command line as UTF-16 and convert to UTF-8. Java spawns the process via
// CreateProcessW, so using ANSI argv would corrupt paths containing non-ASCII usernames.
std::vector<std::string> Utf8Arguments() {
  std::vector<std::string> arguments;
  int count = 0;
  LPWSTR* wide = CommandLineToArgvW(GetCommandLineW(), &count);
  if (wide == nullptr) {
    return arguments;
  }
  for (int i = 0; i < count; ++i) {
    arguments.push_back(vlx::WideToUtf8(wide[i]));
  }
  LocalFree(wide);
  return arguments;
}

// Terminate the browser process directly after cleanup (post-CefShutdown). Returning normally
// from the entry point on Windows can stall for several seconds during bootstrap and DLL
// teardown, causing Java to time out and force-kill the process (misreporting a crash and
// leaving the runtime directory locked). All cleanup is already complete; flush logs first.
[[noreturn]] void EndBrowserProcess(int exit_code) {
  fflush(stdout);
  fflush(stderr);
  TerminateProcess(GetCurrentProcess(), UINT(exit_code));
  ExitProcess(UINT(exit_code));
}

}  // namespace


// Engine mode: start without creating a browser and listen on the engine channel for requests
// from Java (see engine_host.h). Mirrors RunEngine in main.mm.
static int RunEngine(const CefMainArgs& main_args, void* sandbox_info, vlx::HostOptions& options) {
  fprintf(stderr, "[vlxhost] Engine %s, engine channel %s\n", options.instance_id.c_str(),
          options.engine_socket.c_str());
  CefSettings settings;
  settings.windowless_rendering_enabled = true;
  options.engine.ApplyTo(settings, options.cache_path);
  if (options.devtools_port > 0) {
    settings.remote_debugging_port = options.devtools_port;
    fprintf(stderr, "[vlxhost] Remote debugging port %d\n", options.devtools_port);
  }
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
  if (!CefInitialize(main_args, settings, app.get(), sandbox_info)) {
    return vlx::StartupError(options.engine_socket,
        "Windows CEF initialization failed: check matching bootstrap, DLL, chrome_elf.dll, resources, and LPAC read permissions; the host will not disable the sandbox automatically.");
  }
  CefRunMessageLoop();
  fprintf(stderr, "[vlxhost] Engine message loop exited, stopping channel\n");
  engine.Stop();
  fprintf(stderr, "[vlxhost] Engine channel stopped, shutting down CEF\n");
  CefShutdown();
  fprintf(stderr, "[vlxhost] Engine exited\n");
  EndBrowserProcess(0);
}

int RunMain(HINSTANCE instance, void* sandbox_info, cef_version_info_t* bootstrap_version) {
  std::vector<std::string> arguments = Utf8Arguments();
  // Never mix versions across bootstrap, headers, and libcef; the entry signature comes from matching official headers.
  cef_version_info_t expected = {};
  CEF_POPULATE_VERSION_INFO(&expected);
  cef_version_info_t actual = {};
  actual.size = sizeof(actual);
  cef_version_info_all(&actual);
  const auto matches = [&expected](const cef_version_info_t* version) {
    return version && version->size >= offsetof(cef_version_info_t, chrome_version_patch) + sizeof(int)
        && version->cef_version_major == expected.cef_version_major
        && version->cef_version_minor == expected.cef_version_minor
        && version->cef_version_patch == expected.cef_version_patch
        && version->cef_commit_number == expected.cef_commit_number
        && version->chrome_version_major == expected.chrome_version_major
        && version->chrome_version_minor == expected.chrome_version_minor
        && version->chrome_version_build == expected.chrome_version_build
        && version->chrome_version_patch == expected.chrome_version_patch;
  };
  if (!matches(&actual) || (bootstrap_version && !matches(bootstrap_version))) {
    std::string shm_path;
    for (const auto& argument : arguments) {
      constexpr char prefix[] = "--vlx-shm-path=";
      if (argument.rfind(prefix, 0) == 0) {
        shm_path = argument.substr(sizeof(prefix) - 1);
      }
    }
    return vlx::StartupError(shm_path, "Windows sandbox startup failed: version mismatch between bootstrap, host DLL, and CEF; rebuild using the same distribution.");
  }
  CefMainArgs main_args(instance);

  // Subprocesses finish right here. RenderApp registers renderer-process services; GPU and
  // network processes ignore it harmlessly.
  {
    CefRefPtr<CefCommandLine> command_line = CefCommandLine::CreateCommandLine();
    command_line->InitFromString(GetCommandLineW());
    if (command_line->HasSwitch("type")) {
      CefRefPtr<vlx::RenderApp> render_app(new vlx::RenderApp());
      return CefExecuteProcess(main_args, render_app.get(), sandbox_info);
    }
  }

  std::vector<char*> argv;
  for (std::string& argument : arguments) {
    argv.push_back(argument.data());
  }
  argv.push_back(nullptr);

  vlx::HostOptions options;
  std::string error;
  if (!vlx::HostOptions::Parse(int(arguments.size()), argv.data(), &options, &error)) {
    fprintf(stderr, "[vlxhost] Invalid arguments: %s\n\n%s", error.c_str(), vlx::HostOptions::Usage());
    return 2;
  }
  // Write startup failure details next to the path Java is waiting on: engine socket in engine mode, shared memory file for standalone browsers.
  const std::string& error_target = options.engine_socket.empty() ? options.shm_path : options.engine_socket;
  if (!options.engine.no_sandbox && !sandbox_info) {
    return vlx::StartupError(error_target,
        "Windows sandbox is unavailable: sandbox_info was not provided to the current entry point. Use matching vlxhost.exe and vlxhost.dll built with USE_SANDBOX=ON, or call disableSandbox() only if you explicitly accept the risk.");
  }
  // A process already initialized by the bootstrap may no longer allow changing the process-wide
  // default DPI context; CEF's UI thread is the current thread, so enable PerMonitorV2 on it
  // before creating any windows. Helper processes avoid extra syscalls before sandbox lockdown.
  SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
  if (!AreDpiAwarenessContextsEqual(GetThreadDpiAwarenessContext(),
                                   DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2)) {
    if (!SetThreadDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2) ||
        !AreDpiAwarenessContextsEqual(GetThreadDpiAwarenessContext(),
                                     DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2)) {
      const std::string reason = "Windows host failed to enable PerMonitorV2 DPI awareness on the UI thread (Win32 " +
          std::to_string(GetLastError()) + "); check the OS version and launcher DPI settings.";
      return vlx::StartupError(error_target, reason.c_str());
    }
  }
  if (options.shared_texture || !options.gpu_dump_dir.empty() ||
      !options.gpu_handoff_path.empty()) {
    fprintf(stderr, "[vlxhost] Shared-texture handoff is currently implemented only on macOS, not on Windows\n");
    return 2;
  }
  if (!options.engine_socket.empty()) {
    return RunEngine(main_args, sandbox_info, options);
  }

  // Shared memory is sized in physical pixels while viewport dimensions use logical pixels; they differ on HiDPI screens.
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

  CefSettings settings;
  // Second half of enabling windowless rendering (paired with SetAsWindowless in HostApp).
  settings.windowless_rendering_enabled = true;
  // Use a dedicated cache directory per instance. If shared, a second process hands the request
  // off to the first and exits immediately without logging anything, which is easy to misdiagnose.
  options.engine.ApplyTo(settings, options.cache_path);
  if (options.devtools_port > 0) {
    settings.remote_debugging_port = options.devtools_port;
    fprintf(stderr, "[vlxhost] Remote debugging port %d\n", options.devtools_port);
  }

  CefRefPtr<vlx::HostApp> app(new vlx::HostApp(client, options.url, options.js_object_name,
                                               options.custom_schemes, false,
                                               options.frame_rate, options.settings, options.engine));
  if (!CefInitialize(main_args, settings, app.get(), sandbox_info)) {
    return vlx::StartupError(options.shm_path,
        "Windows CEF initialization failed: check matching bootstrap, DLL, chrome_elf.dll, resources, and LPAC read permissions; the host will not disable the sandbox automatically.");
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
  frame_writer.Close();
  fprintf(stderr, "[vlxhost] Exited\n");
  EndBrowserProcess(0);
}

#if defined(CEF_USE_BOOTSTRAP)
CEF_BOOTSTRAP_EXPORT int RunWinMain(HINSTANCE instance, LPTSTR, int,
                                  void* sandbox_info, cef_version_info_t* version_info) {
  return RunMain(instance, sandbox_info, version_info);
}
#else
int APIENTRY wWinMain(HINSTANCE instance, HINSTANCE, LPWSTR, int) {
  return RunMain(instance, nullptr, nullptr);
}
#endif
