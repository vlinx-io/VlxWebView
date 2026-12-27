// Linux entry point for the VlxWebView host process. Performs the same role as main.mm:
// renders pages off-screen via CEF and writes frame pixels into shared memory, receives
// commands from Java over a Unix domain socket, and pushes lifecycle events back to Java.
//
// Browser and helper processes share a single executable; CEF spawns subprocesses with
// --type=, and CefExecuteProcess recognizes them, runs them to completion, and returns.
// Requires an X display (DISPLAY); Xvfb works for headless runs.

#include <signal.h>
#include <sched.h>
#include <sys/prctl.h>
#include <sys/wait.h>
#include <unistd.h>
#include <linux/filter.h>
#include <linux/seccomp.h>

#include <cerrno>
#include <chrono>
#include <cstring>
#include <cstdio>
#include <string>
#include <thread>

#include "include/cef_app.h"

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

// Include Xlib last: it defines None, Bool, and Status as macros that break our and CEF headers.
#include <X11/Xlib.h>

namespace {

// Java should connect immediately after spawning the host. If no connection arrives within
// this timeout, startup failed on the Java side and the host exits to avoid becoming an orphan.
constexpr int kAcceptTimeoutSeconds = 30;

// Probes namespace and seccomp capabilities in a short-lived child process without modifying
// host or system-wide state. Chromium still enforces the actual sandbox; this makes
// unsupported environments fail explicitly before waiting on the control channel.
#if defined(VLX_USE_SANDBOX)
bool CheckSandboxSupport(std::string* error) {
  if (geteuid() == 0) {
    *error = "Linux sandbox does not support running as root; please run as an unprivileged user with user namespaces enabled.";
    return false;
  }
  int descriptors[2];
  if (pipe(descriptors) != 0) {
    *error = "Linux sandbox precheck failed to create diagnostic pipe.";
    return false;
  }
  const pid_t child = fork();
  if (child < 0) {
    const int failure = errno;
    close(descriptors[0]);
    close(descriptors[1]);
    *error = std::string("Linux sandbox precheck failed to fork child process (") +
        strerror(failure) + ", errno=" + std::to_string(failure) + ").";
    return false;
  }
  if (child == 0) {
    close(descriptors[0]);
    int failure = 0;
    if (unshare(CLONE_NEWUSER | CLONE_NEWPID | CLONE_NEWNET) != 0) {
      failure = errno;
    } else {
      sock_filter filter = BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW);
      sock_fprog program = {1, &filter};
      if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) != 0 ||
          prctl(PR_SET_SECCOMP, SECCOMP_MODE_FILTER, &program) != 0) {
        failure = errno;
      }
    }
    const ssize_t written = write(descriptors[1], &failure, sizeof(failure));
    (void)written;
    _exit(failure ? 1 : 0);
  }
  close(descriptors[1]);
  int status = 0;
  const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(5);
  pid_t waited = waitpid(child, &status, WNOHANG);
  while ((waited == 0 || (waited < 0 && errno == EINTR)) &&
         std::chrono::steady_clock::now() < deadline) {
    std::this_thread::sleep_for(std::chrono::milliseconds(20));
    waited = waitpid(child, &status, WNOHANG);
  }
  if (waited == 0 || (waited < 0 && errno == EINTR)) {
    kill(child, SIGKILL);
    while (waitpid(child, &status, 0) < 0 && errno == EINTR) {}
  }
  int failure = 0;
  // Read the pipe only after confirming our child exited, avoiding blocking the startup thread if wait failed.
  const ssize_t count = waited == child
      ? read(descriptors[0], &failure, sizeof(failure)) : -1;
  close(descriptors[0]);
  if (waited != child || count != sizeof(failure) || !WIFEXITED(status) || WEXITSTATUS(status)) {
    *error = "Linux sandbox is unavailable: user/PID/network namespaces or seccomp precheck failed";
    if (failure) {
      *error += std::string(" (") + strerror(failure) + ", errno=" + std::to_string(failure) + ")";
    }
    *error += ". Check user namespaces, quotas, and the current process security policy; automatic fallback is disabled. Call disableSandbox() only if you explicitly accept the risk.";
    return false;
  }
  return true;
}
#endif

// Xlib's default error handler terminates the process. Log non-fatal X errors (such as
// querying a window that was just destroyed) instead, matching cefclient.
int XErrorHandlerImpl(Display*, XErrorEvent* event) {
  fprintf(stderr, "[vlxhost] X error: type %d, error_code %d, request_code %d, minor_code %d\n",
          event->type, int(event->error_code), int(event->request_code),
          int(event->minor_code));
  return 0;
}

int XIOErrorHandlerImpl(Display*) {
  return 0;
}

}  // namespace


// Engine mode: start without creating a browser and listen on the engine channel for requests
// from Java (see engine_host.h). Mirrors RunEngine in main.mm.
static int RunEngine(const CefMainArgs& main_args, vlx::HostOptions& options) {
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
  if (!CefInitialize(main_args, settings, app.get(), nullptr)) {
    return vlx::StartupError(options.engine_socket,
        "Linux CEF initialization failed: check DISPLAY, CEF resources, and user namespace/seccomp settings; the host will not disable the sandbox automatically.");
  }
  CefRunMessageLoop();
  fprintf(stderr, "[vlxhost] Engine message loop exited, stopping channel\n");
  engine.Stop();
  fprintf(stderr, "[vlxhost] Engine channel stopped, shutting down CEF\n");
  CefShutdown();
  fprintf(stderr, "[vlxhost] Engine exited\n");
  return 0;
}

int main(int argc, char* argv[]) {
  CefMainArgs main_args(argc, argv);

  // Subprocesses finish right here. RenderApp registers renderer-process services; GPU and
  // network processes ignore it harmlessly.
  {
    CefRefPtr<vlx::RenderApp> render_app(new vlx::RenderApp());
    int exit_code = CefExecuteProcess(main_args, render_app.get(), nullptr);
    if (exit_code >= 0) {
      return exit_code;
    }
  }

  // Writing to a disconnected socket raises SIGPIPE, whose default disposition terminates the process.
  signal(SIGPIPE, SIG_IGN);
  XSetErrorHandler(XErrorHandlerImpl);
  XSetIOErrorHandler(XIOErrorHandlerImpl);

  vlx::HostOptions options;
  std::string error;
  if (!vlx::HostOptions::Parse(argc, argv, &options, &error)) {
    fprintf(stderr, "[vlxhost] Invalid arguments: %s\n\n%s", error.c_str(), vlx::HostOptions::Usage());
    return 2;
  }
  // Write startup failure details next to the path Java is waiting on: engine socket in engine mode, shared memory file for standalone browsers.
  const std::string& error_target = options.engine_socket.empty() ? options.shm_path : options.engine_socket;
  if (!options.engine.no_sandbox) {
#if defined(VLX_USE_SANDBOX)
    if (!CheckSandboxSupport(&error)) {
      return vlx::StartupError(error_target, error.c_str());
    }
#else
    return vlx::StartupError(error_target,
        "Linux sandbox is unavailable: this host was built with USE_SANDBOX=OFF. Rebuild with sandbox enabled, or call disableSandbox() only if you explicitly accept the risk.");
#endif
  }
  if (!options.engine_socket.empty()) {
    return RunEngine(main_args, options);
  }
  if (options.shared_texture || !options.gpu_dump_dir.empty() ||
      !options.gpu_handoff_path.empty()) {
    fprintf(stderr, "[vlxhost] Shared-texture handoff is currently implemented only on macOS, not on Linux\n");
    return 2;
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
  if (!CefInitialize(main_args, settings, app.get(), nullptr)) {
    return vlx::StartupError(options.shm_path,
        "Linux CEF initialization failed: check DISPLAY, CEF resources, and user namespace/seccomp settings; the host will not disable the sandbox automatically.");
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
  return 0;
}
