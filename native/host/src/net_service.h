// Network observation and interception (corresponds to JxBrowser's net package).
//
// CEF exposes three layers on the network path:
//
//   CefRequestHandler::GetResourceRequestHandler   Asked once per request: who handles this one?
//   CefResourceRequestHandler                      Full-lifecycle callbacks for a single request
//   CefResponseFilter                              Streaming response-body transformation
//
// This module wires up all three layers, plus cookies, proxy configuration, authentication,
// and TLS/client certificates.
//
// Threading model (the most error-prone part):
//
// * Resource callbacks (OnBeforeResourceLoad, etc.) run on the **IO thread**; blocking it stalls
//   the entire network stack.
// * Replies from Java arrive on the **control-channel reader thread**.
// * TLS error and client-certificate callbacks run on the **UI thread**.
// * Cookie visitor callbacks run on the **UI thread**.
//
// Consequently, waiting for a decision from Java is asynchronous: OnBeforeResourceLoad returns
// RV_CONTINUE_ASYNC immediately while CEF parks the request; once Java's reply arrives, a task
// is posted back to the IO thread to call Continue() or Cancel(). No thread is blocked.
#ifndef VLXHOST_NET_SERVICE_H_
#define VLXHOST_NET_SERVICE_H_

#include <cstdint>
#include <map>
#include <set>
#include <memory>
#include <atomic>
#include <condition_variable>
#include <mutex>
#include <string>
#include <utility>
#include <vector>

#include "include/cef_auth_callback.h"
#include "include/cef_callback.h"
#include "include/cef_cookie.h"
#include "include/cef_request_handler.h"
#include "include/cef_request_context.h"
#include "include/cef_resource_handler.h"
#include "include/cef_resource_request_handler.h"
#include "include/cef_response_filter.h"
#include "include/cef_urlrequest.h"
#include "include/cef_ssl_info.h"
#include "include/cef_x509_certificate.h"

#include "control_channel.h"
#include "job_stream.h"

namespace vlx {

class NetService;

// Single HTTP header name/value pair. CEF uses a multimap; we preserve an ordered list of pairs.
using HeaderPair = std::pair<std::string, std::string>;
using HeaderList = std::vector<HeaderPair>;

// Declarative configuration from Java specifying which events to report and which requests to
// intercept. Replaced atomically as a whole snapshot rather than patched incrementally.
struct NetConfig {
  // Bitmask of observed lifecycle events (see kObserve* below).
  uint32_t observe_mask = 0;
  // URL patterns whose response-body chunks should be streamed to Java; empty means none.
  //
  // Off by default on purpose: a complex page can issue hundreds of requests, and copying every
  // response body chunk across IPC when unused would be pure waste. Callers opt in per pattern
  // (or pass "*" explicitly for everything).
  std::vector<std::string> body_patterns;
  // URL patterns of requests that should pause and wait for Java's decision; empty means none.
  std::vector<std::string> intercept_patterns;
  // Declarative response-body byte replacements executed directly in the host stream with zero IPC.
  struct ReplaceRule {
    std::string pattern;
    std::vector<uint8_t> search;
    std::vector<uint8_t> replacement;
  };
  std::vector<ReplaceRule> replace_rules;
  // URL patterns whose entire response (status, headers, and body) is handed to Java for rewriting.
  std::vector<std::string> rewrite_patterns;
};

// Java's reply to a full-response rewrite request.
struct RewriteDecision {
  bool handled = false;   // false leaves the original response untouched
  int status = 200;
  std::string status_text;
  std::string mime_type;
  std::string charset;
  HeaderList headers;
  std::vector<uint8_t> body;
};

// Java's reply to an intercepted request.
struct InterceptDecision {
  enum class Action { kProceed = 0, kCancel = 1, kRespond = 2 };
  Action action = Action::kProceed;

  // Overrides applied when action == kProceed. Empty strings leave the corresponding field unchanged.
  bool has_override = false;
  std::string url;
  std::string method;
  HeaderList set_headers;
  std::vector<std::string> remove_headers;
  bool has_upload = false;
  std::vector<uint8_t> upload;

  // Synthetic response returned when action == kRespond.
  int status = 200;
  std::string status_text;
  std::string mime_type;
  std::string charset;
  HeaderList headers;
  std::vector<uint8_t> body;
  // When non-zero, response body chunks arrive asynchronously via JobStream (see job_stream.h).
  int64_t stream_id = 0;
};

// Bit flags for observe_mask.
constexpr uint32_t kObserveStarted = 1u << 0;
constexpr uint32_t kObserveResponse = 1u << 1;
constexpr uint32_t kObserveRedirect = 1u << 2;
constexpr uint32_t kObserveCompleted = 1u << 3;

// Proxy configuration mode. Mirrors ProxyConfig on the Java side and maps directly to
// Chromium's ProxyConfigDictionary mode values.
enum class ProxyMode {
  kSystem = 0,      // Follow OS proxy settings
  kDirect = 1,      // Connect directly without a proxy
  kAutoDetect = 2,  // WPAD auto-detection
  kFixed = 3,       // Explicit proxy server rules
  kPacScript = 4,   // PAC script URL
};

// Wildcard URL matcher supporting '*' only. An empty pattern matches any URL.
bool MatchUrlPattern(const std::string& pattern, const std::string& url);
// Returns true if any pattern in patterns matches url. An empty list matches nothing.
bool MatchAny(const std::vector<std::string>& patterns, const std::string& url);

// Resource handler serving a synthetic response supplied by Java when intercepting a request.
//
// Custom schemes (such as app://) go through CefSchemeHandlerFactory; this follows the same
// pattern via CefResourceRequestHandler::GetResourceHandler so http and https are covered too.
class CannedResourceHandler : public CefResourceHandler {
 public:
  explicit CannedResourceHandler(InterceptDecision decision);

  bool Open(CefRefPtr<CefRequest> request,
            bool& handle_request,
            CefRefPtr<CefCallback> callback) override;
  void GetResponseHeaders(CefRefPtr<CefResponse> response,
                          int64_t& response_length,
                          CefString& redirectUrl) override;
  bool Read(void* data_out,
            int bytes_to_read,
            int& bytes_read,
            CefRefPtr<CefResourceReadCallback> callback) override;
  void Cancel() override;

 private:
  const InterceptDecision decision_;
  size_t read_offset_ = 0;
  std::shared_ptr<JobStream> stream_;

  IMPLEMENT_REFCOUNTING(CannedResourceHandler);
};

// Streaming response-body observer and declarative byte replacer.
//
// **CefResponseFilter is a synchronous streaming interface**: CEF feeds an input chunk and
// expects output immediately, with no way to suspend mid-stream. Rewrites on this path are
// therefore declarative: rules are pushed to the host ahead of time and applied in-process
// without IPC. For dynamic full-response rewriting in Java, see RewriteResourceHandler.
//
// Because a search sequence can straddle two consecutive chunks, a tail of length
// (max_search_len_ - 1) is held back until more data arrives or the stream ends.
class BodyFilter : public CefResponseFilter {
 public:
  BodyFilter(NetService* service,
             int64_t request_id,
             std::string url,
             std::vector<NetConfig::ReplaceRule> rules,
             bool observe_bytes);

  bool InitFilter() override { return true; }
  FilterStatus Filter(void* data_in,
                      size_t data_in_size,
                      size_t& data_in_read,
                      void* data_out,
                      size_t data_out_size,
                      size_t& data_out_written) override;

 private:
  // Ingests an input chunk, applies replacements, and appends ready bytes to out_.
  void Consume(const uint8_t* data, size_t size, bool final_chunk);

  NetService* const service_;
  const int64_t request_id_;
  const std::string url_;
  const std::vector<NetConfig::ReplaceRule> rules_;
  const bool observe_bytes_;
  const size_t max_search_len_;

  std::vector<uint8_t> pending_;   // Held-back tail awaiting boundary matching
  std::vector<uint8_t> out_;       // Processed bytes waiting to be drained by CEF
  size_t out_offset_ = 0;
  bool input_done_ = false;

  IMPLEMENT_REFCOUNTING(BodyFilter);
};

// Full-response rewriter delegated to Java.
//
// Instead of letting CEF load the resource directly, the host fetches the upstream response
// itself via CefURLRequest, sends status, headers, and body to Java, and serves Java's
// rewritten result back to the page.
//
// Why not CefResponseFilter: that interface can only transform the body, not status codes or
// headers (CefResponse in OnResourceResponse is read-only), and it is synchronous so waiting
// on Java would block the IO thread. This path is fully asynchronous and blocks no threads.
//
// Trade-off: an extra CefURLRequest round-trip plus buffering the full response body in memory
// across the process boundary. Enabled strictly on an explicit opt-in URL pattern basis.
class RewriteResourceHandler : public CefResourceHandler, public CefURLRequestClient {
 public:
  RewriteResourceHandler(NetService* service, CefRefPtr<CefRequest> request);

  // CefResourceHandler
  bool Open(CefRefPtr<CefRequest> request,
            bool& handle_request,
            CefRefPtr<CefCallback> callback) override;
  void GetResponseHeaders(CefRefPtr<CefResponse> response,
                          int64_t& response_length,
                          CefString& redirectUrl) override;
  bool Read(void* data_out,
            int bytes_to_read,
            int& bytes_read,
            CefRefPtr<CefResourceReadCallback> callback) override;
  void Cancel() override;

  // CefURLRequestClient
  void OnRequestComplete(CefRefPtr<CefURLRequest> request) override;
  void OnUploadProgress(CefRefPtr<CefURLRequest> request, int64_t current,
                        int64_t total) override {}
  void OnDownloadProgress(CefRefPtr<CefURLRequest> request, int64_t current,
                          int64_t total) override {}
  void OnDownloadData(CefRefPtr<CefURLRequest> request, const void* data,
                      size_t data_length) override;
  bool GetAuthCredentials(bool isProxy, const CefString& host, int port,
                          const CefString& realm, const CefString& scheme,
                          CefRefPtr<CefAuthCallback> callback) override {
    return false;
  }

  // Called on the control-channel reader thread when Java finishes rewriting the response.
  void Deliver(RewriteDecision decision);

 private:
  // Runs on the IO thread only: CefURLRequest::Create requires the browser UI or IO thread.
  void StartFetch(CefRefPtr<CefRequest> fetch);

  NetService* const service_;
  CefRefPtr<CefRequest> original_;

  std::mutex mutex_;
  CefRefPtr<CefCallback> callback_;
  CefRefPtr<CefURLRequest> fetch_;
  int64_t rewrite_id_ = 0;
  bool delivered_ = false;
  bool cancelled_ = false;
  // Original upstream response, served as-is when Java chooses not to modify it.
  int status_ = 502;
  std::string status_text_;
  std::string mime_type_;
  std::string charset_;
  HeaderList headers_;
  std::vector<uint8_t> body_;
  size_t read_offset_ = 0;

  IMPLEMENT_REFCOUNTING(RewriteResourceHandler);
};

// Internal upstream requests issued by RewriteResourceHandler must bypass our own interception
// to avoid infinite recursion. Tagged with a per-process internal header that is recognized,
// stripped before transmission (so it never leaks upstream), and allowed straight through.
class PassthroughRequestHandler : public CefResourceRequestHandler {
 public:
  ReturnValue OnBeforeResourceLoad(CefRefPtr<CefBrowser> browser,
                                   CefRefPtr<CefFrame> frame,
                                   CefRefPtr<CefRequest> request,
                                   CefRefPtr<CefCallback> callback) override;

 private:
  IMPLEMENT_REFCOUNTING(PassthroughRequestHandler);
};

// Internal header name; its value is a per-process random token (see NetService::passthrough_token()).
extern const char kPassthroughHeader[];

// Per-request lifecycle handler. Each request gets its own instance with isolated state.
class NetRequestHandler : public CefResourceRequestHandler {
 public:
  NetRequestHandler(NetService* service, NetConfig config);
  // Navigation with extra headers injected in the browser process before dispatch (see BrowserClient::DoNavigateRequest).
  NetRequestHandler(NetService* service, NetConfig config,
                    std::vector<std::pair<std::string, std::string>> extra_headers);

  ReturnValue OnBeforeResourceLoad(CefRefPtr<CefBrowser> browser,
                                   CefRefPtr<CefFrame> frame,
                                   CefRefPtr<CefRequest> request,
                                   CefRefPtr<CefCallback> callback) override;
  CefRefPtr<CefResourceHandler> GetResourceHandler(CefRefPtr<CefBrowser> browser,
                                                   CefRefPtr<CefFrame> frame,
                                                   CefRefPtr<CefRequest> request) override;
  CefRefPtr<CefResponseFilter> GetResourceResponseFilter(
      CefRefPtr<CefBrowser> browser,
      CefRefPtr<CefFrame> frame,
      CefRefPtr<CefRequest> request,
      CefRefPtr<CefResponse> response) override;
  void OnResourceRedirect(CefRefPtr<CefBrowser> browser,
                          CefRefPtr<CefFrame> frame,
                          CefRefPtr<CefRequest> request,
                          CefRefPtr<CefResponse> response,
                          CefString& new_url) override;
  bool OnResourceResponse(CefRefPtr<CefBrowser> browser,
                          CefRefPtr<CefFrame> frame,
                          CefRefPtr<CefRequest> request,
                          CefRefPtr<CefResponse> response) override;
  void OnProtocolExecution(CefRefPtr<CefBrowser> browser,
                           CefRefPtr<CefFrame> frame,
                           CefRefPtr<CefRequest> request,
                           bool& allow_os_execution) override;
  void OnResourceLoadComplete(CefRefPtr<CefBrowser> browser,
                              CefRefPtr<CefFrame> frame,
                              CefRefPtr<CefRequest> request,
                              CefRefPtr<CefResponse> response,
                              URLRequestStatus status,
                              int64_t received_content_length) override;
  CefRefPtr<CefCookieAccessFilter> GetCookieAccessFilter(CefRefPtr<CefBrowser> browser,
                                                         CefRefPtr<CefFrame> frame,
                                                         CefRefPtr<CefRequest> request) override;

  // Called on the control-channel reader thread when Java's decision arrives; hops to the IO thread internally.
  void Deliver(InterceptDecision decision);

 private:
  // Runs on the IO thread only: applies any request overrides, then continues or cancels.
  void ApplyOnIoThread(InterceptDecision decision);
  // Attaches credentials and triggers a single retry on 401/407. Returns true if retrying.
  bool MaybeAuthenticate(CefRefPtr<CefRequest> request, CefRefPtr<CefResponse> response);

  NetService* const service_;
  const NetConfig config_;
  const std::vector<std::pair<std::string, std::string>> extra_headers_;

  // Accessed by both the IO thread and the control-channel reader thread; guarded by mutex_.
  std::mutex mutex_;
  CefRefPtr<CefCallback> callback_;
  CefRefPtr<CefRequest> request_;
  int64_t intercept_id_ = 0;
  bool decided_ = false;
  // Stores Java's synthetic response when action == kRespond until GetResourceHandler claims it.
  std::unique_ptr<InterceptDecision> canned_;

  IMPLEMENT_REFCOUNTING(NetRequestHandler);
};

// Generates a per-process token used to recognize internal passthrough requests.
std::string MakePassthroughToken();

// Cached HTTP authentication credentials, indexed two ways: by "proxy?|host|port|realm" to
// answer 401 challenges, and by "proxy?|host|port" to attach Authorization preemptively.
struct AuthStore {
  std::mutex mutex;
  std::map<std::string, std::pair<std::string, std::string>> by_realm;
  std::map<std::string, std::pair<std::string, std::string>> by_origin;
};

// Facade for all network features; BrowserClient delegates CefRequestHandler callbacks here.
//
// Shares the lifetime of BrowserClient (owned as a member), so posting tasks to CEF threads
// with base::Unretained(this) is safe.
class NetService {
 public:
  explicit NetService(ControlChannel* channel) : channel_(channel) {}

  ControlChannel* channel() { return channel_; }

  // Binds/unbinds the profile request context on browser creation/close; IO and UI threads acquire strong refs under the same lock.
  void SetRequestContext(CefRefPtr<CefRequestContext> context);
  CefRefPtr<CefRequestContext> request_context();

  // ---- Requests from Java (invoked on the control-channel reader thread) ----
  void SetConfig(NetConfig config);
  void DeliverDecision(int64_t intercept_id, InterceptDecision decision);
  void DeliverRewrite(int64_t rewrite_id, RewriteDecision decision);
  void DeliverAuth(int64_t auth_id, bool proceed, std::string user, std::string password);

  // Cookie access filters (JxBrowser's CanGetCookies/CanSetCookie callbacks), toggled independently for read and write.
  void SetCookieFilter(bool get, bool set);
  bool cookie_filter_get() const { return cookie_filter_get_.load(); }
  bool cookie_filter_set() const { return cookie_filter_set_.load(); }
  // Queries Java synchronously from the IO thread with a 10-second timeout (defaults to allow on timeout).
  bool AskCookieAccess(bool saving, const std::string& url, const CefCookie& cookie);
  void DeliverCookieAccess(int64_t id, bool allow);
  void DeliverCertDecision(int64_t cert_id, bool allow);
  void DeliverClientCert(int64_t cert_id, int index);
  void SetProxy(uint32_t request_id, int mode, std::string rules, std::string bypass,
                std::string pac_url);
  void ListCookies(uint32_t request_id, std::string url, bool include_http_only);
  void SetCookie(uint32_t request_id, std::string url, CefCookie cookie);
  void DeleteCookies(uint32_t request_id, std::string url, std::string name);
  // Iterates and deletes matching cookies: mode 1 matches exact name + domain (ignoring leading dot) + path;
  // mode 2 deletes cookies whose creation timestamp falls in [start, end) (Unix epoch microseconds). Replies with deleted count.
  struct CookieFilter {
    int mode = 0;
    std::string name, domain, path;
    int64_t start_micros = 0, end_micros = 0;
  };
  void DeleteMatchingCookies(uint32_t request_id, CookieFilter filter);
  void FlushCookies(uint32_t request_id);

  // ---- Callbacks from CEF ----
  CefRefPtr<CefResourceRequestHandler> CreateRequestHandler();
  // Same as above, plus injects extra_headers before sending the request. Always returns a handler when extra_headers is non-empty.
  CefRefPtr<CefResourceRequestHandler> CreateRequestHandler(
      std::vector<std::pair<std::string, std::string>> extra_headers);
  // Server or proxy requested authentication. Not invoked by CEF 151 in windowless mode;
  // kept so it works automatically if CEF enables it later and behaves consistently in windowed mode.
  bool OnAuthChallenge(const std::string& origin, bool is_proxy, const std::string& host,
                       int port, const std::string& realm, const std::string& scheme,
                       CefRefPtr<CefAuthCallback> callback);

  // Resolves credentials: returns immediately from cache if available, otherwise queries Java
  // **and waits here for the reply**.
  //
  // This is the sole blocking cross-process wait in the codebase (alongside cookie filtering)
  // because OnResourceResponse is synchronous and provides no async continuation hook, yet
  // windowless Basic auth must run there. Impact is bounded in two ways: credentials are cached
  // per (proxy, host, port, realm) so each realm is queried at most once per session, and the
  // wait enforces a strict timeout. Caller handlers must return promptly without blocking on UI dialogs.
  bool ResolveCredentials(bool is_proxy, const std::string& origin, const std::string& host,
                          int port, const std::string& realm, const std::string& scheme,
                          std::string* user, std::string* password);

  // Records and checks whether a request has already been retried with credentials, preventing infinite loops on bad passwords.
  bool MarkRetried(int64_t request_id);
  // Looks up cached credentials for an origin so Authorization can be attached preemptively without a 401 round-trip.
  bool LookupOrigin(bool is_proxy, const std::string& host, int port, std::string* user,
                    std::string* password);
  bool has_auth_handler();
  // TLS certificate error callback (UI thread).
  bool OnCertError(int error_code, const std::string& url, CefRefPtr<CefSSLInfo> ssl_info,
                   CefRefPtr<CefCallback> callback, bool main_frame);
  // TLS client certificate selection callback (UI thread).
  bool OnClientCert(bool is_proxy, const std::string& host, int port,
                    const std::vector<CefRefPtr<CefX509Certificate>>& certificates,
                    CefRefPtr<CefSelectClientCertificateCallback> callback);

  // Tracks whether Java has registered corresponding handlers. When unregistered, fall back to
  // default behavior rather than parking requests for a reply that will never arrive.
  void SetHandlerFlags(bool auth, bool cert, bool client_cert);
  // Clears cached credentials on the current request context (shared across browsers in the same profile).
  void ClearAuthCache();

  NetConfig config();

  // Streams a response-body chunk one-way to Java.
  void SendBodyChunk(int64_t request_id, const std::string& url, const uint8_t* data,
                     size_t size, bool final_chunk);

  // Registers a pending interception point and returns its ID.
  int64_t RegisterIntercept(CefRefPtr<NetRequestHandler> handler);
  void ForgetIntercept(int64_t id);

  // Same as above, for full-response rewrites delegated to Java.
  int64_t RegisterRewrite(CefRefPtr<RewriteResourceHandler> handler);
  void ForgetRewrite(int64_t id);

  // Per-process internal header token attached to host-initiated passthrough requests.
  const std::string& passthrough_token() const { return passthrough_token_; }

 private:
  void DoSetProxy(uint32_t request_id, int mode, std::string rules, std::string bypass,
                  std::string pac_url);
  void DoListCookies(uint32_t request_id, std::string url, bool include_http_only);
  void DoSetCookie(uint32_t request_id, std::string url, CefCookie cookie);
  void DoDeleteCookies(uint32_t request_id, std::string url, std::string name);
  void DoDeleteMatchingCookies(uint32_t request_id, CookieFilter filter);
  void DoFlushCookies(uint32_t request_id);

  ControlChannel* const channel_;

  std::mutex mutex_;
  CefRefPtr<CefRequestContext> request_context_;
  NetConfig config_;
  int64_t next_intercept_id_ = 1;
  std::map<int64_t, CefRefPtr<NetRequestHandler>> pending_intercepts_;
  int64_t next_rewrite_id_ = 1;
  std::map<int64_t, CefRefPtr<RewriteResourceHandler>> pending_rewrites_;
  const std::string passthrough_token_ = MakePassthroughToken();
  bool has_auth_handler_ = false;
  // Dedicated mutex for authentication so waiting on Java never stalls unrelated NetService operations.
  std::mutex auth_mutex_;
  std::condition_variable auth_cv_;
  std::atomic<bool> cookie_filter_get_{false};
  std::atomic<bool> cookie_filter_set_{false};
  std::mutex cookie_mutex_;
  std::condition_variable cookie_cv_;
  int64_t next_cookie_id_ = 1;
  std::map<int64_t, std::pair<bool, bool>> cookie_answers_;   // id -> (answered, allow)
  // Cached credentials shared by all browsers bound to the same request context (profile), matching
  // Chromium's HTTP auth cache. Standalone until bound to a request context. Pointer guarded by auth_mutex_.
  std::shared_ptr<AuthStore> auth_store_ = std::make_shared<AuthStore>();
  std::shared_ptr<AuthStore> auth_store();
  // Request IDs already retried with credentials, preventing infinite retry loops on wrong passwords.
  std::set<int64_t> retried_requests_;
  struct AuthAnswer {
    bool done = false;
    bool proceed = false;
    std::string user;
    std::string password;
  };
  std::map<int64_t, AuthAnswer> auth_answers_;
  bool has_cert_handler_ = false;
  bool has_client_cert_handler_ = false;
  int64_t next_auth_id_ = 1;
  std::map<int64_t, CefRefPtr<CefAuthCallback>> pending_auth_;
  int64_t next_cert_id_ = 1;
  std::map<int64_t, CefRefPtr<CefCallback>> pending_certs_;
  int64_t next_client_cert_id_ = 1;
  std::map<int64_t, std::pair<CefRefPtr<CefSelectClientCertificateCallback>,
                              std::vector<CefRefPtr<CefX509Certificate>>>>
      pending_client_certs_;
};

}  // namespace vlx

#endif  // VLXHOST_NET_SERVICE_H_
