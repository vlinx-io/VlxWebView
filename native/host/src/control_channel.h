// Host side of the control-plane channel: creates a Unix domain socket, waits
// for the Java peer to connect, and sends/receives framed messages.
//
// Unix domain sockets are used on Windows as well: Winsock supports AF_UNIX
// starting with Windows 10 1803, and JDK 16+ provides UnixDomainSocketAddress
// on Windows, allowing both sides to share the same transport protocol.

#ifndef VLXHOST_CONTROL_CHANNEL_H_
#define VLXHOST_CONTROL_CHANNEL_H_

#include <atomic>
#include <cstdint>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "protocol.h"

namespace vlx {

class ControlChannel {
  struct ReplyState;
 public:
  class ReplyHandle;
  // A separate token per real Browser/Profile lifetime. Copies share revocation;
  // dropping its last copy also makes outstanding replies ineligible.
  class ReplyOwner {
    struct State {
      std::mutex mutex;
      bool active = true;
    };
   public:
    ReplyOwner() : state_(std::make_shared<State>()) {}
    void Revoke() const;
    // True while not yet revoked (the owning Browser or Profile is still alive).
    // Deferred tasks can check this before touching owner state.
    bool IsActive() const;
   private:
    std::shared_ptr<State> state_;
    friend class ControlChannel;
    friend class ReplyHandle;
  };

  // Copies share one terminal decision and never retain a raw channel pointer.
  // true means the reply was admitted to Send, not that the backend succeeded
  // or the peer received it. A revoked owner/closed channel returns false.
  class ReplyHandle {
   public:
    ReplyHandle() = default;
    bool Send(uint16_t type, std::vector<uint8_t> body = {}) const;
    bool Ok() const;
    bool Error(const std::string& reason) const;
    bool Cancel() const;
    // A snapshot for avoiding new work after revocation. It neither consumes
    // the terminal reply nor makes subsequent backend work atomic with close.
    bool IsActive() const;
   private:
    std::weak_ptr<ReplyState> channel_;
    std::weak_ptr<ReplyOwner::State> owner_;
    bool has_owner_ = false;
    uint32_t request_id_ = 0;
    std::shared_ptr<std::atomic<bool>> terminal_;
    friend class ControlChannel;
  };

  // Invoked when a message arrives. Runs on the channel's reader thread; any
  // CEF access must be posted to the CEF UI thread first.
  using MessageHandler = std::function<void(const Message&)>;
  // Invoked once on the reader thread when the connection closes or times out
  // waiting for a client.
  using DisconnectHandler = std::function<void()>;

  ControlChannel();
  ~ControlChannel();

  ControlChannel(const ControlChannel&) = delete;
  ControlChannel& operator=(const ControlChannel&) = delete;

  // Starts listening and spawns the reader thread. If no client connects within
  // accept_timeout_seconds, treats it as a disconnect so the host process does
  // not linger as an orphan if Java fails during startup.
  bool Start(const std::string& socket_path,
             int accept_timeout_seconds,
             MessageHandler on_message,
             DisconnectHandler on_disconnect,
             std::string* error);

  // Thread-safe; may be called from any thread. Drops the message if already disconnected.
  void Send(const Message& message);

  void SendOk(uint32_t request_id);
  void SendError(uint32_t request_id, const std::string& reason);
  void SendEvent(uint16_t type, std::vector<uint8_t> body);

  ReplyHandle MakeReply(uint32_t request_id) const;
  ReplyHandle MakeReply(uint32_t request_id, const ReplyOwner& owner) const;

  void Stop();

 private:
  void Run(int accept_timeout_seconds);
  bool ReadFully(void* buffer, size_t size);
  void NotifyDisconnected();
  void RevokeReplies();
  // Caller must hold write_mutex_.
  void WriteAllLocked(const std::vector<uint8_t>& bytes);

  std::string socket_path_;
  // Socket descriptor. int on POSIX and SOCKET (unsigned) on Windows; stored as
  // signed 64-bit where -1 means invalid. Platform-specific I/O lives in the .cc file.
  int64_t listen_fd_ = -1;
  int64_t connection_fd_ = -1;
  // Buffers outbound messages queued before Java connects (e.g., the browser-created
  // event) and flushes them once the connection is established.
  std::vector<std::vector<uint8_t>> pending_;
  std::mutex write_mutex_;
  std::thread thread_;
  std::atomic<bool> stopping_{false};
  std::atomic<bool> disconnected_{false};
  MessageHandler on_message_;
  DisconnectHandler on_disconnect_;
  std::shared_ptr<ReplyState> reply_state_;
};

}  // namespace vlx

#endif  // VLXHOST_CONTROL_CHANNEL_H_
