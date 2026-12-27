// Registry of active browsers within the host process. A single host process can run
// multiple browsers (each with its own BrowserClient, control channel, and shared-memory
// frame), and process-wide hooks use this table to locate the owning browser:
//
// * Custom scheme requests route by browser ID to that browser's SchemeService
//   (guarded by a mutex because scheme factories run on the IO thread);
// * The message loop quits after the last browser closes, unless running in engine mode
//   where shutdown waits for an explicit engine close command.
#ifndef VLXHOST_BROWSER_REGISTRY_H_
#define VLXHOST_BROWSER_REGISTRY_H_

#include <map>
#include <mutex>
#include <string>
#include <utility>

namespace vlx {

class SchemeService;

class BrowserRegistry {
 public:
  static BrowserRegistry& Get() {
    static BrowserRegistry registry;
    return registry;
  }

  void Add(int browser_id, SchemeService* scheme) {
    std::lock_guard<std::mutex> lock(mutex_);
    schemes_[browser_id] = scheme;
  }

  // Removes a browser and returns the number of remaining active browsers.
  size_t Remove(int browser_id) {
    std::lock_guard<std::mutex> lock(mutex_);
    schemes_.erase(browser_id);
    injects_.erase(browser_id);
    return schemes_.size();
  }

  // Configures injected JS and CSS for a browser (each is comma-separated base64, matching JoinInject).
  void SetInject(int browser_id, std::string js, std::string css) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (js.empty() && css.empty()) {
      injects_.erase(browser_id);
    } else {
      injects_[browser_id] = {std::move(js), std::move(css)};
    }
  }

  // Serializes injection configuration for newly spawned renderer processes: one
  // "<browser_id>:<js>:<css>" segment per browser, separated by semicolons.
  // Base64 never contains ':' or ';', avoiding delimiter collisions. Empty when no injections exist.
  std::string InjectSwitch() {
    std::lock_guard<std::mutex> lock(mutex_);
    std::string out;
    for (const auto& entry : injects_) {
      if (!out.empty()) out += ';';
      out += std::to_string(entry.first) + ':' + entry.second.first + ':' + entry.second.second;
    }
    return out;
  }

  // Engine mode: keep the process alive even after all browsers close until the engine shuts down (see engine_host.h).
  void SetKeepAlive(bool keep_alive) {
    std::lock_guard<std::mutex> lock(mutex_);
    keep_alive_ = keep_alive;
  }

  // Removes a browser and returns whether the message loop should quit (empty registry and not keep-alive).
  bool RemoveAndShouldQuit(int browser_id) {
    std::lock_guard<std::mutex> lock(mutex_);
    schemes_.erase(browser_id);
    injects_.erase(browser_id);
    return schemes_.empty() && !keep_alive_;
  }

  // Returns true when no browsers remain and keep-alive (engine mode) is disabled.
  bool ShouldQuitWhenIdle() {
    std::lock_guard<std::mutex> lock(mutex_);
    return schemes_.empty() && !keep_alive_;
  }

  size_t Size() {
    std::lock_guard<std::mutex> lock(mutex_);
    return schemes_.size();
  }

  // Looks up the custom scheme service for `browser_id`, falling back to the earliest
  // registered browser for browser-unassociated requests, or nullptr if none is registered.
  SchemeService* SchemeFor(int browser_id) {
    std::lock_guard<std::mutex> lock(mutex_);
    auto found = schemes_.find(browser_id);
    if (found != schemes_.end()) return found->second;
    return schemes_.empty() ? nullptr : schemes_.begin()->second;
  }

 private:
  BrowserRegistry() = default;
  std::mutex mutex_;
  bool keep_alive_ = false;
  std::map<int, SchemeService*> schemes_;
  std::map<int, std::pair<std::string, std::string>> injects_;
};

}  // namespace vlx

#endif  // VLXHOST_BROWSER_REGISTRY_H_
