// Sandbox probe: queries from inside the renderer process whether it is sandboxed
// and attempts to read a local file.
//
// Checking launch flags alone is not enough to prove the sandbox is active: absence
// of --no-sandbox does not guarantee the process actually entered the sandbox.
// The renderer must try to read a file and be denied. Used by SandboxAcceptance.
//
// Flow: Java sends BROWSER_OP (sub-op kSandboxProbe), the browser process forwards
// it to the main frame's renderer process, which runs the probe and sends the result back.

#ifndef VLXHOST_SANDBOX_PROBE_H_
#define VLXHOST_SANDBOX_PROBE_H_

#include <string>

namespace vlx {

namespace sandboxmsg {
// Browser process -> renderer process: args = [request_id (string), file_path]
constexpr char kProbe[] = "vlx.sandbox.probe";
// Renderer process -> browser process: args = [request_id, pid, sandboxed, readable, detail]
constexpr char kProbeResult[] = "vlx.sandbox.probe-result";
}  // namespace sandboxmsg

struct SandboxProbeResult {
  int pid = 0;
  // 1 if sandboxed, 0 if not, -1 if unavailable on this platform.
  int sandboxed = -1;
  bool readable = false;
  // Process isolation evidence and file read outcome; never includes file contents.
  std::string detail;
};

// Probe the current process. Call only from a renderer process.
SandboxProbeResult ProbeSandbox(const std::string& path);

}  // namespace vlx

#endif  // VLXHOST_SANDBOX_PROBE_H_
