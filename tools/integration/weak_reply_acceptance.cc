#include "control_channel.h"

#include <atomic>
#include <cstdlib>
#include <iostream>
#include <memory>
#include <thread>
#include <cstring>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

namespace {
int checks = 0;
void Check(const char* label, bool condition) {
  if (!condition) {
    std::cerr << "FAIL " << label << '\n';
    std::exit(1);
  }
  ++checks;
  std::cout << "PASS " << label << '\n';
}
}

int main() {
  usleep(100000);  // Allow the owned-process observer to sample this test root.
  vlx::ControlChannel channel;
  vlx::ControlChannel::ReplyOwner owner;
  auto reply = channel.MakeReply(7, owner);
  auto copy = reply;
  Check("active query does not consume terminal", reply.IsActive() && copy.IsActive());
  std::atomic<int> admitted{0};
  std::thread one([&] { if (reply.Ok()) ++admitted; });
  std::thread two([&] { if (copy.Error("other terminal")) ++admitted; });
  one.join();
  two.join();
  Check("concurrent copies admit one terminal", admitted == 1);
  Check("terminal reply becomes inactive", !reply.IsActive() && !copy.Ok());
  auto canceled = channel.MakeReply(8, owner);
  Check("explicit cancellation wins once", canceled.Cancel() && !canceled.Cancel()
        && !canceled.Error("late"));
  auto late = channel.MakeReply(9, owner);
  vlx::ControlChannel::ReplyOwner independent;
  auto other = channel.MakeReply(10, independent);
  owner.Revoke();
  Check("revoked owner cannot start or send", !late.IsActive() && !late.Ok());
  Check("another owner stays active", other.IsActive() && other.Ok());
  vlx::ControlChannel::ReplyHandle orphan;
  {
    vlx::ControlChannel::ReplyOwner temporary;
    orphan = channel.MakeReply(11, temporary);
  }
  Check("destroyed owner cannot send", !orphan.IsActive() && !orphan.Ok());
  bool owner_races = true;
  for (int i = 0; i < 64; ++i) {
    vlx::ControlChannel::ReplyOwner race_owner;
    auto race = channel.MakeReply(100 + i, race_owner);
    std::thread callback([race] { race.Ok(); });
    race_owner.Revoke();
    callback.join();
    owner_races &= !race.IsActive() && !race.Ok();
  }
  Check("revoke races leave no late sending qualification", owner_races);
  bool lifetime_races = true;
  for (int i = 0; i < 64; ++i) {
    auto temporary = std::make_unique<vlx::ControlChannel>();
    auto race = temporary->MakeReply(200 + i);
    std::thread callback([race] { race.Ok(); });
    temporary.reset();
    callback.join();
    lifetime_races &= !race.IsActive() && !race.Ok();
  }
  Check("channel destruction races leave no dangling callback", lifetime_races);
  auto stopped = channel.MakeReply(12, independent);
  channel.Stop();
  Check("stop revokes existing and new replies", !stopped.IsActive()
        && !stopped.Ok() && !channel.MakeReply(13).Ok());
  Check("default handle cannot send", !vlx::ControlChannel::ReplyHandle().IsActive()
        && !vlx::ControlChannel::ReplyHandle().Ok());

  char directory[] = "/tmp/vlx-reply-XXXXXX";
  Check("owned socket directory created", mkdtemp(directory) != nullptr);
  std::string socket_path = std::string(directory) + "/control.sock";
  vlx::ControlChannel connected;
  std::atomic<bool> disconnected{false};
  std::string error;
  Check("real socket channel starts", connected.Start(socket_path, 2,
        [](const vlx::Message&) {}, [&] { disconnected = true; }, &error));
  int peer = socket(AF_UNIX, SOCK_STREAM, 0);
  sockaddr_un address{};
  address.sun_family = AF_UNIX;
  std::strcpy(address.sun_path, socket_path.c_str());
  timeval timeout{2, 0};
  setsockopt(peer, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout));
  Check("owned peer connects", connect(peer, reinterpret_cast<sockaddr*>(&address),
                                      sizeof(address)) == 0);
  auto wire = connected.MakeReply(0x12345678, independent);
  Check("real response admitted", wire.Send(vlx::msg::kRecordsResult,
                                           vlx::BodyWriter().I32(0).Take()));
  uint8_t frame[14];
  size_t received = 0;
  while (received < sizeof(frame)) {
    auto count = read(peer, frame + received, sizeof(frame) - received);
    if (count <= 0) break;
    received += count;
  }
  Check("reply preserves its actual request id and empty-list payload",
        received == sizeof(frame) && frame[2] == 0x12 && frame[3] == 0x34
        && frame[4] == 0x56 && frame[5] == 0x78 && frame[9] == 4
        && frame[10] == 0 && frame[11] == 0 && frame[12] == 0 && frame[13] == 0);
  auto after_disconnect = connected.MakeReply(14, independent);
  close(peer);
  for (int i = 0; i < 200 && !disconnected; ++i) usleep(5000);
  Check("real disconnect revokes pending and new replies", disconnected
        && !after_disconnect.IsActive() && !after_disconnect.Ok()
        && !connected.MakeReply(15).Ok());
  connected.Stop();
  Check("owned socket directory cleaned", rmdir(directory) == 0);
  std::cout << "RESULT " << checks << "/0\n";
}
