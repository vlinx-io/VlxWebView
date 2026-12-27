#include "control_channel.h"

#if defined(_WIN32)
#include <winsock2.h>
#include <afunix.h>
#include <windows.h>
#else
#include <poll.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>
#endif

#include <cerrno>
#include <cstdio>
#include <cstring>

#include "platform.h"

namespace vlx {
namespace {

// Thin platform abstraction over WinSock and POSIX AF_UNIX sockets: handle types, closing,
// readiness polling, I/O, and error formatting. Protocol framing, connection handshake, and
// pending-message flushing sit above this layer and are shared across platforms.

#if defined(_WIN32)

using NativeSocket = SOCKET;
constexpr NativeSocket kNoSocket = INVALID_SOCKET;

NativeSocket ToNative(int64_t fd) { return fd < 0 ? kNoSocket : NativeSocket(fd); }

std::string LastSocketError() { return Win32ErrorText(unsigned long(WSAGetLastError())); }

bool EnsureWinsock() {
  static bool started = [] {
    WSADATA data;
    return WSAStartup(MAKEWORD(2, 2), &data) == 0;
  }();
  return started;
}

void CloseSocket(NativeSocket s) { closesocket(s); }

void ShutdownSocket(NativeSocket s) { shutdown(s, SD_BOTH); }

// Returns 1 when readable, 0 on timeout, or -1 on error.
int WaitReadable(NativeSocket s, int timeout_millis) {
  WSAPOLLFD waiting;
  waiting.fd = s;
  waiting.events = POLLRDNORM;
  waiting.revents = 0;
  int ready = WSAPoll(&waiting, 1, timeout_millis);
  return ready < 0 ? -1 : (ready == 0 ? 0 : 1);
}

// Returns byte count read, 0 on peer EOF, or -1 on error.
int64_t ReadSome(NativeSocket s, void* buffer, size_t size) {
  int n = recv(s, static_cast<char*>(buffer), int(size), 0);
  return n == SOCKET_ERROR ? -1 : n;
}

int64_t WriteSome(NativeSocket s, const void* buffer, size_t size) {
  int n = send(s, static_cast<const char*>(buffer), int(size), 0);
  return n == SOCKET_ERROR ? -1 : n;
}

bool WasInterrupted() { return WSAGetLastError() == WSAEINTR; }

void RemoveSocketFile(const std::string& path) { DeleteFileW(Utf8ToWide(path).c_str()); }

// Both Windows AF_UNIX and JDK 17 encode sun_path as UTF-8; do not convert to the ANSI system code page.
std::string SocketPathBytes(const std::string& path) { return path; }

#else

using NativeSocket = int;
constexpr NativeSocket kNoSocket = -1;

NativeSocket ToNative(int64_t fd) { return NativeSocket(fd); }

std::string LastSocketError() { return strerror(errno); }

bool EnsureWinsock() { return true; }

void CloseSocket(NativeSocket s) { close(s); }

void ShutdownSocket(NativeSocket s) { shutdown(s, SHUT_RDWR); }

int WaitReadable(NativeSocket s, int timeout_millis) {
  pollfd waiting;
  waiting.fd = s;
  waiting.events = POLLIN;
  waiting.revents = 0;
  int ready = poll(&waiting, 1, timeout_millis);
  return ready < 0 ? -1 : (ready == 0 ? 0 : 1);
}

int64_t ReadSome(NativeSocket s, void* buffer, size_t size) { return read(s, buffer, size); }

int64_t WriteSome(NativeSocket s, const void* buffer, size_t size) {
  return write(s, buffer, size);
}

bool WasInterrupted() { return errno == EINTR; }

void RemoveSocketFile(const std::string& path) { unlink(path.c_str()); }

std::string SocketPathBytes(const std::string& path) { return path; }

#endif

}  // namespace

struct ControlChannel::ReplyState {
  std::mutex mutex;
  ControlChannel* channel = nullptr;
};

ControlChannel::ControlChannel() : reply_state_(std::make_shared<ReplyState>()) {
  reply_state_->channel = this;
}

bool ControlChannel::ReplyOwner::IsActive() const {
  std::lock_guard<std::mutex> lock(state_->mutex);
  return state_->active;
}

void ControlChannel::ReplyOwner::Revoke() const {
  std::lock_guard<std::mutex> lock(state_->mutex);
  state_->active = false;
}

ControlChannel::ReplyHandle ControlChannel::MakeReply(uint32_t request_id) const {
  ReplyHandle reply;
  reply.channel_ = reply_state_;
  reply.request_id_ = request_id;
  reply.terminal_ = std::make_shared<std::atomic<bool>>(false);
  return reply;
}

ControlChannel::ReplyHandle ControlChannel::MakeReply(
    uint32_t request_id, const ReplyOwner& owner) const {
  ReplyHandle reply = MakeReply(request_id);
  reply.owner_ = owner.state_;
  reply.has_owner_ = true;
  return reply;
}

bool ControlChannel::ReplyHandle::Cancel() const {
  return terminal_ && !terminal_->exchange(true);
}

bool ControlChannel::ReplyHandle::IsActive() const {
  if (!terminal_ || terminal_->load()) return false;
  std::shared_ptr<ReplyOwner::State> owner;
  std::unique_lock<std::mutex> owner_lock;
  if (has_owner_) {
    owner = owner_.lock();
    if (!owner) return false;
    owner_lock = std::unique_lock<std::mutex>(owner->mutex);
    if (!owner->active) return false;
  }
  auto channel = channel_.lock();
  if (!channel) return false;
  std::lock_guard<std::mutex> lock(channel->mutex);
  return channel->channel && !terminal_->load();
}

bool ControlChannel::ReplyHandle::Send(
    uint16_t type, std::vector<uint8_t> body) const {
  if (!Cancel()) return false;
  // Lock order: owner, channel lifetime, channel write. Revoke only takes its
  // own lock, so it waits for an admitted send without reversing this order.
  std::shared_ptr<ReplyOwner::State> owner;
  std::unique_lock<std::mutex> owner_lock;
  if (has_owner_) {
    owner = owner_.lock();
    if (!owner) return false;
    owner_lock = std::unique_lock<std::mutex>(owner->mutex);
    if (!owner->active) return false;
  }
  auto channel = channel_.lock();
  if (!channel) return false;
  std::lock_guard<std::mutex> lock(channel->mutex);
  if (!channel->channel) return false;
  channel->channel->Send(Message{type, request_id_, std::move(body)});
  return true;
}

bool ControlChannel::ReplyHandle::Ok() const {
  return Send(msg::kOk);
}

bool ControlChannel::ReplyHandle::Error(const std::string& reason) const {
  return Send(msg::kError, BodyWriter().Str(reason).Take());
}

void ControlChannel::RevokeReplies() {
  std::lock_guard<std::mutex> lock(reply_state_->mutex);
  reply_state_->channel = nullptr;
}

ControlChannel::~ControlChannel() {
  Stop();
}

bool ControlChannel::Start(const std::string& socket_path,
                           int accept_timeout_seconds,
                           MessageHandler on_message,
                           DisconnectHandler on_disconnect,
                           std::string* error) {
  if (!EnsureWinsock()) {
    *error = "Failed to initialize Winsock";
    return false;
  }
  const std::string path_bytes = SocketPathBytes(socket_path);
  if (path_bytes.size() >= sizeof(sockaddr_un::sun_path)) {
    *error = "Socket path too long (max " + std::to_string(sizeof(sockaddr_un::sun_path) - 1) +
             " bytes): " + socket_path;
    return false;
  }

  NativeSocket listener = socket(AF_UNIX, SOCK_STREAM, 0);
  if (listener == kNoSocket) {
    *error = "Failed to create socket: " + LastSocketError();
    return false;
  }

  // Remove any stale socket file from a previous run so bind() does not fail with EADDRINUSE.
  RemoveSocketFile(socket_path);

  sockaddr_un address;
  memset(&address, 0, sizeof(address));
  address.sun_family = AF_UNIX;
  strncpy(address.sun_path, path_bytes.c_str(), sizeof(address.sun_path) - 1);
  if (bind(listener, reinterpret_cast<sockaddr*>(&address), sizeof(address)) != 0) {
    *error = "Failed to bind " + socket_path + ": " + LastSocketError();
    CloseSocket(listener);
    return false;
  }
  if (listen(listener, 1) != 0) {
    *error = "Failed to listen on socket: " + LastSocketError();
    CloseSocket(listener);
    return false;
  }

  listen_fd_ = int64_t(listener);
  socket_path_ = socket_path;
  on_message_ = std::move(on_message);
  on_disconnect_ = std::move(on_disconnect);
  thread_ = std::thread(&ControlChannel::Run, this, accept_timeout_seconds);
  return true;
}

void ControlChannel::Run(int accept_timeout_seconds) {
  // Wait for Java to connect. If it times out, Java failed to attach, so treat as disconnected
  // and let the host exit cleanly. Poll in 200 ms slices so Stop() can interrupt promptly.
  const NativeSocket listener = ToNative(listen_fd_);
  int waited_millis = 0;
  int timeout_millis = accept_timeout_seconds * 1000;
  int ready = 0;
  while (!stopping_.load() && waited_millis < timeout_millis) {
    ready = WaitReadable(listener, 200);
    if (ready != 0) {
      break;
    }
    waited_millis += 200;
  }
  if (ready <= 0) {
    if (!stopping_.load()) {
      fprintf(stderr, "[vlxhost] Timed out waiting for control channel connection after %d seconds\n", accept_timeout_seconds);
    }
    NotifyDisconnected();
    return;
  }

  NativeSocket accepted = accept(listener, nullptr, nullptr);
  if (accepted == kNoSocket) {
    if (!stopping_.load()) {
      fprintf(stderr, "[vlxhost] Failed to accept connection: %s\n", LastSocketError().c_str());
    }
    NotifyDisconnected();
    return;
  }
  {
    std::lock_guard<std::mutex> lock(write_mutex_);
    connection_fd_ = int64_t(accepted);
    for (const std::vector<uint8_t>& bytes : pending_) {
      WriteAllLocked(bytes);
    }
    pending_.clear();
  }
  fprintf(stderr, "[vlxhost] Control channel connected\n");

  uint8_t header[kHeaderSize];
  while (!stopping_.load()) {
    if (!ReadFully(header, sizeof(header))) {
      break;
    }
    Message message;
    message.type = uint16_t(header[0] << 8 | header[1]);
    message.request_id = uint32_t(header[2]) << 24 | uint32_t(header[3]) << 16 |
                         uint32_t(header[4]) << 8 | uint32_t(header[5]);
    uint32_t length = uint32_t(header[6]) << 24 | uint32_t(header[7]) << 16 |
                      uint32_t(header[8]) << 8 | uint32_t(header[9]);
    if (length > kMaxBodySize) {
      fprintf(stderr, "[vlxhost] Invalid message body length: %u, disconnecting\n", length);
      break;
    }
    message.body.resize(length);
    if (length > 0 && !ReadFully(message.body.data(), length)) {
      break;
    }
    on_message_(message);
  }

  fprintf(stderr, "[vlxhost] Control channel disconnected\n");
  NotifyDisconnected();
}

bool ControlChannel::ReadFully(void* buffer, size_t size) {
  const NativeSocket connection = ToNative(connection_fd_);
  uint8_t* out = static_cast<uint8_t*>(buffer);
  size_t done = 0;
  while (done < size) {
    int64_t n = ReadSome(connection, out + done, size - done);
    if (n > 0) {
      done += size_t(n);
      continue;
    }
    if (n < 0 && WasInterrupted()) {
      continue;
    }
    return false;   // Peer closed connection or read error occurred.
  }
  return true;
}

void ControlChannel::Send(const Message& message) {
  std::vector<uint8_t> bytes = EncodeMessage(message);
  std::lock_guard<std::mutex> lock(write_mutex_);
  if (disconnected_.load()) {
    return;
  }
  if (connection_fd_ < 0) {
    // Buffer early messages until connected; cap queue size in case the peer never connects.
    if (pending_.size() < 64) {
      pending_.push_back(std::move(bytes));
    }
    return;
  }
  WriteAllLocked(bytes);
}

void ControlChannel::WriteAllLocked(const std::vector<uint8_t>& bytes) {
  const NativeSocket connection = ToNative(connection_fd_);
  size_t done = 0;
  while (done < bytes.size()) {
    int64_t n = WriteSome(connection, bytes.data() + done, bytes.size() - done);
    if (n > 0) {
      done += size_t(n);
      continue;
    }
    if (n < 0 && WasInterrupted()) {
      continue;
    }
    // Write failure means the peer is gone; the reader thread will detect EOF/error imminently.
    return;
  }
}

void ControlChannel::SendOk(uint32_t request_id) {
  Message message;
  message.type = msg::kOk;
  message.request_id = request_id;
  Send(message);
}

void ControlChannel::SendError(uint32_t request_id, const std::string& reason) {
  Message message;
  message.type = msg::kError;
  message.request_id = request_id;
  message.body = BodyWriter().Str(reason).Take();
  Send(message);
}

void ControlChannel::SendEvent(uint16_t type, std::vector<uint8_t> body) {
  Message message;
  message.type = type;
  message.request_id = 0;   // One-way events carry request_id = 0.
  message.body = std::move(body);
  Send(message);
}

void ControlChannel::NotifyDisconnected() {
  RevokeReplies();
  if (disconnected_.exchange(true)) {
    return;
  }
  if (on_disconnect_) {
    on_disconnect_();
  }
}

void ControlChannel::Stop() {
  RevokeReplies();
  if (stopping_.exchange(true)) {
    return;
  }
  // Shut down socket handles first to unblock the reader thread waiting in ReadSome/WaitReadable.
  if (connection_fd_ >= 0) {
    ShutdownSocket(ToNative(connection_fd_));
  }
  if (listen_fd_ >= 0) {
    ShutdownSocket(ToNative(listen_fd_));
    CloseSocket(ToNative(listen_fd_));
    listen_fd_ = -1;
  }
  if (thread_.joinable()) {
    // Detach rather than join if Stop() is called indirectly from the reader thread's own disconnect callback.
    if (thread_.get_id() == std::this_thread::get_id()) {
      thread_.detach();
    } else {
      thread_.join();
    }
  }
  if (connection_fd_ >= 0) {
    CloseSocket(ToNative(connection_fd_));
    connection_fd_ = -1;
  }
  if (!socket_path_.empty()) {
    RemoveSocketFile(socket_path_);
    socket_path_.clear();
  }
}

}  // namespace vlx
