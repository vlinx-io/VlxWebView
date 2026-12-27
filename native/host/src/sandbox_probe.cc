#include "sandbox_probe.h"

#include <cerrno>
#include <cstdio>
#include <cstring>
#include <vector>

#include "platform.h"

#if defined(_WIN32)
#include <process.h>
#include <windows.h>
#else
#include <unistd.h>
#endif

#if defined(__APPLE__)
// Exported by libsystem_sandbox; its header is not in the public SDK. Chromium itself
// uses it to check whether a process is sandboxed (sandbox/mac/seatbelt.cc).
// The third argument 0 is SANDBOX_FILTER_NONE.
extern "C" int sandbox_check(pid_t pid, const char* operation, int type, ...);
#endif

namespace vlx {

SandboxProbeResult ProbeSandbox(const std::string& path) {
  SandboxProbeResult result;
#if defined(_WIN32)
  result.pid = _getpid();
#else
  result.pid = static_cast<int>(getpid());
#endif

#if defined(__APPLE__)
  result.sandboxed = sandbox_check(getpid(), nullptr, 0) != 0 ? 1 : 0;
  result.detail = "seatbelt=" + std::to_string(result.sandboxed) + "; ";
#elif defined(_WIN32)
  HANDLE token = nullptr;
  if (!OpenThreadToken(GetCurrentThread(), TOKEN_QUERY, TRUE, &token) &&
      GetLastError() == ERROR_NO_TOKEN) {
    OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &token);
  }
  if (token) {
    DWORD size = 0;
    GetTokenInformation(token, TokenIntegrityLevel, nullptr, 0, &size);
    std::vector<unsigned char> buffer(size);
    DWORD app_container = 0;
    DWORD returned = 0;
    if (size && GetTokenInformation(token, TokenIntegrityLevel, buffer.data(), size, &returned) &&
        GetTokenInformation(token, TokenIsAppContainer, &app_container, sizeof(app_container), &returned)) {
      const auto label = reinterpret_cast<TOKEN_MANDATORY_LABEL*>(buffer.data());
      const DWORD integrity = *GetSidSubAuthority(label->Label.Sid,
          *GetSidSubAuthorityCount(label->Label.Sid) - 1);
      const bool restricted = IsTokenRestricted(token) != FALSE;
      if ((restricted || app_container) && integrity <= SECURITY_MANDATORY_LOW_RID) {
        result.sandboxed = 1;
      } else if (!restricted && !app_container && integrity >= SECURITY_MANDATORY_MEDIUM_RID) {
        result.sandboxed = 0;
      }
      result.detail = "restrictedToken=" + std::to_string(restricted) +
          "; integrityRid=" + std::to_string(integrity) +
          "; appContainer=" + std::to_string(app_container) + "; ";
    } else {
      result.detail = "Failed to query token status (Win32 " + std::to_string(GetLastError()) + "); ";
    }
    CloseHandle(token);
  } else {
    result.detail = "Unable to query current token (Win32 " + std::to_string(GetLastError()) + "); ";
  }
#elif defined(__linux__)
  // Inside Chromium's PID namespace, the renderer is init (PID 1) and its parent is outside
  // the namespace (PPID 0). Once the sandbox seals the filesystem, /proc is unreadable, and
  // PR_GET_SECCOMP/PR_GET_NO_NEW_PRIVS trigger Chromium's SIGSYS. Do not retain /proc file
  // descriptors or relax the sandbox for diagnostics; acceptance tests cross-check Seccomp,
  // NoNewPrivs, NSpid, and uid_map from the host side against the uniquely matched real PID.
  const int parent = static_cast<int>(getppid());
  result.sandboxed = result.pid == 1 && parent == 0 ? 1 : 0;
  result.detail = "namespacePid=" + std::to_string(result.pid) +
      "; namespaceParentPid=" + std::to_string(parent) + "; ";
#endif

#if defined(_WIN32)
  FILE* file = _wfopen(Utf8ToWide(path).c_str(), L"rb");
#else
  FILE* file = fopen(path.c_str(), "rb");
#endif
  if (file == nullptr) {
    const int error = errno;
    result.detail += std::string(strerror(error)) + " (errno " + std::to_string(error) + ")";
    return result;
  }
  char byte = 0;
  const size_t count = fread(&byte, 1, 1, file);
  fclose(file);
  result.readable = count == 1;
  result.detail += count == 1 ? "read" : "no bytes read";
  return result;
}

}  // namespace vlx
