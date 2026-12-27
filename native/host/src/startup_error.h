// Startup failure diagnostics: writes the failure reason into the instance directory
// so Java can retrieve it even when standard handles are inherited.
#ifndef VLXHOST_STARTUP_ERROR_H_
#define VLXHOST_STARTUP_ERROR_H_

#include <cstdio>
#include <ctime>
#include <string>

#include "platform.h"

namespace vlx {

inline int StartupError(const std::string& shm_path, const char* reason) {
  char timestamp[32] = {};
  const time_t now = time(nullptr);
  tm local = {};
#if defined(_WIN32)
  localtime_s(&local, &now);
#else
  localtime_r(&now, &local);
#endif
  strftime(timestamp, sizeof(timestamp), "%Y-%m-%d %H:%M:%S", &local);
  fprintf(stderr, "%s [ERROR] [system] event=startup_failed reason=%s\n", timestamp, reason);
  fflush(stderr);
  if (shm_path.empty()) {
    return 78;
  }
  const std::string path = DirectoryOf(shm_path) + "/startup-error.txt";
#if defined(_WIN32)
  FILE* file = _wfopen(Utf8ToWide(path).c_str(), L"wb");
#else
  FILE* file = fopen(path.c_str(), "wb");
#endif
  if (file) {
    fprintf(file, "%s", reason);
    fclose(file);
  }
  return 78;
}

}  // namespace vlx
#endif  // VLXHOST_STARTUP_ERROR_H_
