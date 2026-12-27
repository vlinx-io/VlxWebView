#include "frame_writer.h"
#include <unistd.h>
#include <chrono>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <filesystem>
#include <fstream>
#include <functional>
#include <limits>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
int passed = 0, failed = 0;
void Require(bool value, const char* reason) { if (!value) throw std::runtime_error(reason); }
void Log(const char* level, const char* format, ...) {
  auto now = std::time(nullptr); std::tm local{}; localtime_r(&now, &local);
  char stamp[32]; std::strftime(stamp, sizeof(stamp), "%Y-%m-%d %H:%M:%S", &local);
  std::printf("%s [%-5s] [system] ", stamp, level);
  va_list args; va_start(args, format); std::vprintf(format, args); va_end(args); std::putchar('\n');
}
void Test(const char* name, const std::function<void()>& operation) {
  auto start = std::chrono::steady_clock::now();
  try { operation(); ++passed; Log("INFO", "case=%s status=PASS durationMs=%lld", name,
      static_cast<long long>(std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now()-start).count())); }
  catch (const std::exception& error) { ++failed; Log("ERROR", "case=%s status=FAIL reason=%s", name, error.what()); }
}
struct Fixture {
  std::filesystem::path directory;
  Fixture() { char name[] = "/tmp/vlx-fw-q-XXXXXX"; auto created = mkdtemp(name); Require(created != nullptr, "mkdtemp failed"); directory = created; }
  ~Fixture() { std::error_code ignored; std::filesystem::remove_all(directory, ignored); }
  std::string File(const char* name) const { return (directory/name).string(); }
};
void Create(const std::string& path, size_t bytes) {
  Require(bytes <= 1024*1024, "fixture refuses large allocation");
  std::ofstream file(path, std::ios::binary); std::vector<char> zeros(bytes); file.write(zeros.data(), zeros.size()); Require(bool(file), "fixture write failed");
}
std::vector<uint8_t> Read(const std::string& path) {
  std::ifstream file(path, std::ios::binary); Require(bool(file), "fixture read failed");
  return {std::istreambuf_iterator<char>(file), std::istreambuf_iterator<char>()};
}
uint32_t Word(const std::vector<uint8_t>& bytes, size_t index) {
  uint32_t word; Require(bytes.size() >= (index+1)*4, "short frame record"); std::memcpy(&word, bytes.data()+index*4, 4); return word;
}
size_t Descriptors() {
#if defined(__linux__)
  const char* path = "/proc/self/fd";
#else
  const char* path = "/dev/fd";
#endif
  size_t count = 0; for (const auto& entry : std::filesystem::directory_iterator(path)) { (void)entry; ++count; } return count;
}
}  // namespace

int main(int argc, char** argv) {
  Fixture fixture;
  Test("writer-golden-frame", [&] {
    auto path = fixture.File("golden.shm"); Create(path, 32); vlx::FrameWriter writer; std::string error;
    Require(writer.Open(path, 2, 2, &error), error.c_str()); uint32_t pixels[] = {0xff112233, 0xff445566, 0xff778899, 0xffaabbcc}; writer.Write(pixels, 2, 2);
    auto bytes = Read(path); Require(Word(bytes,0)==1 && Word(bytes,1)==2 && Word(bytes,2)==2 && Word(bytes,3)==1, "frame header mismatch");
    Require(std::memcmp(bytes.data()+16, pixels, sizeof(pixels))==0, "BGRA payload mismatch"); writer.Close(); writer.Close();
    Require(writer.width()==0 && writer.height()==0, "closed writer retains dimensions");
  });
  Test("writer-stale-size-discard", [&] {
    auto path=fixture.File("stale.shm"); Create(path,32); vlx::FrameWriter writer; std::string error; Require(writer.Open(path,2,2,&error),error.c_str());
    uint32_t pixels[6] = {1,2,3,4,5,6}; writer.Write(pixels,2,2); auto before=Read(path); writer.Write(pixels,3,2); Require(Read(path)==before,"old-size frame overwrote negotiated region");
  });
  Test("writer-recreate-existing-preserved", [&] {
    auto path=fixture.File("existing.shm"); Create(path,32); auto before=Read(path); vlx::FrameWriter writer; std::string error;
    Require(!writer.Recreate(path,4,4,&error),"existing region overwritten"); Require(!error.empty() && Read(path)==before,"exclusive create lost existing contents");
  });
  Test("writer-region-switch", [&] {
    auto old=fixture.File("old.shm"), next=fixture.File("next.shm"); Create(old,32); vlx::FrameWriter writer; std::string error;
    Require(writer.Open(old,2,2,&error),error.c_str()); uint32_t pixels[6]={1,2,3,4,5,6}; writer.Write(pixels,2,2); auto before=Read(old);
    Require(writer.Recreate(next,3,2,&error),error.c_str()); auto fresh=Read(next); Require(fresh.size()==40 && Word(fresh,0)==0 && Word(fresh,3)==0,"new region not zero-initialized");
    writer.Write(pixels,2,2); Require(Read(next)==fresh,"stale frame written after region switch"); writer.Write(pixels,3,2);
    Require(Read(old)==before && Word(Read(next),3)==1,"region switch corrupts old region or sequence");
  });
  Test("writer-short-open-fd-recovery", [&] {
    auto path=fixture.File("short.shm"); Create(path,1); size_t before=Descriptors();
    for(int i=0;i<64;i++) { vlx::FrameWriter writer; std::string error; Require(!writer.Open(path,2,2,&error),"short region mapped"); Require(!error.empty(),"map failure lacks error"); }
    size_t after=Descriptors(); Log("INFO","event=resource phase=failed-open fdBefore=%zu fdAfter=%zu",before,after); Require(after<=before+2,"failed Open retained descriptors");
  });
  Test("writer-zero-dimensions", [&] {
    auto path=fixture.File("zero.shm"); Create(path,16); vlx::FrameWriter writer; std::string error; Require(!writer.Open(path,0,2,&error),"zero width accepted");
  });
  Test("writer-huge-open-no-allocation", [&] {
    auto path=fixture.File("huge.shm"); Create(path,32); size_t before=Descriptors();
    for(int i=0;i<64;i++) { vlx::FrameWriter writer; std::string error; Require(!writer.Open(path,std::numeric_limits<int>::max(),std::numeric_limits<int>::max(),&error),"tiny file accepted as huge region"); }
    Require(Descriptors()<=before+2,"huge Open retained descriptors"); Require(std::filesystem::file_size(path)==32,"Open changed backing file");
  });
  Test("writer-repeat-close-64", [&] {
    auto path=fixture.File("repeat.shm"); Create(path,32); size_t before=Descriptors();
    for(int i=0;i<64;i++) { vlx::FrameWriter writer; std::string error; Require(writer.Open(path,2,2,&error),error.c_str()); uint32_t pixels[4]={1,2,3,4}; writer.Write(pixels,2,2); writer.Close(); writer.Close(); }
    Require(Descriptors()<=before+2,"normal close retained descriptors");
  });
  if (argc == 2) Test("writer-handoff-to-java", [&] {
    // Caller supplies a non-existent path inside the isolated output directory; leaves real production writer output for the Java reader.
    vlx::FrameWriter writer; std::string error; Require(writer.Recreate(argv[1],2,2,&error),error.c_str());
    uint32_t pixels[4]={0xff112233,0xff445566,0xff778899,0xffaabbcc}; writer.Write(pixels,2,2); writer.Close();
    Require(std::filesystem::file_size(argv[1])==32,"handoff region extent mismatch");
  });
  Log("INFO","event=summary passed=%d failed=%d unverified=0",passed,failed);
  return failed ? 1 : 0;
}
