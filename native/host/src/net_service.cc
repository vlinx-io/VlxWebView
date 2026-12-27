#include "net_service.h"

#include <filesystem>

#include <algorithm>
#include <cstdio>
#include <cctype>
#include <atomic>
#include <chrono>
#include <cstdlib>
#include <cstring>
#include <iterator>
#include <vector>
#include <memory>

#include "include/base/cef_bind.h"
#include "include/base/cef_callback.h"
#include "include/cef_parser.h"
#include "include/cef_request.h"
#include "include/cef_request_context.h"
#include "include/cef_response.h"
#include "include/cef_task.h"
#include "include/cef_values.h"
#include "include/wrapper/cef_closure_task.h"


#include <ctime>

#include "platform.h"
#include "protocol.h"

namespace vlx {

// Maximum response body size for full-response rewriting. Single control-plane messages cap at 16 MB; leave headroom for headers and metadata.
static constexpr size_t kMaxRewriteBody = 12 * 1024 * 1024;

namespace {

// Basic authentication credentials require Base64 encoding. Used only here, so no external dependency is needed.
std::string Base64Encode(const std::string& input) {
  static const char kTable[] =
      "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
  std::string out;
  out.reserve((input.size() + 2) / 3 * 4);
  size_t i = 0;
  while (i + 2 < input.size()) {
    uint32_t chunk = (uint8_t(input[i]) << 16) | (uint8_t(input[i + 1]) << 8) |
                     uint8_t(input[i + 2]);
    out += kTable[(chunk >> 18) & 0x3F];
    out += kTable[(chunk >> 12) & 0x3F];
    out += kTable[(chunk >> 6) & 0x3F];
    out += kTable[chunk & 0x3F];
    i += 3;
  }
  if (i + 1 == input.size()) {
    uint32_t chunk = uint32_t(uint8_t(input[i])) << 16;
    out += kTable[(chunk >> 18) & 0x3F];
    out += kTable[(chunk >> 12) & 0x3F];
    out += "==";
  } else if (i + 2 == input.size()) {
    uint32_t chunk = (uint32_t(uint8_t(input[i])) << 16) |
                     (uint32_t(uint8_t(input[i + 1])) << 8);
    out += kTable[(chunk >> 18) & 0x3F];
    out += kTable[(chunk >> 12) & 0x3F];
    out += kTable[(chunk >> 6) & 0x3F];
    out += "=";
  }
  return out;
}

// Extracts the authentication scheme and realm from a challenge header such as 'Basic realm="xxx"'.
void ParseChallenge(const std::string& header, std::string* scheme, std::string* realm) {
  size_t space = header.find(' ');
  *scheme = space == std::string::npos ? header : header.substr(0, space);
  *realm = "";
  size_t at = header.find("realm=");
  if (at == std::string::npos) {
    return;
  }
  size_t start = at + 6;
  if (start < header.size() && header[start] == '"') {
    size_t end = header.find('"', start + 1);
    if (end != std::string::npos) {
      *realm = header.substr(start + 1, end - start - 1);
    }
  } else {
    size_t end = header.find_first_of(", ", start);
    *realm = header.substr(start, end == std::string::npos ? std::string::npos : end - start);
  }
}

// Extracts host and port from a URL, falling back to the scheme's default port when omitted.
void SplitOrigin(const std::string& url, std::string* host, int* port) {
  *host = "";
  *port = 0;
  size_t scheme_end = url.find("://");
  if (scheme_end == std::string::npos) {
    return;
  }
  std::string scheme = url.substr(0, scheme_end);
  size_t start = scheme_end + 3;
  size_t end = url.find_first_of("/?#", start);
  std::string authority = url.substr(start, end == std::string::npos ? std::string::npos
                                                                     : end - start);
  size_t at = authority.rfind('@');
  if (at != std::string::npos) {
    authority = authority.substr(at + 1);
  }
  size_t colon = authority.rfind(':');
  if (colon != std::string::npos && authority.find(']', colon) == std::string::npos) {
    *host = authority.substr(0, colon);
    *port = atoi(authority.c_str() + colon + 1);
  } else {
    *host = authority;
    *port = scheme == "https" ? 443 : 80;
  }
}

std::string OriginKey(bool is_proxy, const std::string& host, int port) {
  return std::string(is_proxy ? "P|" : "S|") + host + "|" + std::to_string(port);
}

bool EqualsIgnoreCase(const std::string& left, const std::string& right) {
  if (left.size() != right.size()) {
    return false;
  }
  for (size_t i = 0; i < left.size(); i++) {
    if (tolower(uint8_t(left[i])) != tolower(uint8_t(right[i]))) {
      return false;
    }
  }
  return true;
}

// Concatenates byte segments from a request's upload body. CEF represents upload data as a list
// of elements (either byte buffers or file references); file elements are skipped here.
std::vector<uint8_t> ReadUploadData(CefRefPtr<CefRequest> request) {
  std::vector<uint8_t> out;
  CefRefPtr<CefPostData> post_data = request->GetPostData();
  if (!post_data) {
    return out;
  }
  CefPostData::ElementVector elements;
  post_data->GetElements(elements);
  for (const CefRefPtr<CefPostDataElement>& element : elements) {
    if (element->GetType() != PDE_TYPE_BYTES) {
      continue;
    }
    size_t size = element->GetBytesCount();
    if (size == 0) {
      continue;
    }
    size_t offset = out.size();
    out.resize(offset + size);
    element->GetBytes(size, out.data() + offset);
  }
  return out;
}

// Computes total upload body size in bytes: byte elements by length, file elements by file size.
// CEF does not report bytes actually sent on the wire, so we sum the upload payload (excluding headers).
int64_t UploadSize(CefRefPtr<CefRequest> request) {
  int64_t total = 0;
  CefRefPtr<CefPostData> post_data = request->GetPostData();
  if (!post_data) {
    return 0;
  }
  CefPostData::ElementVector elements;
  post_data->GetElements(elements);
  for (const CefRefPtr<CefPostDataElement>& element : elements) {
    if (element->GetType() == PDE_TYPE_BYTES) {
      total += int64_t(element->GetBytesCount());
    } else if (element->GetType() == PDE_TYPE_FILE) {
      std::error_code ec;
      const auto size = std::filesystem::file_size(
          std::filesystem::path(element->GetFile().ToWString()), ec);
      if (!ec) {
        total += int64_t(size);
      }
    }
  }
  return total;
}

// Serializes basic request metadata. Shared between observation events and interception so the Java side uses a single parser.
void WriteRequest(BodyWriter& writer,
                  CefRefPtr<CefRequest> request,
                  const std::string& initiator,
                  bool is_navigation,
                  bool is_download) {
  CefRequest::HeaderMap headers;
  request->GetHeaderMap(headers);
  writer.I64(int64_t(request->GetIdentifier()))
      .Str(request->GetURL().ToString())
      .Str(request->GetMethod().ToString())
      .Str(initiator)
      .I32(int32_t(request->GetResourceType()))
      .U8(is_navigation ? 1 : 0)
      .U8(is_download ? 1 : 0);
  writer.I32(int32_t(headers.size()));
  for (const auto& header : headers) {
    writer.Str(header.first.ToString()).Str(header.second.ToString());
  }
  writer.Bytes(ReadUploadData(request));
}

void WriteResponse(BodyWriter& writer, CefRefPtr<CefResponse> response) {
  if (!response) {
    writer.I32(0).Str("").Str("").Str("").I32(0);
    return;
  }
  CefResponse::HeaderMap headers;
  response->GetHeaderMap(headers);
  writer.I32(response->GetStatus())
      .Str(response->GetStatusText().ToString())
      .Str(response->GetMimeType().ToString())
      .Str(response->GetCharset().ToString());
  writer.I32(int32_t(headers.size()));
  for (const auto& header : headers) {
    writer.Str(header.first.ToString()).Str(header.second.ToString());
  }
}

// cef_basetime_t stores microseconds **since 1601-01-01** (Chromium's base::Time, using the
// Windows epoch), not the Unix epoch. The fixed offset is 11,644,473,600 seconds.
// Mixing up the two produces a subtle bug: setting a cookie with an expiration time appears to
// succeed, yet the cookie vanishes immediately because a 1970 millisecond timestamp interpreted
// as 1601 microseconds lands in the year 1655 (already expired).
constexpr int64_t kWindowsToUnixEpochMillis = 11644473600000LL;

int64_t BaseTimeToMillis(const cef_basetime_t& value) {
  return int64_t(value.val / 1000) - kWindowsToUnixEpochMillis;
}

std::vector<uint8_t> BinaryBytes(CefRefPtr<CefBinaryValue> value) {
  std::vector<uint8_t> bytes;
  if (value) {
    bytes.resize(value->GetSize());
    if (!bytes.empty()) {
      value->GetData(bytes.data(), bytes.size(), 0);
    }
  }
  return bytes;
}

// Serializes human-readable certificate fields along with the raw DER bytes for custom parsing on the Java side.
void WriteCertificate(BodyWriter& writer, CefRefPtr<CefX509Certificate> certificate) {
  if (!certificate) {
    writer.U8(0);
    return;
  }
  writer.U8(1);
  CefRefPtr<CefX509CertPrincipal> subject = certificate->GetSubject();
  CefRefPtr<CefX509CertPrincipal> issuer = certificate->GetIssuer();
  writer.Str(subject ? subject->GetDisplayName().ToString() : "")
      .Str(subject ? subject->GetCommonName().ToString() : "")
      .Str(issuer ? issuer->GetDisplayName().ToString() : "");
  // Validity timestamps are also reported in milliseconds since the Unix epoch, matching cookies.
  writer.I64(int64_t(certificate->GetValidStart().val / 1000) - kWindowsToUnixEpochMillis)
      .I64(int64_t(certificate->GetValidExpiry().val / 1000) - kWindowsToUnixEpochMillis);
  CefRefPtr<CefBinaryValue> der = certificate->GetDEREncoded();
  writer.Bytes(BinaryBytes(der));
  // Intermediate certificate chain: send raw DER bytes only; Java decodes display fields on demand.
  CefX509Certificate::IssuerChainBinaryList chain;
  certificate->GetDEREncodedIssuerChain(chain);
  writer.I32(int32_t(chain.size()));
  for (const CefRefPtr<CefBinaryValue>& item : chain) {
    writer.Bytes(BinaryBytes(item));
  }
}

// Sends a count reply: 1 on successful SetCookie, number of deleted cookies on delete, 0 on flush.
void ReplyCount(ControlChannel* channel, uint32_t request_id, int count) {
  Message message;
  message.type = msg::kCookieCount;
  message.request_id = request_id;
  message.body = BodyWriter().I32(count).Take();
  channel->Send(message);
}

// Cookie-collecting visitor. CEF feeds cookies one by one on the UI thread, and we send the
// entire batch back to Java **from the destructor** -- CEF provides no completion callback, so
// dropping the last reference signals completion. This also handles the case where cookie
// iteration cannot start at all: CEF never retains the visitor, so leaving scope immediately
// replies with an empty list instead of leaving Java waiting forever.
class CookieCollector : public CefCookieVisitor {
 public:
  CookieCollector(ControlChannel* channel, uint32_t request_id)
      : channel_(channel), request_id_(request_id) {}

  ~CookieCollector() override {
    BodyWriter writer;
    writer.I32(int32_t(rows_.size()));
    for (const Row& row : rows_) {
      writer.Str(row.name)
          .Str(row.value)
          .Str(row.domain)
          .Str(row.path)
          .U8(row.secure ? 1 : 0)
          .U8(row.http_only ? 1 : 0)
          .I64(row.creation)
          .I64(row.last_access)
          .U8(row.has_expires ? 1 : 0)
          .I64(row.expires)
          .I32(row.same_site)
          .I32(row.priority);
    }
    Message message;
    message.type = msg::kCookieListResult;
    message.request_id = request_id_;
    message.body = writer.Take();
    channel_->Send(message);
  }

  bool Visit(const CefCookie& cookie, int count, int total, bool& delete_cookie) override {
    Row row;
    row.name = CefString(&cookie.name).ToString();
    row.value = CefString(&cookie.value).ToString();
    row.domain = CefString(&cookie.domain).ToString();
    row.path = CefString(&cookie.path).ToString();
    row.secure = cookie.secure != 0;
    row.http_only = cookie.httponly != 0;
    row.creation = BaseTimeToMillis(cookie.creation);
    row.last_access = BaseTimeToMillis(cookie.last_access);
    row.has_expires = cookie.has_expires != 0;
    row.expires = row.has_expires ? BaseTimeToMillis(cookie.expires) : 0;
    row.same_site = int(cookie.same_site);
    row.priority = int(cookie.priority);
    rows_.push_back(std::move(row));
    return true;
  }

 private:
  struct Row {
    std::string name, value, domain, path;
    bool secure = false, http_only = false, has_expires = false;
    int64_t creation = 0, last_access = 0, expires = 0;
    int same_site = 0, priority = 0;
  };

  ControlChannel* const channel_;
  const uint32_t request_id_;
  std::vector<Row> rows_;

  IMPLEMENT_REFCOUNTING(CookieCollector);
};

// Conditional cookie-deleting visitor. Like CookieCollector, replies with the deleted count from its destructor.
class CookieDeleter : public CefCookieVisitor {
 public:
  CookieDeleter(ControlChannel* channel, uint32_t request_id, NetService::CookieFilter filter)
      : channel_(channel), request_id_(request_id), filter_(std::move(filter)) {}

  ~CookieDeleter() override { ReplyCount(channel_, request_id_, deleted_); }

  bool Visit(const CefCookie& cookie, int count, int total, bool& delete_cookie) override {
    if (Matches(cookie)) {
      delete_cookie = true;
      deleted_++;
    }
    return true;
  }

 private:
  static std::string StripDot(std::string domain) {
    return !domain.empty() && domain[0] == '.' ? domain.substr(1) : domain;
  }

  bool Matches(const CefCookie& cookie) const {
    if (filter_.mode == 1) {
      return CefString(&cookie.name).ToString() == filter_.name &&
             CefString(&cookie.path).ToString() == filter_.path &&
             StripDot(CefString(&cookie.domain).ToString()) == StripDot(filter_.domain);
    }
    if (filter_.mode == 2) {
      // cef_basetime_t is in microseconds since the 1601 epoch.
      const int64_t created = cookie.creation.val - kWindowsToUnixEpochMillis * 1000;
      return created >= filter_.start_micros && created < filter_.end_micros;
    }
    return false;
  }

  ControlChannel* const channel_;
  const uint32_t request_id_;
  const NetService::CookieFilter filter_;
  int deleted_ = 0;

  IMPLEMENT_REFCOUNTING(CookieDeleter);
};

class SetCookieDone : public CefSetCookieCallback {
 public:
  SetCookieDone(ControlChannel* channel, uint32_t request_id)
      : channel_(channel), request_id_(request_id) {}
  void OnComplete(bool success) override { ReplyCount(channel_, request_id_, success ? 1 : 0); }

 private:
  ControlChannel* const channel_;
  const uint32_t request_id_;
  IMPLEMENT_REFCOUNTING(SetCookieDone);
};

class DeleteCookiesDone : public CefDeleteCookiesCallback {
 public:
  DeleteCookiesDone(ControlChannel* channel, uint32_t request_id)
      : channel_(channel), request_id_(request_id) {}
  void OnComplete(int num_deleted) override { ReplyCount(channel_, request_id_, num_deleted); }

 private:
  ControlChannel* const channel_;
  const uint32_t request_id_;
  IMPLEMENT_REFCOUNTING(DeleteCookiesDone);
};

class FlushDone : public CefCompletionCallback {
 public:
  FlushDone(ControlChannel* channel, uint32_t request_id)
      : channel_(channel), request_id_(request_id) {}
  void OnComplete() override { ReplyCount(channel_, request_id_, 0); }

 private:
  ControlChannel* const channel_;
  const uint32_t request_id_;
  IMPLEMENT_REFCOUNTING(FlushDone);
};

}  // namespace

// Wildcard matcher supporting '*' only: splits the pattern on '*' and matches segments
// sequentially in url. Patterns without a leading '*' anchor at the start; patterns without
// a trailing '*' anchor at the end.
bool MatchUrlPattern(const std::string& pattern, const std::string& url) {
  if (pattern.empty() || pattern == "*") {
    return true;
  }
  size_t pos = 0;
  size_t segment_start = 0;
  bool anchored_start = pattern[0] != '*';
  bool first_segment = true;
  while (true) {
    size_t star = pattern.find('*', segment_start);
    std::string segment = pattern.substr(
        segment_start, star == std::string::npos ? std::string::npos : star - segment_start);
    if (!segment.empty()) {
      size_t found = url.find(segment, pos);
      if (found == std::string::npos) {
        return false;
      }
      if (first_segment && anchored_start && found != 0) {
        return false;
      }
      pos = found + segment.size();
      first_segment = false;
    }
    if (star == std::string::npos) {
      // Pattern does not end with '*': the final segment must land at the very end of url.
      return segment.empty() || pos == url.size();
    }
    segment_start = star + 1;
  }
}

bool MatchAny(const std::vector<std::string>& patterns, const std::string& url) {
  for (const std::string& pattern : patterns) {
    if (MatchUrlPattern(pattern, url)) {
      return true;
    }
  }
  return false;
}

// ------------------------------------------------------------------ BodyFilter

BodyFilter::BodyFilter(NetService* service,
                       int64_t request_id,
                       std::string url,
                       std::vector<NetConfig::ReplaceRule> rules,
                       bool observe_bytes)
    : service_(service),
      request_id_(request_id),
      url_(std::move(url)),
      rules_(std::move(rules)),
      observe_bytes_(observe_bytes),
      max_search_len_([this] {
        size_t longest = 0;
        for (const NetConfig::ReplaceRule& rule : rules_) {
          longest = std::max(longest, rule.search.size());
        }
        return longest;
      }()) {}

void BodyFilter::Consume(const uint8_t* data, size_t size, bool final_chunk) {
  if (data != nullptr && size > 0) {
    pending_.insert(pending_.end(), data, data + size);
  }
  if (rules_.empty() || max_search_len_ == 0) {
    out_.insert(out_.end(), pending_.begin(), pending_.end());
    pending_.clear();
    return;
  }

  // Unless this is the final chunk, hold back the trailing max_search_len_ - 1 bytes: a search
  // token might straddle the boundary between this chunk and the next, and emitting those bytes
  // early would make replacement impossible.
  size_t limit;
  if (final_chunk) {
    limit = pending_.size();
  } else if (pending_.size() + 1 > max_search_len_) {
    limit = pending_.size() + 1 - max_search_len_;
  } else {
    limit = 0;
  }

  size_t scan = 0;
  while (scan < limit) {
    bool matched = false;
    for (const NetConfig::ReplaceRule& rule : rules_) {
      if (rule.search.empty() || scan + rule.search.size() > pending_.size()) {
        continue;
      }
      if (memcmp(pending_.data() + scan, rule.search.data(), rule.search.size()) == 0) {
        out_.insert(out_.end(), rule.replacement.begin(), rule.replacement.end());
        scan += rule.search.size();
        matched = true;
        break;   // Rules are evaluated in declaration order; first match wins
      }
    }
    if (!matched) {
      out_.push_back(pending_[scan]);
      ++scan;
    }
  }
  pending_.erase(pending_.begin(), pending_.begin() + scan);
}

CefResponseFilter::FilterStatus BodyFilter::Filter(void* data_in,
                                                   size_t data_in_size,
                                                   size_t& data_in_read,
                                                   void* data_out,
                                                   size_t data_out_size,
                                                   size_t& data_out_written) {
  // Always consume the entire input chunk. Because replacements can change output length,
  // buffering into out_ and draining at CEF's pace is much simpler than incremental read/write
  // and never drops bytes when the output buffer is small.
  data_in_read = data_in_size;
  if (data_in_size > 0 && data_in != nullptr) {
    const uint8_t* bytes = static_cast<const uint8_t*>(data_in);
    if (observe_bytes_) {
      service_->SendBodyChunk(request_id_, url_, bytes, data_in_size, false);
    }
    Consume(bytes, data_in_size, false);
  } else if (!input_done_) {
    // Empty input signals end-of-response; flush any held-back tail.
    input_done_ = true;
    Consume(nullptr, 0, true);
    if (observe_bytes_) {
      service_->SendBodyChunk(request_id_, url_, nullptr, 0, true);
    }
  }

  size_t available = out_.size() - out_offset_;
  size_t count = std::min(available, data_out_size);
  if (count > 0) {
    memcpy(data_out, out_.data() + out_offset_, count);
    out_offset_ += count;
  }
  data_out_written = count;

  if (out_offset_ < out_.size()) {
    return RESPONSE_FILTER_NEED_MORE_DATA;   // More buffered output remains; wait for CEF's next pull
  }
  out_.clear();
  out_offset_ = 0;
  // Done only once input has finished and nothing remains buffered.
  return input_done_ && pending_.empty() ? RESPONSE_FILTER_DONE
                                         : RESPONSE_FILTER_NEED_MORE_DATA;
}

// ------------------------------------------------------------------ NetRequestHandler

NetRequestHandler::NetRequestHandler(NetService* service, NetConfig config)
    : service_(service), config_(std::move(config)) {}

NetRequestHandler::NetRequestHandler(
    NetService* service, NetConfig config,
    std::vector<std::pair<std::string, std::string>> extra_headers)
    : service_(service), config_(std::move(config)), extra_headers_(std::move(extra_headers)) {}

CefResourceRequestHandler::ReturnValue NetRequestHandler::OnBeforeResourceLoad(
    CefRefPtr<CefBrowser> browser,
    CefRefPtr<CefFrame> frame,
    CefRefPtr<CefRequest> request,
    CefRefPtr<CefCallback> callback) {
  if (!extra_headers_.empty() && !request->IsReadOnly()) {
    for (const auto& header : extra_headers_) {
      request->SetHeaderByName(header.first, header.second, true);
    }
  }
  if (config_.observe_mask & kObserveStarted) {
    BodyWriter writer;
    WriteRequest(writer, request, "", false, false);
    service_->channel()->SendEvent(msg::kNetRequestStarted, writer.Take());
  }

  // If credentials were already resolved for this origin, attach Authorization proactively to avoid a 401 round-trip.
  if (service_->has_auth_handler() && request->GetHeaderByName("Authorization").empty()) {
    std::string host;
    int port = 0;
    SplitOrigin(request->GetURL().ToString(), &host, &port);
    std::string user;
    std::string password;
    if (service_->LookupOrigin(false, host, port, &user, &password) && !request->IsReadOnly()) {
      request->SetHeaderByName("Authorization",
                               "Basic " + Base64Encode(user + ":" + password), true);
    }
  }

  if (!MatchAny(config_.intercept_patterns, request->GetURL().ToString())) {
    return RV_CONTINUE;
  }

  // Core of asynchronous interception: return RV_CONTINUE_ASYNC immediately while CEF parks
  // the request without blocking the IO thread. Once Java replies (however long it takes),
  // we invoke Continue() or Cancel().
  int64_t id = service_->RegisterIntercept(this);
  {
    std::lock_guard<std::mutex> lock(mutex_);
    if (decided_) {
      // Reply arrived even before we finished registering; guard against any ordering assumptions.
      return RV_CONTINUE;
    }
    callback_ = callback;
    request_ = request;
    intercept_id_ = id;
  }
  BodyWriter writer;
  writer.I64(id);
  WriteRequest(writer, request, "", false, false);
  service_->channel()->SendEvent(msg::kNetIntercept, writer.Take());
  return RV_CONTINUE_ASYNC;
}

CefRefPtr<CefResourceHandler> NetRequestHandler::GetResourceHandler(
    CefRefPtr<CefBrowser> browser,
    CefRefPtr<CefFrame> frame,
    CefRefPtr<CefRequest> request) {
  std::unique_ptr<InterceptDecision> canned;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    canned = std::move(canned_);
  }
  if (canned) {
    return new CannedResourceHandler(std::move(*canned));
  }
  if (MatchAny(config_.rewrite_patterns, request->GetURL().ToString())) {
    return new RewriteResourceHandler(service_, request);
  }
  return nullptr;   // Not intercepted; fall back to default network loading
}

void NetRequestHandler::Deliver(InterceptDecision decision) {
  // Invoked on the control-channel reader thread. Always hop back to the IO thread before touching CEF objects.
  CefPostTask(TID_IO, base::BindOnce(&NetRequestHandler::ApplyOnIoThread,
                                     CefRefPtr<NetRequestHandler>(this), std::move(decision)));
}

void NetRequestHandler::ApplyOnIoThread(InterceptDecision decision) {
  CefRefPtr<CefCallback> callback;
  CefRefPtr<CefRequest> request;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    if (decided_) {
      return;
    }
    decided_ = true;
    callback = callback_;
    request = request_;
    callback_ = nullptr;
    if (decision.action == InterceptDecision::Action::kRespond) {
      canned_ = std::make_unique<InterceptDecision>(decision);
    }
  }
  if (!callback) {
    return;   // Request is already gone
  }

  if (decision.action == InterceptDecision::Action::kCancel) {
    // JxBrowser's network callbacks only offer redirect, proceed, and intercept, whereas we also support explicit cancellation.
    callback->Cancel();
    return;
  }

  if (decision.action == InterceptDecision::Action::kProceed && decision.has_override &&
      request) {
    if (request->IsReadOnly()) {
      fprintf(stderr, "[vlxhost] Request is read-only; override ignored: %s\n",
              request->GetURL().ToString().c_str());
    } else {
      if (!decision.url.empty()) {
        // Mutating the URL triggers a redirect handled natively by CEF.
        request->SetURL(decision.url);
      }
      if (!decision.method.empty()) {
        request->SetMethod(decision.method);
      }
      if (!decision.set_headers.empty() || !decision.remove_headers.empty()) {
        CefRequest::HeaderMap headers;
        request->GetHeaderMap(headers);
        for (const std::string& name : decision.remove_headers) {
          for (auto it = headers.begin(); it != headers.end();) {
            it = EqualsIgnoreCase(it->first.ToString(), name) ? headers.erase(it)
                                                              : std::next(it);
          }
        }
        for (const HeaderPair& header : decision.set_headers) {
          for (auto it = headers.begin(); it != headers.end();) {
            it = EqualsIgnoreCase(it->first.ToString(), header.first) ? headers.erase(it)
                                                                     : std::next(it);
          }
          headers.insert(std::make_pair(CefString(header.first), CefString(header.second)));
        }
        request->SetHeaderMap(headers);
      }
      if (decision.has_upload) {
        CefRefPtr<CefPostData> post_data = CefPostData::Create();
        if (!decision.upload.empty()) {
          CefRefPtr<CefPostDataElement> element = CefPostDataElement::Create();
          element->SetToBytes(decision.upload.size(), decision.upload.data());
          post_data->AddElement(element);
        }
        request->SetPostData(post_data);
      }
    }
  }
  callback->Continue();
}

void NetRequestHandler::OnResourceRedirect(CefRefPtr<CefBrowser> browser,
                                           CefRefPtr<CefFrame> frame,
                                           CefRefPtr<CefRequest> request,
                                           CefRefPtr<CefResponse> response,
                                           CefString& new_url) {
  if (!(config_.observe_mask & kObserveRedirect)) {
    return;
  }
  BodyWriter writer;
  writer.I64(int64_t(request->GetIdentifier()))
      .Str(request->GetURL().ToString())
      .Str(new_url.ToString());
  WriteResponse(writer, response);
  service_->channel()->SendEvent(msg::kNetRequestRedirected, writer.Take());
}

bool NetRequestHandler::OnResourceResponse(CefRefPtr<CefBrowser> browser,
                                           CefRefPtr<CefFrame> frame,
                                           CefRefPtr<CefRequest> request,
                                           CefRefPtr<CefResponse> response) {
  if (config_.observe_mask & kObserveResponse) {
    BodyWriter writer;
    writer.I64(int64_t(request->GetIdentifier())).Str(request->GetURL().ToString());
    WriteResponse(writer, response);
    service_->channel()->SendEvent(msg::kNetResponseStarted, writer.Take());
  }
  return MaybeAuthenticate(request, response);
}

// HTTP authentication is handled here rather than in CefRequestHandler::GetAuthCredentials,
// because that callback is never invoked in windowless mode. Instead, CEF allows modifying
// the request inside OnResourceResponse and returning true to resend the modified request.
//
// Supports Basic authentication only. Digest and NTLM require multi-round challenge-response
// handshakes that cannot be satisfied by injecting a single header.
bool NetRequestHandler::MaybeAuthenticate(CefRefPtr<CefRequest> request,
                                          CefRefPtr<CefResponse> response) {
  if (!response || !service_->has_auth_handler()) {
    return false;
  }
  const int status = response->GetStatus();
  const bool is_proxy = status == 407;
  if (status != 401 && status != 407) {
    return false;
  }
  const std::string header =
      response->GetHeaderByName(is_proxy ? "Proxy-Authenticate" : "WWW-Authenticate")
          .ToString();
  if (header.empty()) {
    return false;
  }
  std::string scheme;
  std::string realm;
  ParseChallenge(header, &scheme, &realm);
  if (!EqualsIgnoreCase(scheme, "Basic")) {
    return false;   // Digest and NTLM cannot be handled on this path; let the 401 surface as-is
  }
  // Retry a given request at most once; otherwise wrong credentials would cause an infinite 401 retry loop.
  if (!service_->MarkRetried(int64_t(request->GetIdentifier()))) {
    return false;
  }

  const std::string url = request->GetURL().ToString();
  std::string host;
  int port = 0;
  SplitOrigin(url, &host, &port);

  std::string user;
  std::string password;
  if (!service_->ResolveCredentials(is_proxy, url, host, port, realm, scheme, &user,
                                    &password)) {
    return false;
  }
  if (is_proxy) {
    // Proxy authentication stops here: injecting Proxy-Authorization onto the request does not
    // work because Chromium's network stack treats that header as internally managed and strips
    // it before transmission. We still notify Java of the challenge so callers know what happened,
    // without triggering a futile retry.
    static bool warned = false;
    if (!warned) {
      warned = true;
      fprintf(stderr,
              "[vlxhost] Proxy requested authentication, which is unsupported on this path because Chromium strips custom "
              "Proxy-Authorization headers\n");
    }
    return false;
  }
  if (request->IsReadOnly()) {
    fprintf(stderr, "[vlxhost] Request is read-only during authentication; cannot attach credentials: %s\n", url.c_str());
    return false;
  }
  request->SetHeaderByName("Authorization", "Basic " + Base64Encode(user + ":" + password),
                           true);
  return true;   // Ask CEF to resend the modified request
}

CefRefPtr<CefResponseFilter> NetRequestHandler::GetResourceResponseFilter(
    CefRefPtr<CefBrowser> browser,
    CefRefPtr<CefFrame> frame,
    CefRefPtr<CefRequest> request,
    CefRefPtr<CefResponse> response) {
  const std::string url = request->GetURL().ToString();
  const bool observe = MatchAny(config_.body_patterns, url);
  std::vector<NetConfig::ReplaceRule> rules;
  for (const NetConfig::ReplaceRule& rule : config_.replace_rules) {
    if (MatchUrlPattern(rule.pattern, url)) {
      rules.push_back(rule);
    }
  }
  if (!observe && rules.empty()) {
    return nullptr;   // Neither observing nor replacing; skip installing a filter for zero overhead
  }
  return new BodyFilter(service_, int64_t(request->GetIdentifier()), url, std::move(rules),
                        observe);
}

// Reports an external-application launch request from the page to Java: target URL, initiating
// frame, whether it is the main frame, initiator origin, and OS default handler name.
// Extracts the origin (scheme://host[:port]) of a URL, or an empty string if unparseable.
static std::string ExternalOriginOf(const std::string& url) {
  CefURLParts parts;
  if (!CefParseURL(url, parts)) {
    return std::string();
  }
  const std::string scheme = CefString(&parts.scheme).ToString();
  const std::string host = CefString(&parts.host).ToString();
  const std::string port = CefString(&parts.port).ToString();
  if (scheme.empty() || host.empty()) {
    return std::string();
  }
  return scheme + "://" + host + (port.empty() ? std::string() : ":" + port);
}

static void SendExternalAppRequest(ControlChannel* channel, CefRefPtr<CefFrame> frame, CefRefPtr<CefRequest> request) {
  const std::string url = request ? request->GetURL().ToString() : std::string();
  BodyWriter writer;
  writer.Str(url)
      .Str(frame ? frame->GetIdentifier().ToString() : std::string())
      .U8(frame && frame->IsMain() ? 1 : 0)
      .Str(frame ? ExternalOriginOf(frame->GetURL().ToString()) : std::string())
      .Str(ExternalAppName(url));
  channel->SendEvent(msg::kExternalApp, writer.Take());
}

// The page attempted to open a scheme unknown to the browser (e.g., mailto: or a custom protocol).
// CEF requires an immediate synchronous answer on whether to hand off to the OS and cannot wait
// for Java, so we always deny inline execution and report the event upward; if Java decides to
// proceed, it triggers OS launch via BROWSER_OP #10.
void NetRequestHandler::OnProtocolExecution(CefRefPtr<CefBrowser> browser,
                                            CefRefPtr<CefFrame> frame,
                                            CefRefPtr<CefRequest> request,
                                            bool& allow_os_execution) {
  allow_os_execution = false;
  SendExternalAppRequest(service_->channel(), frame, request);
}

void NetRequestHandler::OnResourceLoadComplete(CefRefPtr<CefBrowser> browser,
                                               CefRefPtr<CefFrame> frame,
                                               CefRefPtr<CefRequest> request,
                                               CefRefPtr<CefResponse> response,
                                               URLRequestStatus status,
                                               int64_t received_content_length) {
  if (!(config_.observe_mask & kObserveCompleted)) {
    return;
  }
  BodyWriter writer;
  writer.I64(int64_t(request->GetIdentifier()))
      .Str(request->GetURL().ToString())
      .I32(int32_t(status))
      .I64(received_content_length)
      .I64(UploadSize(request));
  WriteResponse(writer, response);
  // Trailing field: Chromium network error code (net_error_list.h), or 0 on success.
  writer.I32(response ? int32_t(response->GetError()) : 0);
  service_->channel()->SendEvent(msg::kNetRequestCompleted, writer.Take());
}

// ------------------------------------------------------------------ NetService

NetConfig NetService::config() {
  std::lock_guard<std::mutex> lock(mutex_);
  return config_;
}

void NetService::SetConfig(NetConfig config) {
  std::lock_guard<std::mutex> lock(mutex_);
  config_ = std::move(config);
}

namespace {

// Minimal handler used when no network subscriptions are active: only forwards external-protocol
// requests and leaves everything else untouched.
class ExternalProtocolOnlyHandler : public CefResourceRequestHandler {
 public:
  explicit ExternalProtocolOnlyHandler(NetService* service) : service_(service) {}

  void OnProtocolExecution(CefRefPtr<CefBrowser> browser,
                           CefRefPtr<CefFrame> frame,
                           CefRefPtr<CefRequest> request,
                           bool& allow_os_execution) override {
    allow_os_execution = false;
    SendExternalAppRequest(service_->channel(), frame, request);
  }

 private:
  NetService* const service_;
  IMPLEMENT_REFCOUNTING(ExternalProtocolOnlyHandler);
};

}  // namespace

CefRefPtr<CefResourceRequestHandler> NetService::CreateRequestHandler(
    std::vector<std::pair<std::string, std::string>> extra_headers) {
  if (extra_headers.empty()) return CreateRequestHandler();
  NetConfig snapshot;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    snapshot = config_;
  }
  return new NetRequestHandler(this, std::move(snapshot), std::move(extra_headers));
}

CefRefPtr<CefResourceRequestHandler> NetService::CreateRequestHandler() {
  NetConfig snapshot;
  bool need_auth;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    snapshot = config_;
    need_auth = has_auth_handler_;
  }
  // Return no full handler when nothing needs attention: when Java has no active network
  // subscriptions, we stay off the hot network path without extra per-request allocations.
  //
  // Having an auth handler counts as active work because 401 retries happen inside
  // OnResourceResponse, which requires NetRequestHandler.
  if (snapshot.observe_mask == 0 && snapshot.body_patterns.empty() &&
      snapshot.intercept_patterns.empty() && snapshot.replace_rules.empty() &&
      snapshot.rewrite_patterns.empty() && !need_auth && !cookie_filter_get_ && !cookie_filter_set_) {
    // Even with zero subscriptions, keep a minimal handler so external-protocol launches (such
    // as mailto:) still reach OnProtocolExecution. It overrides only one virtual method, so overhead is negligible.
    return new ExternalProtocolOnlyHandler(this);
  }
  return new NetRequestHandler(this, std::move(snapshot));
}

int64_t NetService::RegisterIntercept(CefRefPtr<NetRequestHandler> handler) {
  std::lock_guard<std::mutex> lock(mutex_);
  int64_t id = next_intercept_id_++;
  pending_intercepts_[id] = handler;
  return id;
}

void NetService::ForgetIntercept(int64_t id) {
  std::lock_guard<std::mutex> lock(mutex_);
  pending_intercepts_.erase(id);
}

int64_t NetService::RegisterRewrite(CefRefPtr<RewriteResourceHandler> handler) {
  std::lock_guard<std::mutex> lock(mutex_);
  int64_t id = next_rewrite_id_++;
  pending_rewrites_[id] = handler;
  return id;
}

void NetService::ForgetRewrite(int64_t id) {
  std::lock_guard<std::mutex> lock(mutex_);
  pending_rewrites_.erase(id);
}

void NetService::DeliverRewrite(int64_t rewrite_id, RewriteDecision decision) {
  CefRefPtr<RewriteResourceHandler> handler;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    auto found = pending_rewrites_.find(rewrite_id);
    if (found == pending_rewrites_.end()) {
      return;   // Request already completed or was canceled; late reply is harmless
    }
    handler = found->second;
    pending_rewrites_.erase(found);
  }
  handler->Deliver(std::move(decision));
}

void NetService::DeliverDecision(int64_t intercept_id, InterceptDecision decision) {
  CefRefPtr<NetRequestHandler> handler;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    auto found = pending_intercepts_.find(intercept_id);
    if (found == pending_intercepts_.end()) {
      return;   // Request already completed or was canceled; late reply is harmless
    }
    handler = found->second;
    pending_intercepts_.erase(found);
  }
  handler->Deliver(std::move(decision));
}

void NetService::SendBodyChunk(int64_t request_id, const std::string& url,
                               const uint8_t* data, size_t size, bool final_chunk) {
  std::vector<uint8_t> chunk;
  if (data != nullptr && size > 0) {
    chunk.assign(data, data + size);
  }
  BodyWriter writer;
  writer.I64(request_id).Str(url).U8(final_chunk ? 1 : 0).Bytes(chunk);
  channel_->SendEvent(msg::kNetResponseBytes, writer.Take());
}

// ------------------------------------------------------------------ Proxy
//
// Chromium stores proxy configuration under the "proxy" preference as a dictionary matching
// its internal ProxyConfigDictionary schema. Must be modified on the UI thread.

void NetService::SetProxy(uint32_t request_id, int mode, std::string rules,
                          std::string bypass, std::string pac_url) {
  CefPostTask(TID_UI, base::BindOnce(&NetService::DoSetProxy, base::Unretained(this),
                                     request_id, mode, std::move(rules), std::move(bypass),
                                     std::move(pac_url)));
}

void NetService::DoSetProxy(uint32_t request_id, int mode, std::string rules,
                            std::string bypass, std::string pac_url) {
  CefRefPtr<CefRequestContext> context = request_context();
  if (!context) {
    channel_->SendError(request_id, "Request context is unavailable");
    return;
  }
  if (!context->CanSetPreference("proxy")) {
    channel_->SendError(request_id, "Preference 'proxy' cannot be modified (likely locked by command-line flags)");
    return;
  }

  CefRefPtr<CefDictionaryValue> dict = CefDictionaryValue::Create();
  switch (ProxyMode(mode)) {
    case ProxyMode::kSystem:
      dict->SetString("mode", "system");
      break;
    case ProxyMode::kDirect:
      dict->SetString("mode", "direct");
      break;
    case ProxyMode::kAutoDetect:
      dict->SetString("mode", "auto_detect");
      break;
    case ProxyMode::kFixed:
      dict->SetString("mode", "fixed_servers");
      dict->SetString("server", rules);
      if (!bypass.empty()) {
        dict->SetString("bypass_list", bypass);
      }
      break;
    case ProxyMode::kPacScript:
      dict->SetString("mode", "pac_script");
      dict->SetString("pac_url", pac_url);
      break;
    default:
      channel_->SendError(request_id, "Unknown proxy mode: " + std::to_string(mode));
      return;
  }

  CefRefPtr<CefValue> value = CefValue::Create();
  value->SetDictionary(dict);
  CefString error;
  if (!context->SetPreference("proxy", value, error)) {
    channel_->SendError(request_id, "Failed to set proxy: " + error.ToString());
    return;
  }
  channel_->SendOk(request_id);
}

// ------------------------------------------------------------------ Authentication and certificates

namespace {

// Delegates cookie access checks to NetService so it can query Java. Invoked per cookie on the IO thread.
class CookieFilter : public CefCookieAccessFilter {
 public:
  explicit CookieFilter(NetService* service) : service_(service) {}

  bool CanSendCookie(CefRefPtr<CefBrowser> browser, CefRefPtr<CefFrame> frame,
                     CefRefPtr<CefRequest> request, const CefCookie& cookie) override {
    if (!service_->cookie_filter_get()) return true;
    return service_->AskCookieAccess(false, request ? request->GetURL().ToString() : std::string(), cookie);
  }

  bool CanSaveCookie(CefRefPtr<CefBrowser> browser, CefRefPtr<CefFrame> frame,
                     CefRefPtr<CefRequest> request, CefRefPtr<CefResponse> response,
                     const CefCookie& cookie) override {
    if (!service_->cookie_filter_set()) return true;
    return service_->AskCookieAccess(true, request ? request->GetURL().ToString() : std::string(), cookie);
  }

 private:
  NetService* const service_;
  IMPLEMENT_REFCOUNTING(CookieFilter);
};

}  // namespace

CefRefPtr<CefCookieAccessFilter> NetRequestHandler::GetCookieAccessFilter(CefRefPtr<CefBrowser> browser,
                                                                          CefRefPtr<CefFrame> frame,
                                                                          CefRefPtr<CefRequest> request) {
  if (!service_->cookie_filter_get() && !service_->cookie_filter_set()) return nullptr;
  return new CookieFilter(service_);
}

void NetService::SetCookieFilter(bool get, bool set) {
  cookie_filter_get_ = get;
  cookie_filter_set_ = set;
}

bool NetService::AskCookieAccess(bool saving, const std::string& url, const CefCookie& cookie) {
  int64_t id;
  {
    std::lock_guard<std::mutex> lock(cookie_mutex_);
    id = next_cookie_id_++;
    cookie_answers_[id] = {false, true};
  }
  BodyWriter writer;
  writer.I64(id).U8(saving ? 1 : 0).Str(url)
      .Str(CefString(&cookie.name).ToString()).Str(CefString(&cookie.value).ToString())
      .Str(CefString(&cookie.domain).ToString()).Str(CefString(&cookie.path).ToString())
      .U8(cookie.secure ? 1 : 0).U8(cookie.httponly ? 1 : 0);
  channel_->SendEvent(msg::kNetCookieAccess, writer.Take());
  std::unique_lock<std::mutex> lock(cookie_mutex_);
  // Cap wait at 10 seconds (same as authentication): callbacks should return promptly, and on timeout we default to allowing access rather than stalling the IO thread.
  cookie_cv_.wait_for(lock, std::chrono::seconds(10), [&] { return cookie_answers_[id].first; });
  const bool allow = !cookie_answers_[id].first || cookie_answers_[id].second;
  cookie_answers_.erase(id);
  return allow;
}

void NetService::DeliverCookieAccess(int64_t id, bool allow) {
  std::lock_guard<std::mutex> lock(cookie_mutex_);
  auto found = cookie_answers_.find(id);
  if (found == cookie_answers_.end()) return;
  found->second = {true, allow};
  cookie_cv_.notify_all();
}

void NetService::SetHandlerFlags(bool auth, bool cert, bool client_cert) {
  {
    // Replacing an existing handler clears the auth cache since the caller likely wants new credentials.
    // Installing a handler for the first time preserves any credentials already cached by sibling browsers sharing the same profile.
    std::lock_guard<std::mutex> auth_lock(auth_mutex_);
    retried_requests_.clear();
  }
  bool replacing;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    replacing = has_auth_handler_;
  }
  if (replacing) ClearAuthCache();
  std::lock_guard<std::mutex> lock(mutex_);
  has_auth_handler_ = auth;
  has_cert_handler_ = cert;
  has_client_cert_handler_ = client_cert;
}

namespace {

// Maps request context -> credential store. Holds only a weak_ptr to AuthStore so once all
// browsers using that profile close, the store expires and stale entries are pruned on next lookup.
struct AuthStoreEntry {
  CefRefPtr<CefRequestContext> context;
  std::weak_ptr<AuthStore> store;
};
std::mutex g_auth_stores_mutex;
std::vector<AuthStoreEntry>& AuthStores() {
  static auto* stores = new std::vector<AuthStoreEntry>();
  return *stores;
}

// Removes expired stores along with their retained request contexts. Caller holds g_auth_stores_mutex.
void PruneAuthStoresLocked() {
  auto& stores = AuthStores();
  stores.erase(std::remove_if(stores.begin(), stores.end(),
                              [](const AuthStoreEntry& e) { return e.store.expired(); }),
               stores.end());
}

void PruneAuthStores() {
  std::lock_guard<std::mutex> lock(g_auth_stores_mutex);
  PruneAuthStoresLocked();
}

std::shared_ptr<AuthStore> AuthStoreFor(CefRefPtr<CefRequestContext> context) {
  std::lock_guard<std::mutex> lock(g_auth_stores_mutex);
  auto& stores = AuthStores();
  PruneAuthStoresLocked();
  for (auto& entry : stores) {
    if (entry.context->IsSame(context)) return entry.store.lock();
  }
  auto store = std::make_shared<AuthStore>();
  stores.push_back({context, store});
  return store;
}

}  // namespace

std::shared_ptr<AuthStore> NetService::auth_store() {
  std::lock_guard<std::mutex> lock(auth_mutex_);
  return auth_store_;
}

void NetService::ClearAuthCache() {
  std::shared_ptr<AuthStore> store = auth_store();
  {
    std::lock_guard<std::mutex> lock(store->mutex);
    store->by_realm.clear();
    store->by_origin.clear();
  }
  std::lock_guard<std::mutex> lock(auth_mutex_);
  retried_requests_.clear();
}

bool NetService::OnAuthChallenge(const std::string& origin, bool is_proxy,
                                 const std::string& host, int port, const std::string& realm,
                                 const std::string& scheme,
                                 CefRefPtr<CefAuthCallback> callback) {
  int64_t id;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!has_auth_handler_) {
      // No Java auth handler installed: cancel immediately (matching JxBrowser). Returning false to
      // fall back to the engine would let the Chrome runtime pop up a native login dialog on the
      // user's desktop, which nobody can answer in windowless mode.
      fprintf(stderr, "[vlxhost] No authentication handler registered; canceling auth challenge: %s\n", origin.c_str());
      callback->Cancel();
      return true;
    }
    id = next_auth_id_++;
    pending_auth_[id] = callback;
  }
  BodyWriter writer;
  writer.I64(id)
      .Str(origin)
      .U8(is_proxy ? 1 : 0)
      .Str(host)
      .I32(port)
      .Str(realm)
      .Str(scheme);
  channel_->SendEvent(msg::kNetAuth, writer.Take());
  return true;
}

bool NetService::has_auth_handler() {
  std::lock_guard<std::mutex> lock(mutex_);
  return has_auth_handler_;
}

bool NetService::MarkRetried(int64_t request_id) {
  std::lock_guard<std::mutex> lock(auth_mutex_);
  if (retried_requests_.count(request_id)) {
    return false;
  }
  // Clear in bulk if too many IDs accumulate. This set only prevents retry loops; at worst a cleared entry allows one extra retry.
  if (retried_requests_.size() > 4096) {
    retried_requests_.clear();
  }
  retried_requests_.insert(request_id);
  return true;
}

bool NetService::LookupOrigin(bool is_proxy, const std::string& host, int port,
                              std::string* user, std::string* password) {
  std::shared_ptr<AuthStore> store = auth_store();
  std::lock_guard<std::mutex> lock(store->mutex);
  auto found = store->by_origin.find(OriginKey(is_proxy, host, port));
  if (found == store->by_origin.end()) {
    return false;
  }
  *user = found->second.first;
  *password = found->second.second;
  return true;
}

bool NetService::ResolveCredentials(bool is_proxy, const std::string& origin,
                                    const std::string& host, int port,
                                    const std::string& realm, const std::string& scheme,
                                    std::string* user, std::string* password) {
  const std::string key = OriginKey(is_proxy, host, port) + "|" + realm;
  std::shared_ptr<AuthStore> store = auth_store();
  {
    std::lock_guard<std::mutex> lock(store->mutex);
    auto cached = store->by_realm.find(key);
    if (cached != store->by_realm.end()) {
      *user = cached->second.first;
      *password = cached->second.second;
      return true;
    }
  }
  int64_t id;
  {
    std::unique_lock<std::mutex> lock(auth_mutex_);
    id = next_auth_id_++;
    auth_answers_[id] = AuthAnswer();
  }

  BodyWriter writer;
  writer.I64(id)
      .Str(origin)
      .U8(is_proxy ? 1 : 0)
      .Str(host)
      .I32(port)
      .Str(realm)
      .Str(scheme);
  channel_->SendEvent(msg::kNetAuth, writer.Take());

  AuthAnswer answer;
  {
    std::unique_lock<std::mutex> lock(auth_mutex_);
    // Cap wait at 10 seconds. Caller handlers should return immediately; on timeout, surfacing
    // a 401 to the page is preferable to stalling the browser process IO thread indefinitely.
    auth_cv_.wait_for(lock, std::chrono::seconds(10), [&] {
      auto it = auth_answers_.find(id);
      return it == auth_answers_.end() || it->second.done;
    });
    auto it = auth_answers_.find(id);
    if (it != auth_answers_.end()) {
      answer = it->second;
      auth_answers_.erase(it);
    }
  }
  if (answer.done && answer.proceed) {
    std::lock_guard<std::mutex> lock(store->mutex);
    store->by_realm[key] = std::make_pair(answer.user, answer.password);
    store->by_origin[OriginKey(is_proxy, host, port)] = std::make_pair(answer.user, answer.password);
  }
  if (!answer.done) {
    fprintf(stderr, "[vlxhost] Timed out waiting for authentication credentials: %s\n", origin.c_str());
    return false;
  }
  if (!answer.proceed) {
    return false;
  }
  *user = answer.user;
  *password = answer.password;
  return true;
}

void NetService::DeliverAuth(int64_t auth_id, bool proceed, std::string user,
                             std::string password) {
  {
    std::lock_guard<std::mutex> lock(auth_mutex_);
    auto found = auth_answers_.find(auth_id);
    if (found != auth_answers_.end()) {
      found->second.done = true;
      found->second.proceed = proceed;
      found->second.user = std::move(user);
      found->second.password = std::move(password);
      auth_cv_.notify_all();
      return;
    }
  }
  // Reaching here means CEF's native GetAuthCredentials callback is waiting (windowed mode only).
  CefRefPtr<CefAuthCallback> callback;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    auto found = pending_auth_.find(auth_id);
    if (found == pending_auth_.end()) {
      return;
    }
    callback = found->second;
    pending_auth_.erase(found);
  }
  if (proceed) {
    callback->Continue(user, password);
  } else {
    callback->Cancel();
  }
}

bool NetService::OnCertError(int error_code, const std::string& url,
                             CefRefPtr<CefSSLInfo> ssl_info, CefRefPtr<CefCallback> callback,
                             bool main_frame) {
  int64_t id;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!has_cert_handler_) {
      return false;   // Default behavior rejects the certificate and displays an error page
    }
    id = next_cert_id_++;
    pending_certs_[id] = callback;
  }
  BodyWriter writer;
  writer.I64(id).I32(error_code).Str(url);
  writer.I32(ssl_info ? int32_t(ssl_info->GetCertStatus()) : 0);
  writer.U8(main_frame ? 1 : 0);
  CefRefPtr<CefX509Certificate> certificate =
      ssl_info ? ssl_info->GetX509Certificate() : nullptr;
  WriteCertificate(writer, certificate);
  channel_->SendEvent(msg::kNetCertError, writer.Take());
  return true;
}

void NetService::DeliverCertDecision(int64_t cert_id, bool allow) {
  CefRefPtr<CefCallback> callback;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    auto found = pending_certs_.find(cert_id);
    if (found == pending_certs_.end()) {
      return;
    }
    callback = found->second;
    pending_certs_.erase(found);
  }
  if (allow) {
    callback->Continue();
  } else {
    callback->Cancel();
  }
}

bool NetService::OnClientCert(bool is_proxy, const std::string& host, int port,
                              const std::vector<CefRefPtr<CefX509Certificate>>& certificates,
                              CefRefPtr<CefSelectClientCertificateCallback> callback) {
  int64_t id;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!has_client_cert_handler_) {
      // No Java callback installed: continue without a client certificate. Returning false to CEF
      // would trigger Chromium's native certificate picker dialog, which has no host window in
      // windowless mode and hangs navigation indefinitely when client certificates exist in the OS store.
      callback->Select(nullptr);
      return true;
    }
    id = next_client_cert_id_++;
    pending_client_certs_[id] = std::make_pair(callback, certificates);
  }
  BodyWriter writer;
  writer.I64(id).U8(is_proxy ? 1 : 0).Str(host).I32(port);
  writer.I32(int32_t(certificates.size()));
  for (const CefRefPtr<CefX509Certificate>& certificate : certificates) {
    WriteCertificate(writer, certificate);
  }
  channel_->SendEvent(msg::kNetClientCert, writer.Take());
  return true;
}

void NetService::DeliverClientCert(int64_t cert_id, int index) {
  CefRefPtr<CefSelectClientCertificateCallback> callback;
  std::vector<CefRefPtr<CefX509Certificate>> certificates;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    auto found = pending_client_certs_.find(cert_id);
    if (found == pending_client_certs_.end()) {
      return;
    }
    callback = found->second.first;
    certificates = found->second.second;
    pending_client_certs_.erase(found);
  }
  if (index >= 0 && size_t(index) < certificates.size()) {
    callback->Select(certificates[size_t(index)]);
  } else {
    callback->Select(nullptr);   // Continue without any client certificate
  }
}

// ------------------------------------------------------------------ Cookies
//
// CefCookieManager methods can be called on any thread, whereas visitor callbacks run on the
// UI thread, and the manager is obtained from the browser's request context. Dispatch all
// operations to the UI thread so incognito profiles never fall back to the global default store.

void NetService::SetRequestContext(CefRefPtr<CefRequestContext> context) {
  if (context) {
    std::shared_ptr<AuthStore> store = AuthStoreFor(context);
    std::lock_guard<std::mutex> lock(auth_mutex_);
    auth_store_ = std::move(store);
  } else {
    // Unbinding: drop the auth store reference so the global registry can prune the request context and allow the profile to be destroyed.
    {
      std::lock_guard<std::mutex> lock(auth_mutex_);
      auth_store_.reset();
    }
    PruneAuthStores();
  }
  std::lock_guard<std::mutex> lock(mutex_);
  request_context_ = context;
}

CefRefPtr<CefRequestContext> NetService::request_context() {
  std::lock_guard<std::mutex> lock(mutex_);
  return request_context_;
}

void NetService::ListCookies(uint32_t request_id, std::string url, bool include_http_only) {
  CefPostTask(TID_UI, base::BindOnce(&NetService::DoListCookies, base::Unretained(this),
                                     request_id, std::move(url), include_http_only));
}

void NetService::DoListCookies(uint32_t request_id, std::string url, bool include_http_only) {
  CefRefPtr<CefRequestContext> context = request_context();
  CefRefPtr<CefCookieManager> manager = context ? context->GetCookieManager(nullptr) : nullptr;
  if (!manager) {
    channel_->SendError(request_id, "Cookie manager is unavailable");
    return;
  }
  CefRefPtr<CookieCollector> collector = new CookieCollector(channel_, request_id);
  bool started = url.empty() ? manager->VisitAllCookies(collector)
                             : manager->VisitUrlCookies(url, include_http_only, collector);
  if (!started) {
    fprintf(stderr, "[vlxhost] Cookie read rejected: %s\n", url.c_str());
  }
  // When started is false, CEF does not retain collector, so leaving scope immediately replies with an empty list.
}

void NetService::SetCookie(uint32_t request_id, std::string url, CefCookie cookie) {
  CefPostTask(TID_UI, base::BindOnce(&NetService::DoSetCookie, base::Unretained(this),
                                     request_id, std::move(url), cookie));
}

void NetService::DoSetCookie(uint32_t request_id, std::string url, CefCookie cookie) {
  CefRefPtr<CefRequestContext> context = request_context();
  CefRefPtr<CefCookieManager> manager = context ? context->GetCookieManager(nullptr) : nullptr;
  if (!manager || !manager->SetCookie(url, cookie, new SetCookieDone(channel_, request_id))) {
    ReplyCount(channel_, request_id, 0);
  }
}

void NetService::DeleteCookies(uint32_t request_id, std::string url, std::string name) {
  CefPostTask(TID_UI, base::BindOnce(&NetService::DoDeleteCookies, base::Unretained(this),
                                     request_id, std::move(url), std::move(name)));
}

void NetService::DoDeleteCookies(uint32_t request_id, std::string url, std::string name) {
  CefRefPtr<CefRequestContext> context = request_context();
  CefRefPtr<CefCookieManager> manager = context ? context->GetCookieManager(nullptr) : nullptr;
  if (!manager ||
      !manager->DeleteCookies(url, name, new DeleteCookiesDone(channel_, request_id))) {
    ReplyCount(channel_, request_id, 0);
  }
}

void NetService::DeleteMatchingCookies(uint32_t request_id, CookieFilter filter) {
  CefPostTask(TID_UI, base::BindOnce(&NetService::DoDeleteMatchingCookies, base::Unretained(this),
                                     request_id, std::move(filter)));
}

void NetService::DoDeleteMatchingCookies(uint32_t request_id, CookieFilter filter) {
  CefRefPtr<CefRequestContext> context = request_context();
  CefRefPtr<CefCookieManager> manager = context ? context->GetCookieManager(nullptr) : nullptr;
  if (!manager) {
    channel_->SendError(request_id, "Cookie manager is unavailable");
    return;
  }
  // When VisitAllCookies returns false, CEF does not retain deleter, so leaving scope replies with 0.
  manager->VisitAllCookies(new CookieDeleter(channel_, request_id, std::move(filter)));
}

void NetService::FlushCookies(uint32_t request_id) {
  CefPostTask(TID_UI, base::BindOnce(&NetService::DoFlushCookies, base::Unretained(this),
                                     request_id));
}

void NetService::DoFlushCookies(uint32_t request_id) {
  CefRefPtr<CefRequestContext> context = request_context();
  CefRefPtr<CefCookieManager> manager = context ? context->GetCookieManager(nullptr) : nullptr;
  if (!manager || !manager->FlushStore(new FlushDone(channel_, request_id))) {
    ReplyCount(channel_, request_id, 0);
  }
}

// ------------------------------------------------------------------ CannedResourceHandler

CannedResourceHandler::CannedResourceHandler(InterceptDecision decision)
    : decision_(std::move(decision)) {
  if (decision_.stream_id != 0) {
    stream_ = JobStream::Get(decision_.stream_id);
  }
}

void CannedResourceHandler::Cancel() {
  if (stream_) {
    stream_->Cancel();
    JobStream::Drop(decision_.stream_id);
  }
}

bool CannedResourceHandler::Open(CefRefPtr<CefRequest> request,
                                 bool& handle_request,
                                 CefRefPtr<CefCallback> callback) {
  handle_request = true;   // Payload is already in hand; no need to defer
  return true;
}

void CannedResourceHandler::GetResponseHeaders(CefRefPtr<CefResponse> response,
                                               int64_t& response_length,
                                               CefString& redirectUrl) {
  response->SetStatus(decision_.status);
  if (!decision_.status_text.empty()) {
    response->SetStatusText(decision_.status_text);
  }
  response->SetMimeType(decision_.mime_type.empty() ? "application/octet-stream"
                                                    : decision_.mime_type);
  // Set charset explicitly; with mimeType alone, Chromium defaults to ISO-8859-1 and garbles UTF-8 non-ASCII text.
  if (!decision_.charset.empty()) {
    response->SetCharset(decision_.charset);
  }
  if (stream_) {
    // Streaming response: duplicate header names are allowed, so pass the full multimap; total length is unknown upfront.
    CefResponse::HeaderMap headers;
    for (const HeaderPair& header : decision_.headers) {
      headers.insert(std::make_pair(CefString(header.first), CefString(header.second)));
    }
    response->SetHeaderMap(headers);
    response->SetMimeType(decision_.mime_type.empty() ? "application/octet-stream"
                                                      : decision_.mime_type);
    if (!decision_.charset.empty()) {
      response->SetCharset(decision_.charset);
    }
    response_length = -1;
    return;
  }
  for (const HeaderPair& header : decision_.headers) {
    response->SetHeaderByName(header.first, header.second, true);
  }
  response_length = int64_t(decision_.body.size());
}

bool CannedResourceHandler::Read(void* data_out,
                                 int bytes_to_read,
                                 int& bytes_read,
                                 CefRefPtr<CefResourceReadCallback> callback) {
  if (stream_) {
    bool more = stream_->Read(data_out, bytes_to_read, bytes_read, callback);
    if (!more) JobStream::Drop(decision_.stream_id);
    return more;
  }
  if (bytes_to_read <= 0 || read_offset_ >= decision_.body.size()) {
    bytes_read = 0;
    return false;   // End of body
  }
  size_t count = std::min(decision_.body.size() - read_offset_, size_t(bytes_to_read));
  memcpy(data_out, decision_.body.data() + read_offset_, count);
  read_offset_ += count;
  bytes_read = int(count);
  return true;
}

// ------------------------------------------------------------------ Full-response rewriting

const char kPassthroughHeader[] = "X-Vlx-Passthrough";

std::string MakePassthroughToken() {
  // Cryptographic strength is unnecessary; it only needs to avoid colliding with page-supplied headers within a run.
  static std::atomic<uint64_t> counter{0};
  return "vlx-" + std::to_string(uint64_t(time(nullptr))) + "-" +
         std::to_string(counter.fetch_add(1) + uint64_t(CurrentProcessId()));
}

CefResourceRequestHandler::ReturnValue PassthroughRequestHandler::OnBeforeResourceLoad(
    CefRefPtr<CefBrowser> browser,
    CefRefPtr<CefFrame> frame,
    CefRefPtr<CefRequest> request,
    CefRefPtr<CefCallback> callback) {
  // Strip the internal passthrough header before forwarding so it never leaks to upstream servers.
  if (!request->IsReadOnly()) {
    request->SetHeaderByName(kPassthroughHeader, CefString(), true);
  }
  return RV_CONTINUE;
}

RewriteResourceHandler::RewriteResourceHandler(NetService* service,
                                               CefRefPtr<CefRequest> request)
    : service_(service), original_(request) {}

bool RewriteResourceHandler::Open(CefRefPtr<CefRequest> request,
                                  bool& handle_request,
                                  CefRefPtr<CefCallback> callback) {
  handle_request = false;   // Defer until we fetch the upstream response and Java finishes rewriting it
  {
    std::lock_guard<std::mutex> lock(mutex_);
    callback_ = callback;
  }

  CefRefPtr<CefRequest> fetch = CefRequest::Create();
  fetch->SetURL(request->GetURL());
  fetch->SetMethod(request->GetMethod());
  CefRequest::HeaderMap headers;
  request->GetHeaderMap(headers);
  headers.insert(std::make_pair(CefString(kPassthroughHeader),
                                CefString(service_->passthrough_token())));
  fetch->SetHeaderMap(headers);
  if (request->GetPostData()) {
    fetch->SetPostData(request->GetPostData());
  }
  // Include cookies and stored credentials so the upstream fetch matches what the page itself would receive.
  fetch->SetFlags(UR_FLAG_ALLOW_STORED_CREDENTIALS);

  // CefURLRequest::Create may only be called on the browser process UI or IO thread, whereas CEF
  // makes no thread guarantee for CefResourceHandler::Open (in practice it runs on neither, where
  // calling Create directly hangs without returning). Dispatch to the IO thread so subsequent
  // OnDownloadData / OnRequestComplete callbacks run on the IO thread as well.
  CefPostTask(TID_IO, base::BindOnce(&RewriteResourceHandler::StartFetch,
                                     CefRefPtr<RewriteResourceHandler>(this), fetch));
  return true;
}

void RewriteResourceHandler::StartFetch(CefRefPtr<CefRequest> fetch) {
  CefRefPtr<CefRequestContext> context = service_->request_context();
  CefRefPtr<CefURLRequest> url_request = context ? CefURLRequest::Create(fetch, this, context) : nullptr;
  bool cancelled;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    cancelled = cancelled_;
    fetch_ = url_request;
  }
  if (cancelled && url_request) {
    url_request->Cancel();
    return;
  }
  if (!url_request) {
    // Fail fast with 502 if the upstream request cannot be created rather than leaving the page hanging.
    fprintf(stderr, "[vlxhost] Failed to create upstream fetch request for response rewrite; returning 502\n");
    RewriteDecision failed;
    failed.handled = true;
    failed.status = 502;
    failed.status_text = "Failed to fetch original response";
    failed.mime_type = "text/plain";
    Deliver(std::move(failed));
  }
}

void RewriteResourceHandler::OnDownloadData(CefRefPtr<CefURLRequest> request,
                                            const void* data,
                                            size_t data_length) {
  std::lock_guard<std::mutex> lock(mutex_);
  const uint8_t* bytes = static_cast<const uint8_t*>(data);
  body_.insert(body_.end(), bytes, bytes + data_length);
}

void RewriteResourceHandler::OnRequestComplete(CefRefPtr<CefURLRequest> request) {
  CefRefPtr<CefResponse> response = request->GetResponse();
  std::vector<uint8_t> body;
  std::string url = original_ ? original_->GetURL().ToString() : std::string();
  int64_t id;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    if (cancelled_) {
      return;
    }
    if (response) {
      status_ = response->GetStatus();
      status_text_ = response->GetStatusText().ToString();
      mime_type_ = response->GetMimeType().ToString();
      charset_ = response->GetCharset().ToString();
      CefResponse::HeaderMap map;
      response->GetHeaderMap(map);
      headers_.clear();
      for (const auto& header : map) {
        headers_.emplace_back(header.first.ToString(), header.second.ToString());
      }
    }
    if (request->GetRequestStatus() != UR_SUCCESS) {
      status_ = 502;
      status_text_ = "Failed to fetch original response";
      body_.clear();
    }
    body = body_;
    id = service_->RegisterRewrite(this);
    rewrite_id_ = id;
  }

  // Control-plane messages have a size limit, so oversized bodies cannot be sent across.
  // Pass the original response through unchanged rather than failing the load or silently truncating.
  if (body.size() > kMaxRewriteBody) {
    fprintf(stderr, "[vlxhost] Response body (%zu bytes) exceeds rewrite limit (%zu); passing through unchanged: %s\n",
            body.size(), kMaxRewriteBody, url.c_str());
    service_->ForgetRewrite(id);
    Deliver(RewriteDecision());
    return;
  }

  BodyWriter writer;
  writer.I64(id).Str(url).I32(status_).Str(status_text_).Str(mime_type_).Str(charset_);
  writer.I32(int32_t(headers_.size()));
  for (const HeaderPair& header : headers_) {
    writer.Str(header.first).Str(header.second);
  }
  writer.Bytes(body);
  service_->channel()->SendEvent(msg::kNetRewrite, writer.Take());
}

void RewriteResourceHandler::Deliver(RewriteDecision decision) {
  CefRefPtr<CefCallback> callback;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    if (delivered_ || cancelled_) {
      return;
    }
    delivered_ = true;
    if (decision.handled) {
      status_ = decision.status;
      status_text_ = decision.status_text;
      mime_type_ = decision.mime_type;
      charset_ = decision.charset;
      headers_ = decision.headers;
      body_ = decision.body;
    }
    callback = callback_;
    callback_ = nullptr;
  }
  if (callback) {
    // Release the lock before calling Continue(), since CEF may immediately query response headers synchronously.
    callback->Continue();
  }
}

void RewriteResourceHandler::GetResponseHeaders(CefRefPtr<CefResponse> response,
                                                int64_t& response_length,
                                                CefString& redirectUrl) {
  std::lock_guard<std::mutex> lock(mutex_);
  response->SetStatus(status_);
  if (!status_text_.empty()) {
    response->SetStatusText(status_text_);
  }
  response->SetMimeType(mime_type_.empty() ? "application/octet-stream" : mime_type_);
  if (!charset_.empty()) {
    response->SetCharset(charset_);
  }
  for (const HeaderPair& header : headers_) {
    // Let response_length govern Content-Length; copying the original header would conflict with a rewritten body size.
    if (EqualsIgnoreCase(header.first, "Content-Length") ||
        EqualsIgnoreCase(header.first, "Content-Encoding")) {
      continue;
    }
    response->SetHeaderByName(header.first, header.second, true);
  }
  response_length = int64_t(body_.size());
}

bool RewriteResourceHandler::Read(void* data_out,
                                  int bytes_to_read,
                                  int& bytes_read,
                                  CefRefPtr<CefResourceReadCallback> callback) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (bytes_to_read <= 0 || read_offset_ >= body_.size()) {
    bytes_read = 0;
    return false;
  }
  size_t count = std::min(body_.size() - read_offset_, size_t(bytes_to_read));
  memcpy(data_out, body_.data() + read_offset_, count);
  read_offset_ += count;
  bytes_read = int(count);
  return true;
}

void RewriteResourceHandler::Cancel() {
  CefRefPtr<CefURLRequest> fetch;
  int64_t id;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    cancelled_ = true;
    callback_ = nullptr;
    fetch = fetch_;
    fetch_ = nullptr;
    id = rewrite_id_;
  }
  if (fetch) {
    fetch->Cancel();
  }
  if (id != 0) {
    service_->ForgetRewrite(id);
  }
}

}  // namespace vlx
