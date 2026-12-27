#include "control_channel.h"
#include "protocol.h"

#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>
#include <csignal>
#include <cstdarg>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <filesystem>
#include <functional>
#include <future>
#include <stdexcept>
#include <string>
#include <thread>

namespace {
int passed = 0, failed = 0;
using namespace std::chrono_literals;
void Require(bool result, const char* message) { if (!result) throw std::runtime_error(message); }
void Log(const char* level, const char* format, ...) {
  auto now = std::time(nullptr); std::tm local{}; localtime_r(&now, &local);
  char stamp[32]; std::strftime(stamp, sizeof(stamp), "%Y-%m-%d %H:%M:%S", &local);
  std::printf("%s [%-5s] [system] ", stamp, level);
  va_list args; va_start(args, format); std::vprintf(format, args); va_end(args); std::putchar('\n');
}
void Test(const char* name, const std::function<void()>& operation) {
  auto start=std::chrono::steady_clock::now();
  try { operation(); ++passed; Log("INFO", "case=%s status=PASS durationMs=%lld", name, static_cast<long long>(std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now()-start).count())); }
  catch (const std::exception& error) { ++failed; Log("ERROR", "case=%s status=FAIL reason=%s", name, error.what()); }
}
struct Peer {
  vlx::ControlChannel channel;
  std::string directory, path;
  int fd = -1;
  std::atomic<int> calls{0}, disconnects{0};
  std::promise<void> disconnected;
  std::future<void> disconnect = disconnected.get_future();
  std::function<void(const vlx::Message&)> receive;
  explicit Peer(bool connect_now = true, int accept_timeout = 5,
                std::function<void(const vlx::Message&)> handler = {}) : receive(std::move(handler)) {
    char templ[] = "/tmp/vlx-nq-XXXXXX";
    auto created = mkdtemp(templ); Require(created != nullptr, "mkdtemp failed");
    directory = created; path = directory + "/control.sock";
    std::string error;
    Require(channel.Start(path, accept_timeout, [this](const vlx::Message& message) {
      ++calls; if (receive) receive(message);
    }, [this] { if (++disconnects == 1) disconnected.set_value(); }, &error), error.c_str());
    if (connect_now) {
      fd = socket(AF_UNIX, SOCK_STREAM, 0); Require(fd >= 0, "socket failed");
      sockaddr_un address{}; address.sun_family = AF_UNIX; std::strncpy(address.sun_path, path.c_str(), sizeof(address.sun_path)-1);
      Require(connect(fd, reinterpret_cast<sockaddr*>(&address), sizeof(address)) == 0, "connect failed");
    }
  }
  void Write(const std::vector<uint8_t>& bytes) {
    size_t offset = 0;
    while (offset < bytes.size()) {
      auto n = write(fd, bytes.data()+offset, bytes.size()-offset);
      Require(n > 0, "peer write failed"); offset += size_t(n);
    }
  }
  void Header(uint32_t length, const std::vector<uint8_t>& body = {}) {
    auto bytes=vlx::EncodeMessage({vlx::msg::kNavigate, 17, body});
    bytes[6]=uint8_t(length>>24); bytes[7]=uint8_t(length>>16); bytes[8]=uint8_t(length>>8); bytes[9]=uint8_t(length);
    Write(bytes);
  }
  void AwaitDisconnect() {
    Require(disconnect.wait_for(3s)==std::future_status::ready, "disconnect timed out");
    Require(disconnects==1, "duplicate disconnect");
  }
  ~Peer() {
    if(fd>=0) { shutdown(fd,SHUT_RDWR); close(fd); }
    channel.Stop(); std::filesystem::remove_all(directory);
  }
};
}  // namespace

int main() {
  std::signal(SIGPIPE, SIG_IGN);
  Test("native-independent-golden", [] {
    std::vector<uint8_t> expected{0x12,0x34,0,0,0,3,'a',0xc3,0xa9};
    auto actual=vlx::BodyWriter().U16(0x1234).Str("a\xc3\xa9").Take();
    Require(actual==expected,"golden body mismatch"); vlx::BodyReader reader(expected);
    Require(reader.U16()==0x1234 && reader.Str()=="a\xc3\xa9" && reader.ok(),"golden reader mismatch");
    std::vector<uint8_t> header{0,1,0,0,0,17,0,0,0,0};
    Require(vlx::EncodeMessage({vlx::msg::kNavigate,17,{}})==header,"golden header mismatch");
  });
  Test("native-overflow-reader", [] {
    auto body=vlx::BodyWriter().I32(0x7fffffff).Take(); vlx::BodyReader string(body), bytes(body);
    Require(string.Str().empty() && !string.ok(),"oversized string accepted");
    Require(bytes.Bytes().empty() && !bytes.ok(),"oversized bytes accepted");
  });
  for(uint32_t length : {uint32_t(vlx::kMaxBodySize+1), uint32_t(0xffffffff)}) {
    Test(length==0xffffffff ? "native-length-uintmax" : "native-length-over-limit", [length] {
      Peer peer; peer.Header(length); peer.AwaitDisconnect(); Require(peer.calls==0,"bad length dispatched");
    });
  }
  Test("native-truncated-body", [] {
    Peer peer; peer.Header(4,{1}); shutdown(peer.fd,SHUT_WR); peer.AwaitDisconnect(); Require(peer.calls==0,"truncated body dispatched");
  });
  Test("native-truncated-header", [] {
    Peer peer; peer.Write({0,1,0}); shutdown(peer.fd,SHUT_WR); peer.AwaitDisconnect(); Require(peer.calls==0,"truncated header dispatched");
  });
  Test("native-exact-16MiB", [] {
    std::promise<bool> received; auto done=received.get_future();
    Peer peer(false,5,[&](const vlx::Message& message) {
      received.set_value(message.request_id==17 && message.body.size()==vlx::kMaxBodySize && message.body.front()==13 && message.body.back()==27);
    });
    peer.fd=socket(AF_UNIX,SOCK_STREAM,0); Require(peer.fd>=0,"socket failed");
    sockaddr_un address{}; address.sun_family=AF_UNIX; std::strncpy(address.sun_path,peer.path.c_str(),sizeof(address.sun_path)-1);
    Require(connect(peer.fd,reinterpret_cast<sockaddr*>(&address),sizeof(address))==0,"connect failed");
    std::vector<uint8_t> body(vlx::kMaxBodySize); body.front()=13; body.back()=27; peer.Header(vlx::kMaxBodySize,body);
    Require(done.wait_for(5s)==std::future_status::ready && done.get(),"16MiB boundary corrupted");
  });
  Test("native-accept-timeout", [] { Peer peer(false,1); peer.AwaitDisconnect(); Require(peer.calls==0,"message without client"); });
  Test("native-stop-before-accept", [] {
    Peer peer(false); auto start=std::chrono::steady_clock::now(); peer.channel.Stop();
    Require(std::chrono::steady_clock::now()-start < 1s,"Stop blocked before accept");
    Require(!std::filesystem::exists(peer.path),"socket remained after Stop");
  });
  Test("native-repeat-close-32", [] {
    for(int i=0;i<32;++i) { Peer peer; shutdown(peer.fd,SHUT_WR); peer.AwaitDisconnect(); peer.channel.Stop(); peer.channel.Stop(); Require(!std::filesystem::exists(peer.path),"socket remained"); }
  });
  Log("INFO", "event=summary passed=%d failed=%d unverified=0", passed, failed);
  return failed ? 1 : 0;
}
