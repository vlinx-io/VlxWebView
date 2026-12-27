// Streaming response body for UrlRequestJob: Java pushes chunks via write() and finalizes
// with complete() or fail().
//
// Arrival order between producer and consumer is arbitrary: Java may push all chunks before
// CEF starts reading, or CEF may call Read before data arrives. An ID-keyed shared buffer
// coordinates both sides regardless of which arrives first:
//
// * Chunks arrive on the control-channel reader thread (Append / End);
// * CEF reads on the IO thread (Read). When the buffer is empty and not yet finished, Read
//   records the callback and defers completion until the next chunk or End arrives.
//
// Stream IDs are assigned by Java and are distinct from interception IDs and custom-scheme request IDs.
#ifndef VLXHOST_JOB_STREAM_H_
#define VLXHOST_JOB_STREAM_H_

#include <algorithm>
#include <cctype>
#include <cstdint>
#include <cstring>
#include <map>
#include <memory>
#include <mutex>
#include <string>
#include <utility>
#include <vector>

#include "include/cef_resource_handler.h"

namespace vlx {

// Extracts the `charset` parameter from a Content-Type response header, or returns an empty string
// if absent. Passing only a MIME type without a charset causes pages to default to windows-1252,
// corrupting multi-byte UTF-8 text.
inline std::string CharsetFromHeaders(const std::vector<std::pair<std::string, std::string>>& headers) {
  for (const auto& header : headers) {
    std::string name = header.first;
    std::transform(name.begin(), name.end(), name.begin(), [](unsigned char c) { return char(std::tolower(c)); });
    if (name != "content-type") continue;
    std::string value = header.second;
    std::string lower = value;
    std::transform(lower.begin(), lower.end(), lower.begin(), [](unsigned char c) { return char(std::tolower(c)); });
    size_t at = lower.find("charset=");
    if (at == std::string::npos) return "";
    std::string charset = value.substr(at + 8);
    size_t end = charset.find(';');
    if (end != std::string::npos) charset = charset.substr(0, end);
    charset.erase(std::remove(charset.begin(), charset.end(), '"'), charset.end());
    while (!charset.empty() && charset.back() == ' ') charset.pop_back();
    return charset;
  }
  return "";
}

class JobStream {
 public:
  // Looks up the stream buffer for `id`, creating one on first access.
  static std::shared_ptr<JobStream> Get(int64_t id) {
    std::lock_guard<std::mutex> lock(registry_mutex());
    auto& slot = registry()[id];
    if (!slot) slot = std::make_shared<JobStream>();
    return slot;
  }

  // Removes the stream from the registry after completion, failure, or cancellation.
  // Any late data arriving afterward would only occur if Java violated its contract by
  // writing after completion (which the Java side already guards against).
  static void Drop(int64_t id) {
    std::lock_guard<std::mutex> lock(registry_mutex());
    registry().erase(id);
  }

  void Append(const std::vector<uint8_t>& data) {
    CefRefPtr<CefResourceReadCallback> callback;
    int delivered = 0;
    {
      std::lock_guard<std::mutex> lock(mutex_);
      if (cancelled_ || ended_ || data.empty()) return;
      buffer_.insert(buffer_.end(), data.begin(), data.end());
      if (pending_callback_) {
        delivered = TakeLocked(pending_out_, pending_size_);
        callback = pending_callback_;
        pending_callback_ = nullptr;
      }
    }
    if (callback) callback->Continue(delivered);
  }

  void End(bool ok) {
    CefRefPtr<CefResourceReadCallback> callback;
    {
      std::lock_guard<std::mutex> lock(mutex_);
      if (ended_) return;
      ended_ = true;
      ok_ = ok;
      if (pending_callback_) {
        callback = pending_callback_;
        pending_callback_ = nullptr;
      }
    }
    // A pending callback only exists when the buffer was already drained, so finish immediately:
    // 0 signals EOF and a negative value signals failure.
    if (callback) callback->Continue(ok ? 0 : kErrFailed);
  }

  // CefResourceHandler::Read semantics: copy available bytes if non-empty; return false on
  // EOF/error once drained and ended; otherwise save `callback`, set `bytes_read = 0`, and
  // return true to indicate asynchronous completion.
  bool Read(void* data_out, int bytes_to_read, int& bytes_read,
            CefRefPtr<CefResourceReadCallback> callback) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (bytes_to_read <= 0) {
      bytes_read = 0;
      return false;
    }
    if (offset_ < buffer_.size()) {
      bytes_read = TakeLocked(data_out, bytes_to_read);
      return true;
    }
    if (ended_ || cancelled_) {
      bytes_read = ok_ && !cancelled_ ? 0 : kErrFailed;
      return false;
    }
    pending_out_ = data_out;
    pending_size_ = bytes_to_read;
    pending_callback_ = callback;
    bytes_read = 0;
    return true;
  }

  void Cancel() {
    std::lock_guard<std::mutex> lock(mutex_);
    cancelled_ = true;
    pending_callback_ = nullptr;
    buffer_.clear();
    offset_ = 0;
  }

 private:
  // net::ERR_FAILED
  static constexpr int kErrFailed = -2;

  int TakeLocked(void* out, int size) {
    size_t count = std::min(buffer_.size() - offset_, size_t(size));
    memcpy(out, buffer_.data() + offset_, count);
    offset_ += count;
    if (offset_ == buffer_.size()) {
      buffer_.clear();
      offset_ = 0;
    }
    return int(count);
  }

  static std::mutex& registry_mutex() {
    static std::mutex mutex;
    return mutex;
  }
  static std::map<int64_t, std::shared_ptr<JobStream>>& registry() {
    static std::map<int64_t, std::shared_ptr<JobStream>> streams;
    return streams;
  }

  std::mutex mutex_;
  std::vector<uint8_t> buffer_;
  size_t offset_ = 0;
  bool ended_ = false;
  bool ok_ = true;
  bool cancelled_ = false;
  void* pending_out_ = nullptr;
  int pending_size_ = 0;
  CefRefPtr<CefResourceReadCallback> pending_callback_;
};

}  // namespace vlx

#endif  // VLXHOST_JOB_STREAM_H_
