#include "engine_host.h"

#include <cstdio>
#include <utility>

#include "include/base/cef_callback.h"
#include "include/cef_app.h"
#include "include/cef_task.h"
#include "include/wrapper/cef_closure_task.h"

#include "browser_registry.h"
#include "platform.h"

namespace vlx {

namespace {

// Java connects immediately after issuing a create request; treat the slot as
// abandoned if no connection arrives within this timeout.
constexpr int kBrowserAcceptTimeoutSeconds = 30;

}  // namespace

EngineHost::EngineHost(HostOptions options, CefRefPtr<HostApp> app)
    : options_(std::move(options)), app_(app) {
  BrowserRegistry::Get().SetKeepAlive(true);
}

EngineHost::~EngineHost() {
  Stop();
}

bool EngineHost::Start(int accept_timeout_seconds, std::string* error) {
  return channel_.Start(
      options_.engine_socket, accept_timeout_seconds,
      [this](const Message& message) { OnMessage(message); },
      [this]() {
        CefPostTask(TID_UI, base::BindOnce(&EngineHost::DoShutdown, base::Unretained(this),
                                           std::string("Engine channel disconnected"), uint32_t(0)));
      },
      error);
}

void EngineHost::Stop() {
  channel_.Stop();
  for (auto& slot : slots_) {
    slot->channel.Stop();
    slot->frame_writer.Close();
  }
}

void EngineHost::OnMessage(const Message& message) {
  switch (message.type) {
    case msg::kEngineNewBrowser: {
      BodyReader reader(message.body);
      int32_t count = reader.I32();
      std::vector<std::string> args;
      for (int32_t i = 0; reader.ok() && i < count; i++) {
        args.push_back(reader.Str());
      }
      if (!reader.ok() || count < 0) {
        channel_.SendError(message.request_id, "Malformed create-browser request");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&EngineHost::DoNewBrowser, base::Unretained(this),
                                         std::move(args), message.request_id));
      return;
    }
    case msg::kEngineNewProfile: {
      BodyReader reader(message.body);
      std::string cache_path = reader.Str();
      if (!reader.ok()) {
        channel_.SendError(message.request_id, "Malformed create-profile request");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&EngineHost::DoNewProfile, base::Unretained(this),
                                         std::move(cache_path), message.request_id));
      return;
    }
    case msg::kEngineDeleteProfile: {
      BodyReader reader(message.body);
      int32_t profile_id = reader.I32();
      if (!reader.ok()) {
        channel_.SendError(message.request_id, "Malformed delete-profile request");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&EngineHost::DoDeleteProfile, base::Unretained(this),
                                         profile_id, message.request_id));
      return;
    }
    case msg::kEngineProfileService: {
      BodyReader reader(message.body);
      int32_t profile_id = reader.I32();
      std::string socket_path = reader.Str();
      if (!reader.ok() || socket_path.empty()) {
        channel_.SendError(message.request_id, "Malformed open-profile-service request");
        return;
      }
      CefPostTask(TID_UI, base::BindOnce(&EngineHost::DoProfileService, base::Unretained(this),
                                         profile_id, std::move(socket_path), message.request_id));
      return;
    }
    case msg::kEngineShutdown:
      CefPostTask(TID_UI, base::BindOnce(&EngineHost::DoShutdown, base::Unretained(this),
                                         std::string("Engine shutdown"), message.request_id));
      return;
    default:
      channel_.SendError(message.request_id,
                         "Unknown message type on engine channel: " + std::to_string(message.type));
      return;
  }
}

void EngineHost::DoNewBrowser(std::vector<std::string> args, uint32_t request_id) {
  if (shutting_down_) {
    channel_.SendError(request_id, "Engine is shutting down");
    return;
  }
  // Start from process-level options and overlay per-browser arguments.
  // Custom schemes are process-wide and cannot be added per browser.
  HostOptions options = options_;
  options.engine_socket.clear();
  options.custom_schemes.clear();
  std::vector<char*> argv;
  static char program[] = "vlxhost";
  argv.push_back(program);
  for (std::string& arg : args) {
    argv.push_back(arg.data());
  }
  std::string error;
  if (!HostOptions::Parse(int(argv.size()), argv.data(), &options, &error)) {
    channel_.SendError(request_id, error);
    return;
  }

  auto slot = std::make_unique<Slot>();
  const int physical_width = PhysicalPixels(options.width, options.scale_permille);
  const int physical_height = PhysicalPixels(options.height, options.scale_permille);
  if (!slot->frame_writer.Open(options.shm_path, physical_width, physical_height, &error)) {
    channel_.SendError(request_id, error);
    return;
  }
  slot->client = new BrowserClient(&slot->frame_writer, &slot->channel, DirectoryOf(options.shm_path),
                                   options_.cache_path, options.width, options.height,
                                   options.scale_permille, options_.devtools_port, options.trace_input);
  slot->client->SetEngine(app_->engine());
  slot->client->SetWindowed(options.windowed);
  InstallPopupFactory(slot->client);
  CefRefPtr<BrowserClient> client = slot->client;
  if (!slot->channel.Start(
          options.socket_path, kBrowserAcceptTimeoutSeconds,
          [client](const Message& message) { client->HandleRequest(message); },
          [client]() { client->OnControlDisconnected(); }, &error)) {
    slot->frame_writer.Close();
    channel_.SendError(request_id, error);
    return;
  }
  fprintf(stderr, "[vlxhost] Created browser %s in engine, logical %dx%d, control channel %s\n",
          options.instance_id.c_str(), options.width, options.height, options.socket_path.c_str());
  if (!app_->CreateBrowserFor(client, options.url, options.settings, options.frame_rate,
                              options.profile_id)) {
    slot->channel.Stop();
    slot->frame_writer.Close();
    channel_.SendError(request_id, "Profile not found: " + std::to_string(options.profile_id));
    return;
  }
  slots_.push_back(std::move(slot));
  channel_.SendOk(request_id);
}

void EngineHost::DoNewProfile(std::string cache_path, uint32_t request_id) {
  if (shutting_down_) {
    channel_.SendError(request_id, "Engine is shutting down");
    return;
  }
  const int id = app_->AddProfile(cache_path);
  fprintf(stderr, "[vlxhost] Created profile %d: %s\n", id,
          cache_path.empty() ? "(incognito)" : cache_path.c_str());
  Message reply;
  reply.type = msg::kOk;
  reply.request_id = request_id;
  reply.body = BodyWriter().I32(id).Take();
  channel_.Send(reply);
}

void EngineHost::DoProfileService(int32_t profile_id, std::string socket_path, uint32_t request_id) {
  if (shutting_down_) {
    channel_.SendError(request_id, "Engine is shutting down");
    return;
  }
  CefRefPtr<CefRequestContext> context = app_->ContextFor(profile_id);
  if (!context) {
    channel_.SendError(request_id, "Profile not found: " + std::to_string(profile_id));
    return;
  }
  // Profile service channels do not produce frames: leave frame_writer unopened with 1x1 placeholder size.
  auto slot = std::make_unique<Slot>();
  slot->client = new BrowserClient(&slot->frame_writer, &slot->channel, DirectoryOf(socket_path),
                                   options_.cache_path, 1, 1, 1000, options_.devtools_port, false);
  slot->client->SetEngine(app_->engine());
  slot->client->AttachRequestContext(context);
  slot->profile_id = profile_id;
  CefRefPtr<BrowserClient> client = slot->client;
  std::string error;
  if (!slot->channel.Start(
          socket_path, kBrowserAcceptTimeoutSeconds,
          [client](const Message& message) { client->HandleRequest(message); },
          [client]() { client->OnControlDisconnected(); }, &error)) {
    channel_.SendError(request_id, error);
    return;
  }
  fprintf(stderr, "[vlxhost] Profile %d service channel %s\n", profile_id, socket_path.c_str());
  slots_.push_back(std::move(slot));
  channel_.SendOk(request_id);
}

void EngineHost::DoDeleteProfile(int32_t profile_id, uint32_t request_id) {
  // Service slots stay allocated until process exit (see slots_), but their
  // CefRequestContext reference must be released immediately so Chromium closes
  // profile files (otherwise directory removal fails on Windows).
  for (auto& slot : slots_) {
    if (slot->profile_id == profile_id && slot->client) slot->client->DetachRequestContext();
  }
  if (!app_->RemoveProfile(profile_id)) {
    channel_.SendError(request_id, "Profile not found: " + std::to_string(profile_id));
    return;
  }
  channel_.SendOk(request_id);
}

void EngineHost::InstallPopupFactory(CefRefPtr<BrowserClient> client) {
  client->SetPopupFactory([this](int width, int height, int scale_permille, BrowserClient::PopupSlot* out,
                                 std::string* error) {
    return CreatePopup(width, height, scale_permille, out, error);
  });
}

bool EngineHost::CreatePopup(int width, int height, int scale_permille, BrowserClient::PopupSlot* out,
                             std::string* error) {
  if (shutting_down_) {
    *error = "Engine is shutting down";
    return false;
  }
  // Place under the engine socket's directory, which Java already selected to fit Unix socket path length limits.
  const std::string id = "popup-" + std::to_string(next_popup_++);
  const std::string directory = DirectoryOf(options_.engine_socket) + "/" + id;
  if (!MakePrivateDirectory(directory)) {
    *error = "Failed to create popup directory " + directory;
    return false;
  }
  auto slot = std::make_unique<Slot>();
  const std::string shm_path = directory + "/frame.shm";
  const std::string socket_path = directory + "/control.sock";
  if (!slot->frame_writer.Recreate(shm_path, PhysicalPixels(width, scale_permille),
                                   PhysicalPixels(height, scale_permille), error)) {
    return false;
  }
  slot->client = new BrowserClient(&slot->frame_writer, &slot->channel, directory, options_.cache_path, width,
                                   height, scale_permille, options_.devtools_port, false);
  slot->client->SetEngine(app_->engine());
  InstallPopupFactory(slot->client);
  CefRefPtr<BrowserClient> client = slot->client;
  if (!slot->channel.Start(
          socket_path, kBrowserAcceptTimeoutSeconds,
          [client](const Message& message) { client->HandleRequest(message); },
          [client]() { client->OnControlDisconnected(); }, error)) {
    slot->frame_writer.Close();
    return false;
  }
  fprintf(stderr, "[vlxhost] Created popup %s in engine, logical %dx%d\n", id.c_str(), width, height);
  out->client = client;
  out->instance_id = id;
  out->shm_path = shm_path;
  out->socket_path = socket_path;
  slots_.push_back(std::move(slot));
  return true;
}

void EngineHost::DoShutdown(std::string reason, uint32_t request_id) {
  if (request_id != 0) {
    channel_.SendOk(request_id);
  }
  if (shutting_down_) return;
  shutting_down_ = true;
  fprintf(stderr, "[vlxhost] Engine shutting down: %s\n", reason.c_str());
  // Disable keep-alive so the last browser's OnBeforeClose quits the message loop, or quit now if idle.
  BrowserRegistry::Get().SetKeepAlive(false);
  for (auto& slot : slots_) {
    Message shutdown;
    shutdown.type = msg::kShutdown;
    slot->client->HandleRequest(shutdown);
  }
  if (BrowserRegistry::Get().ShouldQuitWhenIdle()) {
    CefQuitMessageLoop();
  }
}

}  // namespace vlx
