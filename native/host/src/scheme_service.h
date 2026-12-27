// Custom schemes: forwards page requests for schemes like app://... to Java
// so Java can supply the response content.
//
// Two CEF interfaces cooperate: CefSchemeHandlerFactory decides who handles a
// request, and CefResourceHandler supplies the response. Both are implemented here.
//
// Hard constraint: custom schemes must be registered before CefInitialize
// (CefApp::OnRegisterCustomSchemes) and cannot be added at runtime. Therefore
// scheme names are passed via command-line arguments; see host_options.h.
//
// Threading model (the most error-prone part of this file):
//
// * Factory::Create is called on the IO thread;
// * CefResourceHandler::Open / GetResponseHeaders / Read are called sequentially,
//   but not guaranteed to run on the same thread;
// * Java's reply arrives on the control channel's reader thread.
//
// Waiting for Java must therefore be asynchronous: Open stores CefCallback and
// returns immediately; when the reply arrives, Deliver calls Continue() so CEF
// proceeds to fetch headers and body. Shared fields are protected by a mutex.
#ifndef VLXHOST_SCHEME_SERVICE_H_
#define VLXHOST_SCHEME_SERVICE_H_

#include <cstdint>
#include <map>
#include <mutex>
#include <string>
#include <utility>
#include <vector>

#include "include/cef_resource_handler.h"
#include "include/cef_scheme.h"

#include "control_channel.h"
#include "job_stream.h"

namespace vlx {

class SchemeService;

// Response returned from Java. When stream_id is 0, the entire body is supplied
// upfront; otherwise chunks arrive via URL_JOB_DATA / URL_JOB_END (see job_stream.h).
struct SchemeResponse {
  // false means nothing on the Java side handled this request; reply 404 instead of hanging.
  bool handled = false;
  int status = 200;
  std::string mime_type;
  std::vector<std::pair<std::string, std::string>> headers;
  std::vector<uint8_t> body;
  int64_t stream_id = 0;
};

// Per-request response handler. Lifetime is managed by CEF, with SchemeService holding
// a reference while awaiting Java's reply.
class SchemeResourceHandler : public CefResourceHandler {
 public:
  SchemeResourceHandler(SchemeService* service, int64_t id);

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

  // Called by SchemeService on the control channel reader thread: populate the
  // response and resume CEF.
  void Deliver(SchemeResponse response);

  int64_t id() const { return id_; }

 private:
  SchemeService* const service_;
  const int64_t id_;

  std::mutex mutex_;
  CefRefPtr<CefCallback> callback_;
  SchemeResponse response_;
  bool delivered_ = false;
  bool cancelled_ = false;
  size_t read_offset_ = 0;
  std::shared_ptr<JobStream> stream_;

  IMPLEMENT_REFCOUNTING(SchemeResourceHandler);
};

// Factory used by CEF to create a resource handler per request. One registered per scheme.
class SchemeHandlerFactory : public CefSchemeHandlerFactory {
 public:
  explicit SchemeHandlerFactory(SchemeService* service) : service_(service) {}

  CefRefPtr<CefResourceHandler> Create(CefRefPtr<CefBrowser> browser,
                                       CefRefPtr<CefFrame> frame,
                                       const CefString& scheme_name,
                                       CefRefPtr<CefRequest> request) override;

 private:
  SchemeService* const service_;

  IMPLEMENT_REFCOUNTING(SchemeHandlerFactory);
};

// Tracks pending custom-scheme requests by ID so Java replies can be matched back.
class SchemeService {
 public:
  explicit SchemeService(ControlChannel* channel) : channel_(channel) {}

  CefRefPtr<CefResourceHandler> CreateHandler(const std::string& scheme,
                                              CefRefPtr<CefRequest> request);

  // Called on the control channel reader thread. Unknown IDs (cancelled requests) are ignored.
  void Complete(int64_t id, SchemeResponse response);

  // Remove a cancelled or completed request from the pending table.
  void Forget(int64_t id);

  // Send a request event to Java.
  void SendRequest(int64_t id, const std::string& scheme, CefRefPtr<CefRequest> request);

 private:
  ControlChannel* const channel_;
  std::mutex mutex_;
  int64_t next_id_ = 1;
  std::map<int64_t, CefRefPtr<SchemeResourceHandler>> pending_;
};

}  // namespace vlx

#endif  // VLXHOST_SCHEME_SERVICE_H_
