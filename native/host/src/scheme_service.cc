#include "scheme_service.h"

#include <algorithm>
#include <cstring>

#include "include/cef_request.h"
#include "include/cef_response.h"

#include "browser_registry.h"
#include "protocol.h"

namespace vlx {
namespace {

// Assemble the request's POST body. CEF POST data is a sequence of elements that may be
// bytes or file references; file elements are not supported here and are skipped, so
// Java sees an empty body for those.
std::vector<uint8_t> ReadPostBody(CefRefPtr<CefRequest> request) {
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

}  // namespace

SchemeResourceHandler::SchemeResourceHandler(SchemeService* service, int64_t id)
    : service_(service), id_(id) {}

// Defer the decision: set handle_request = false and return true to mean "continue later".
// After sending the request to Java, wait until Deliver receives the reply and calls
// Continue(), at which point CEF queries the response headers.
bool SchemeResourceHandler::Open(CefRefPtr<CefRequest> request,
                                 bool& handle_request,
                                 CefRefPtr<CefCallback> callback) {
  handle_request = false;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    if (delivered_) {
      // Reply arrived before Open (should not happen in practice, but do not assume ordering).
      handle_request = true;
      return true;
    }
    callback_ = callback;
  }
  return true;
}

void SchemeResourceHandler::GetResponseHeaders(CefRefPtr<CefResponse> response,
                                               int64_t& response_length,
                                               CefString& redirectUrl) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (!response_.handled) {
    // Nothing on the Java side handled this request. Return 404 instead of hanging forever.
    response->SetStatus(404);
    response->SetMimeType("text/plain");
    response_length = 0;
    return;
  }
  response->SetStatus(response_.status);
  response->SetMimeType(response_.mime_type.empty() ? "application/octet-stream"
                                                    : response_.mime_type);
  if (response_.stream_id != 0) {
    // Streaming mode: multiple headers with the same name are allowed; length is unknown upfront.
    CefResponse::HeaderMap headers;
    for (const auto& header : response_.headers) {
      headers.insert(std::make_pair(CefString(header.first), CefString(header.second)));
    }
    response->SetHeaderMap(headers);
    response->SetMimeType(response_.mime_type.empty() ? "application/octet-stream"
                                                      : response_.mime_type);
    std::string charset = CharsetFromHeaders(response_.headers);
    if (!charset.empty()) {
      response->SetCharset(charset);
    }
    response_length = -1;
    return;
  }
  for (const auto& header : response_.headers) {
    response->SetHeaderByName(header.first, header.second, true);
  }
  response_length = int64_t(response_.body.size());
}

bool SchemeResourceHandler::Read(void* data_out,
                                 int bytes_to_read,
                                 int& bytes_read,
                                 CefRefPtr<CefResourceReadCallback> callback) {
  std::shared_ptr<JobStream> stream;
  int64_t stream_id = 0;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    stream = stream_;
    stream_id = response_.stream_id;
  }
  if (stream) {
    bool more = stream->Read(data_out, bytes_to_read, bytes_read, callback);
    if (!more) JobStream::Drop(stream_id);
    return more;
  }
  std::lock_guard<std::mutex> lock(mutex_);
  if (bytes_to_read <= 0 || read_offset_ >= response_.body.size()) {
    bytes_read = 0;
    return false;  // Done reading; treat bytes_to_read <= 0 as EOF to avoid spinning.
  }
  size_t remaining = response_.body.size() - read_offset_;
  size_t count = std::min(remaining, size_t(bytes_to_read));
  memcpy(data_out, response_.body.data() + read_offset_, count);
  read_offset_ += count;
  bytes_read = int(count);
  return true;
}

void SchemeResourceHandler::Cancel() {
  std::shared_ptr<JobStream> stream;
  int64_t stream_id = 0;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    cancelled_ = true;
    callback_ = nullptr;
    stream = stream_;
    stream_id = response_.stream_id;
  }
  if (stream) {
    stream->Cancel();
    JobStream::Drop(stream_id);
  }
  service_->Forget(id_);
}

void SchemeResourceHandler::Deliver(SchemeResponse response) {
  CefRefPtr<CefCallback> callback;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    if (cancelled_ || delivered_) {
      return;
    }
    response_ = std::move(response);
    if (response_.handled && response_.stream_id != 0) {
      stream_ = JobStream::Get(response_.stream_id);
    }
    delivered_ = true;
    callback = callback_;
    callback_ = nullptr;
  }
  if (callback) {
    // CEF queries response headers/body after Continue(); the lock above is already released.
    callback->Continue();
  }
}

CefRefPtr<CefResourceHandler> SchemeHandlerFactory::Create(CefRefPtr<CefBrowser> browser,
                                                           CefRefPtr<CefFrame> frame,
                                                           const CefString& scheme_name,
                                                           CefRefPtr<CefRequest> request) {
  // Multiple browsers can share one process: dispatch to the owning browser's service;
  // browser-less requests (e.g. service workers) fall back to the earliest registered
  // service, or the factory's default service if the registry is empty.
  SchemeService* service = BrowserRegistry::Get().SchemeFor(browser ? browser->GetIdentifier() : -1);
  if (!service) service = service_;
  // In engine mode the factory has no initial browser and the registry may be empty.
  if (!service) return nullptr;
  return service->CreateHandler(scheme_name.ToString(), request);
}

CefRefPtr<CefResourceHandler> SchemeService::CreateHandler(const std::string& scheme,
                                                           CefRefPtr<CefRequest> request) {
  int64_t id;
  CefRefPtr<SchemeResourceHandler> handler;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    id = next_id_++;
    handler = new SchemeResourceHandler(this, id);
    pending_[id] = handler;
  }
  // Register before sending the request so a fast Java reply always finds the ID.
  SendRequest(id, scheme, request);
  return handler;
}

void SchemeService::SendRequest(int64_t id,
                                const std::string& scheme,
                                CefRefPtr<CefRequest> request) {
  CefRequest::HeaderMap header_map;
  request->GetHeaderMap(header_map);

  BodyWriter writer;
  writer.I64(id)
      .Str(scheme)
      .Str(request->GetURL().ToString())
      .Str(request->GetMethod().ToString());
  writer.I32(int32_t(header_map.size()));
  for (const auto& header : header_map) {
    writer.Str(header.first.ToString()).Str(header.second.ToString());
  }
  writer.Bytes(ReadPostBody(request));
  // Trailing fields: engine request ID and resource type, used by InterceptUrlRequestCallback's UrlRequest.
  writer.I64(int64_t(request->GetIdentifier())).I32(int32_t(request->GetResourceType()));
  channel_->SendEvent(msg::kSchemeRequest, writer.Take());
}

void SchemeService::Complete(int64_t id, SchemeResponse response) {
  CefRefPtr<SchemeResourceHandler> handler;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    auto found = pending_.find(id);
    if (found == pending_.end()) {
      return;  // Request was already cancelled; a late reply is not an error.
    }
    handler = found->second;
    pending_.erase(found);
  }
  handler->Deliver(std::move(response));
}

void SchemeService::Forget(int64_t id) {
  std::lock_guard<std::mutex> lock(mutex_);
  pending_.erase(id);
}

}  // namespace vlx
