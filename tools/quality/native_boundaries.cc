#include "frame_writer.h"
#include "protocol.h"
#include <sys/resource.h>
#include <unistd.h>
#include <chrono>
#include <cerrno>
#include <csignal>
#include <cstdlib>
#include <cstdio>
#include <ctime>
#include <filesystem>
#include <fstream>
#include <functional>
#include <execinfo.h>
#include <limits>
#include <stdexcept>
#include <string>
#include <utility>
#include <vector>

namespace {
int passed = 0, failed = 0;
void Require(bool value, const char* reason) { if (!value) throw std::runtime_error(reason); }
void Log(const char* level, const char* name, const char* status, long long duration, const char* reason = "") {
  auto now = std::time(nullptr); std::tm local{}; localtime_r(&now, &local);
  char stamp[32]; std::strftime(stamp, sizeof(stamp), "%Y-%m-%d %H:%M:%S", &local);
  std::printf("%s [%-5s] [system] case=%s status=%s durationMs=%lld reason=%s\n", stamp, level, name, status, duration, reason);
}
void Test(const char* name, const std::function<void()>& operation) {
  auto start = std::chrono::steady_clock::now();
  try { operation(); ++passed; Log("INFO", name, "PASS", std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now()-start).count()); }
  catch (const std::exception& error) {
    ++failed; Log("ERROR", name, "FAIL", std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now()-start).count(), error.what());
    void* frames[24]; int count=backtrace(frames,24); backtrace_symbols_fd(frames,count,STDOUT_FILENO);
  }
}
size_t Descriptors() {
#if defined(__linux__)
  const char* directory = "/proc/self/fd";
#else
  const char* directory = "/dev/fd";
#endif
  size_t count = 0;
  for (const auto& entry : std::filesystem::directory_iterator(directory)) { (void)entry; ++count; }
  return count;
}
std::vector<char> Read(const std::filesystem::path& path) {
  Require(std::filesystem::file_size(path) <= 1024*1024, "fixture exceeded its 1 MiB bound");
  std::ifstream stream(path, std::ios::binary); Require(bool(stream), "fixture could not be read");
  return {std::istreambuf_iterator<char>(stream), std::istreambuf_iterator<char>()};
}
struct Fixture {
  std::filesystem::path directory;
  Fixture() { char name[] = "/tmp/vlx-native-boundary-XXXXXX"; auto path = mkdtemp(name); Require(path, "mkdtemp failed"); directory = path; }
  ~Fixture() { std::error_code error; std::filesystem::remove_all(directory, error); }
  std::string File(const char* name) const { return (directory / name).string(); }
};
}  // namespace

int main() {
  // These limits apply only to this owned probe process. A regression cannot create a giant backing file.
  rlimit files{1024*1024, 1024*1024}, memory{256*1024*1024, 256*1024*1024};
  const int file_result = setrlimit(RLIMIT_FSIZE, &files);
  const int file_error = file_result == 0 ? 0 : errno;
  char reason[192];
  std::snprintf(reason, sizeof(reason), "call=setrlimit resource=RLIMIT_FSIZE returnCode=%d errno=%d fileLimitBytes=1048576 addressLimitBytes=268435456", file_result, file_error);
  Log(file_result == 0 ? "INFO" : "ERROR", "resource-guard", file_result == 0 ? "SET" : "UNVERIFIED", 0, reason);
  if (file_result != 0) {
    Log("INFO", "resource-guard", "NOT_CALLED", 0, "call=setrlimit resource=RLIMIT_AS returnCode=NOT_CALLED errno=NOT_CALLED fileLimitBytes=1048576 addressLimitBytes=268435456");
    return 2;
  }
  const int address_result = setrlimit(RLIMIT_AS, &memory);
  const int address_error = address_result == 0 ? 0 : errno;
  std::snprintf(reason, sizeof(reason), "call=setrlimit resource=RLIMIT_AS returnCode=%d errno=%d fileLimitBytes=1048576 addressLimitBytes=268435456", address_result, address_error);
  Log(address_result == 0 ? "INFO" : "ERROR", "resource-guard", address_result == 0 ? "SET" : "UNVERIFIED", 0, reason);
  if (address_result != 0) {
    return 2;
  }
  std::signal(SIGXFSZ, SIG_IGN);
  Fixture fixture;
  Test("native-physical-pixels-rounding", [] {
    Require(vlx::PhysicalPixels(1,500)==1 && vlx::PhysicalPixels(3,1500)==5, "production half-pixel rounding differs");
    Require(vlx::PhysicalPixels(640,1000)==640 && vlx::PhysicalPixels(640,2000)==1280, "production scale conversion differs");
  });
  Test("native-physical-pixels-range", [] {
    const int max = std::numeric_limits<int>::max();
    Require(vlx::PhysicalPixels(max,1000)==max, "maximum representable physical dimension rejected");
    Require(vlx::PhysicalPixels(max,8000)==0 && vlx::PhysicalPixels(max,max)==0, "overflowing physical dimension accepted");
    Require(vlx::PhysicalPixels(0,1000)==0 && vlx::PhysicalPixels(-1,1000)==0 && vlx::PhysicalPixels(1,0)==0 && vlx::PhysicalPixels(1,-1)==0, "nonpositive input accepted");
  });
  Test("native-recreate-over-map-cap", [&] {
    const size_t before = Descriptors();
    const int above = int((uint64_t(std::numeric_limits<int32_t>::max())-16)/4+1);
    auto path = fixture.File("above-cap.shm");
    for (int index=0; index<64; ++index) {
      vlx::FrameWriter writer; std::string error;
      Require(!writer.Recreate(path, index%2 ? std::numeric_limits<int>::max() : 1, index%2 ? std::numeric_limits<int>::max() : above, &error), "over-cap mapping accepted");
      // A file-limit failure is not proof that production rejected the dimensions before file creation.
      Require(error.find("2 GiB")!=std::string::npos, "production did not reject the map cap before the safety guard");
      Require(!std::filesystem::exists(path), "invalid Recreate left a backing file");
    }
    Require(Descriptors()==before, "invalid Recreate retained descriptors");
  });
  Test("native-recreate-invalid-dimensions", [&] {
    auto path = fixture.File("invalid.shm");
    for (auto size : {std::pair<int,int>{0,2}, {-1,2}, {2,0}, {2,-1}}) {
      vlx::FrameWriter writer; std::string error;
      Require(!writer.Recreate(path,size.first,size.second,&error) && !error.empty(), "invalid dimensions did not report a failure");
      Require(!std::filesystem::exists(path), "invalid dimensions created a file");
    }
  });
  Test("native-recreate-failure-preserves-active-region", [&] {
    const size_t before = Descriptors();
    auto old = fixture.File("active.shm"), missing = fixture.File("missing/next.shm");
    {
      vlx::FrameWriter writer; std::string error; uint32_t pixels[4]={1,2,3,4};
      Require(writer.Recreate(old,2,2,&error), error.c_str()); writer.Write(pixels,2,2); auto first=Read(old);
      Require(!writer.Recreate(missing,2,2,&error) && !error.empty(), "controlled missing-directory failure not reported");
      Require(writer.width()==2 && writer.height()==2 && Read(old)==first, "failed replacement destroyed active region");
      pixels[0]=7; writer.Write(pixels,2,2); Require(Read(old)!=first, "active region unusable after failed replacement");
      writer.Close(); writer.Close();
    }
    Require(!std::filesystem::exists(missing) && Descriptors()==before, "failed replacement retained resources");
  });
  std::error_code cleanup_error; std::filesystem::remove_all(fixture.directory,cleanup_error);
  bool cleaned=!cleanup_error && !std::filesystem::exists(fixture.directory);
  auto now = std::time(nullptr); std::tm local{}; localtime_r(&now,&local); char stamp[32]; std::strftime(stamp,sizeof(stamp),"%Y-%m-%d %H:%M:%S",&local);
  std::printf("%s [%-5s] [system] event=cleanup pid=%d directory=%s removed=%s\n",stamp,cleaned?"INFO":"ERROR",int(getpid()),fixture.directory.c_str(),cleaned?"true":"false");
  std::printf("%s [%s] [system] event=summary passed=%d failed=%d unverified=0 fileLimitBytes=1048576 addressLimitBytes=268435456\n",stamp,failed?"ERROR":"INFO ",passed,failed);
  return failed || !cleaned ? 1 : 0;
}
