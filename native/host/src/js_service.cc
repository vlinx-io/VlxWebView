#include "js_service.h"

#include <cstdlib>
#include <cstring>
#include <algorithm>
#include <iterator>

#include "include/base/cef_bind.h"
#include "include/base/cef_callback.h"
#include "include/cef_task.h"
#include "include/wrapper/cef_closure_task.h"

namespace vlx {
namespace {

int64_t ParseId(const CefString& text) {
  return std::strtoll(text.ToString().c_str(), nullptr, 10);
}

}  // namespace

void JsService::ExecuteJavaScript(CefRefPtr<CefBrowser> browser,
                                  const std::string& code,
                                  const std::string& source_url,
                                  int start_line,
                                  uint32_t request_id) {
  CefRefPtr<CefFrame> frame = browser ? browser->GetMainFrame() : nullptr;
  ExecuteFrameJavaScript(frame, code, source_url, start_line, request_id);
}

void JsService::ExecuteFrameJavaScript(CefRefPtr<CefFrame> frame,
                                       const std::string& code,
                                       const std::string& source_url,
                                       int start_line,
                                       uint32_t request_id) {
  if (!frame || !frame->IsValid()) {
    channel_->SendError(request_id, "Browser is not ready; no valid frame available to execute JavaScript");
    return;
  }
  const int64_t eval_id = next_eval_id_++;
  pending_evals_[eval_id] = PendingRequest{frame->GetIdentifier().ToString(), request_id};

  CefRefPtr<CefProcessMessage> message = CefProcessMessage::Create(jsmsg::kEval);
  CefRefPtr<CefListValue> args = message->GetArgumentList();
  args->SetString(0, std::to_string(eval_id));
  args->SetString(1, code);
  args->SetString(2, source_url);
  args->SetInt(3, start_line);
  frame->SendProcessMessage(PID_RENDERER, message);
}

void JsService::ReleaseHandle(CefRefPtr<CefBrowser> browser,
                              int64_t handle,
                              uint32_t request_id) {
  auto it = handle_frames_.find(handle);
  if (it == handle_frames_.end()) {
    // Handles in an old V8 context are already released upon navigation; duplicate releases from Java are harmless.
    channel_->SendOk(request_id);
    return;
  }
  CefRefPtr<CefFrame> frame = browser ? browser->GetFrameByIdentifier(it->second) : nullptr;
  handle_frames_.erase(it);
  if (frame) {
    CefRefPtr<CefProcessMessage> message = CefProcessMessage::Create(jsmsg::kRelease);
    message->GetArgumentList()->SetString(0, std::to_string(handle));
    frame->SendProcessMessage(PID_RENDERER, message);
  }
  channel_->SendOk(request_id);
}

void JsService::ObjectOp(CefRefPtr<CefBrowser> browser,
                         int64_t handle,
                         int op,
                         const std::string& name,
                         const std::vector<JsValue>& args,
                         uint32_t request_id) {
  CefRefPtr<CefFrame> frame;
  if (handle == 0) {
    frame = browser ? browser->GetMainFrame() : nullptr;
  } else {
    auto it = handle_frames_.find(handle);
    if (it == handle_frames_.end()) {
      channel_->SendError(request_id, "Handle " + std::to_string(handle) +
                                          " is invalid (the page has navigated or the handle is already closed)");
      return;
    }
    frame = browser ? browser->GetFrameByIdentifier(it->second) : nullptr;
  }
  if (!frame || !frame->IsValid()) {
    channel_->SendError(request_id, "The frame owning this handle no longer exists");
    return;
  }
  const int64_t op_id = next_eval_id_++;
  pending_ops_[op_id] = PendingRequest{frame->GetIdentifier().ToString(), request_id};
  // Legacy promise subscription uses the operation name; chains use argument 0.
  const int64_t subscription = op == 9 ? ParseId(CefString(name))
      : op == 11 && !args.empty() && args[0].kind == JsKind::kString
          ? ParseId(CefString(args[0].string_value)) : 0;
  if (subscription > 0) subscription_frames_[subscription] = frame->GetIdentifier().ToString();

  CefRefPtr<CefProcessMessage> message = CefProcessMessage::Create(jsmsg::kObjectOp);
  CefRefPtr<CefListValue> list = message->GetArgumentList();
  list->SetString(0, std::to_string(op_id));
  list->SetString(1, std::to_string(handle));
  list->SetInt(2, op);
  list->SetString(3, name);
  CefRefPtr<CefListValue> encoded = CefListValue::Create();
  for (size_t i = 0; i < args.size(); i++) {
    encoded->SetList(i, EncodeJsValue(args[i]));
  }
  list->SetList(4, encoded);
  frame->SendProcessMessage(PID_RENDERER, message);
}

void JsService::CompleteCall(CefRefPtr<CefBrowser> browser,
                             int64_t call_id,
                             bool ok,
                             const JsValue& value,
                             const std::string& error,
                             uint32_t request_id) {
  auto it = pending_calls_.find(call_id);
  if (it == pending_calls_.end()) {
    channel_->SendError(request_id, "No pending call found with ID " + std::to_string(call_id));
    return;
  }
  const PendingCall pending = it->second;
  pending_calls_.erase(it);

  auto sync = sync_calls_.find(call_id);
  if (sync != sync_calls_.end()) {
    CefRefPtr<SyncCallResourceHandler> handler = sync->second;
    sync_calls_.erase(sync);
    CefRefPtr<CefListValue> reply = CefListValue::Create();
    reply->SetBool(0, ok);
    if (ok) {
      reply->SetList(1, EncodeJsValue(value));
    } else {
      reply->SetString(1, error);
    }
    handler->Deliver(ListToWire(reply));
    channel_->SendOk(request_id);
    return;
  }

  CefRefPtr<CefFrame> frame =
      browser ? browser->GetFrameByIdentifier(pending.frame_id) : nullptr;
  if (!frame) {
    // The page already navigated away and its Promise disappeared with the context; acknowledge quietly.
    channel_->SendOk(request_id);
    return;
  }

  CefRefPtr<CefProcessMessage> message = CefProcessMessage::Create(jsmsg::kCallResult);
  CefRefPtr<CefListValue> args = message->GetArgumentList();
  args->SetString(0, pending.renderer_call_id);
  args->SetBool(1, ok);
  if (ok) {
    args->SetList(2, EncodeJsValue(value));
  } else {
    args->SetString(2, error);
  }
  frame->SendProcessMessage(PID_RENDERER, message);
  channel_->SendOk(request_id);
}

bool JsService::OnProcessMessage(CefRefPtr<CefFrame> frame,
                                 CefRefPtr<CefProcessMessage> message) {
  const std::string name = message->GetName().ToString();
  if (name == jsmsg::kContextReleased) {
    CefRefPtr<CefListValue> args = message->GetArgumentList();
    if (!args || args->GetSize() != 3 || !args->GetList(0) ||
        !args->GetList(1) || !args->GetList(2)) {
      return true;
    }
    BodyWriter writer;
    for (int list_index = 0; list_index < 2; ++list_index) {
      CefRefPtr<CefListValue> ids = args->GetList(list_index);
      writer.I32(int32_t(ids->GetSize()));
      for (size_t i = 0; i < ids->GetSize(); ++i) {
        const int64_t id = ParseId(ids->GetString(i));
        writer.I64(id);
        if (list_index == 0) {
          auto it = handle_frames_.find(id);
          if (it != handle_frames_.end() && frame && it->second == frame->GetIdentifier().ToString()) {
            handle_frames_.erase(it);
          }
        } else {
          auto it = subscription_frames_.find(id);
          if (it != subscription_frames_.end() && frame &&
              it->second == frame->GetIdentifier().ToString()) subscription_frames_.erase(it);
        }
      }
    }
    CefRefPtr<CefListValue> calls = args->GetList(2);
    for (auto it = pending_calls_.begin(); it != pending_calls_.end();) {
      bool released = false;
      for (size_t i = 0; i < calls->GetSize(); ++i) {
        if (frame && it->second.frame_id == frame->GetIdentifier().ToString() &&
            it->second.renderer_call_id == calls->GetString(i).ToString()) {
          released = true;
          break;
        }
      }
      it = released ? pending_calls_.erase(it) : std::next(it);
    }
    channel_->SendEvent(msg::kJsContextReleased, writer.Take());
    return true;
  }
  if (name == jsmsg::kEvalResult) {
    OnEvalResult(frame, message->GetArgumentList());
    return true;
  }
  if (name == jsmsg::kCall) {
    OnCall(frame, message->GetArgumentList());
    return true;
  }
  if (name == jsmsg::kObjectResult) {
    OnObjectResult(frame, message->GetArgumentList());
    return true;
  }
  if (name == jsmsg::kPromise) {
    OnPromise(frame, message->GetArgumentList());
    return true;
  }
  return false;
}

void JsService::OnFrameGone(const std::string& frame_id) {
  std::vector<int64_t> handles;
  std::vector<int64_t> subscriptions;
  auto collect = [&frame_id](auto& entries, auto& ids) {
    for (auto it = entries.begin(); it != entries.end();) {
      if (it->second == frame_id) {
        ids.push_back(it->first);
        it = entries.erase(it);
      } else {
        ++it;
      }
    }
  };
  collect(handle_frames_, handles);
  collect(subscription_frames_, subscriptions);
  BodyWriter writer;
  writer.I32(static_cast<int32_t>(handles.size()));
  for (int64_t id : handles) writer.I64(id);
  writer.I32(static_cast<int32_t>(subscriptions.size()));
  for (int64_t id : subscriptions) writer.I64(id);
  channel_->SendEvent(msg::kJsContextReleased, writer.Take());

  auto finish = [this, &frame_id](auto& requests) {
    for (auto it = requests.begin(); it != requests.end();) {
      if (it->second.frame_id == frame_id) {
        const uint32_t request_id = it->second.request_id;
        it = requests.erase(it);
        channel_->SendError(request_id, "The frame for this JavaScript request has been released");
      } else {
        ++it;
      }
    }
  };
  finish(pending_evals_);
  finish(pending_ops_);
  for (auto it = pending_calls_.begin(); it != pending_calls_.end();) {
    if (it->second.frame_id == frame_id) {
      FailSyncCall(it->first, "The frame for this call has been released");
      it = pending_calls_.erase(it);
    } else {
      ++it;
    }
  }
}

void JsService::OnEvalResult(CefRefPtr<CefFrame> frame, CefRefPtr<CefListValue> args) {
  if (!args || args->GetSize() < 2) {
    return;
  }
  auto it = pending_evals_.find(ParseId(args->GetString(0)));
  if (it == pending_evals_.end()) {
    return;   // Duplicate result; ignore.
  }
  if (!frame || it->second.frame_id != frame->GetIdentifier().ToString()) return;
  const uint32_t request_id = it->second.request_id;
  pending_evals_.erase(it);

  JsValue value;
  if (!DecodeJsValue(args->GetList(1), &value)) {
    channel_->SendError(request_id, "Failed to decode result from renderer process");
    return;
  }
  // Objects stay alive in the renderer and Java receives a handle ID; track the owning frame for release.
  Remember(frame, value);

  BodyWriter writer;
  WriteJsValue(writer, value);
  channel_->Send(Message{msg::kJsResult, request_id, writer.Take()});
}

void JsService::Remember(CefRefPtr<CefFrame> frame, const JsValue& value) {
  if (value.kind == JsKind::kDomNode && frame) {
    dom_->RememberJavaScriptNode(value.node, frame->GetIdentifier().ToString());
  }
  if (value.kind == JsKind::kObject && value.handle != 0 && frame) {
    handle_frames_[value.handle] = frame->GetIdentifier().ToString();
  }
}

void JsService::OnObjectResult(CefRefPtr<CefFrame> frame, CefRefPtr<CefListValue> args) {
  if (!args || args->GetSize() < 2) {
    return;
  }
  auto it = pending_ops_.find(ParseId(args->GetString(0)));
  if (it == pending_ops_.end()) {
    return;
  }
  if (!frame || it->second.frame_id != frame->GetIdentifier().ToString()) return;
  const uint32_t request_id = it->second.request_id;
  pending_ops_.erase(it);

  JsValue value;
  if (!DecodeJsValue(args->GetList(1), &value)) {
    channel_->SendError(request_id, "Failed to decode result from renderer process");
    return;
  }
  Remember(frame, value);
  BodyWriter writer;
  WriteJsValue(writer, value);
  channel_->Send(Message{msg::kJsResult, request_id, writer.Take()});
}

// A page Promise settled (subscriptionId, ok, value). Record frame ownership if the value is an object/node.
void JsService::OnPromise(CefRefPtr<CefFrame> frame, CefRefPtr<CefListValue> args) {
  if (!args || args->GetSize() < 3) {
    return;
  }
  const int64_t subscription = ParseId(args->GetString(0));
  auto owner = subscription_frames_.find(subscription);
  if (!frame || owner == subscription_frames_.end() ||
      owner->second != frame->GetIdentifier().ToString()) return;
  subscription_frames_.erase(owner);
  JsValue value;
  if (!DecodeJsValue(args->GetList(2), &value)) {
    value = JsValue::Undefined();
  }
  Remember(frame, value);
  BodyWriter writer;
  writer.I64(subscription).U8(args->GetBool(1) ? 1 : 0);
  WriteJsValue(writer, value);
  channel_->SendEvent(msg::kJsPromise, writer.Take());
}

int64_t JsService::OnCall(CefRefPtr<CefFrame> frame, CefRefPtr<CefListValue> args) {
  if (!frame || !args || args->GetSize() < 3) {
    return 0;
  }
  const int64_t call_id = next_call_id_++;
  pending_calls_[call_id] =
      PendingCall{frame->GetIdentifier().ToString(), args->GetString(0).ToString()};

  CefRefPtr<CefListValue> call_args = args->GetList(2);
  const size_t count = call_args ? call_args->GetSize() : 0;

  BodyWriter writer;
  writer.I64(call_id).Str(args->GetString(1).ToString()).I32(int32_t(count));
  for (size_t i = 0; i < count; i++) {
    JsValue argument;
    if (!DecodeJsValue(call_args->GetList(i), &argument)) {
      argument = JsValue::Undefined();
    }
    Remember(frame, argument);
    WriteJsValue(writer, argument);
  }
  channel_->SendEvent(msg::kJsCall, writer.Take());
  return call_id;
}

void JsService::StartSyncCall(CefRefPtr<CefFrame> frame, CefRefPtr<CefListValue> call,
                              CefRefPtr<SyncCallResourceHandler> handler,
                              CefRefPtr<CefBaseRefCounted> owner) {
  CefRefPtr<CefListValue> args = CefListValue::Create();
  args->SetString(0, "sync-" + std::to_string(next_sync_call_++));
  args->SetString(1, call->GetString(0));
  args->SetList(2, call->GetType(1) == VTYPE_LIST ? call->GetList(1) : CefListValue::Create());
  const int64_t call_id = OnCall(frame, args);
  if (call_id == 0) {
    CefRefPtr<CefListValue> reply = CefListValue::Create();
    reply->SetBool(0, false);
    reply->SetString(1, "This call is not associated with any frame and cannot be forwarded to Java");
    handler->Deliver(ListToWire(reply));
    return;
  }
  sync_calls_[call_id] = handler;
}

void JsService::FailSyncCall(int64_t call_id, const std::string& error) {
  auto it = sync_calls_.find(call_id);
  if (it == sync_calls_.end()) return;
  CefRefPtr<SyncCallResourceHandler> handler = it->second;
  sync_calls_.erase(it);
  CefRefPtr<CefListValue> reply = CefListValue::Create();
  reply->SetBool(0, false);
  reply->SetString(1, error);
  handler->Deliver(ListToWire(reply));
}

namespace {

std::string PostBody(CefRefPtr<CefRequest> request) {
  std::string body;
  CefRefPtr<CefPostData> post = request ? request->GetPostData() : nullptr;
  if (!post) return body;
  CefPostData::ElementVector elements;
  post->GetElements(elements);
  for (const auto& element : elements) {
    if (element->GetType() != PDE_TYPE_BYTES) continue;
    const size_t size = element->GetBytesCount();
    const size_t at = body.size();
    body.resize(at + size);
    if (size) element->GetBytes(size, body.data() + at);
  }
  return body;
}

std::string ErrorReply(const std::string& error) {
  CefRefPtr<CefListValue> reply = CefListValue::Create();
  reply->SetBool(0, false);
  reply->SetString(1, error);
  return ListToWire(reply);
}

// Timeout before failing an unanswered synchronous Java call so the renderer does not hang forever.
constexpr int64_t kSyncCallTimeoutMs = 60000;

}  // namespace

bool SyncCallResourceHandler::Open(CefRefPtr<CefRequest> request, bool& handle_request,
                                   CefRefPtr<CefCallback> callback) {
  CefRefPtr<CefListValue> call = WireToList(PostBody(request));
  if (!call || call->GetSize() < 2 || call->GetType(0) != VTYPE_STRING || !frame_) {
    body_ = ErrorReply("Failed to decode synchronous call request");
    done_ = true;
    handle_request = true;
    return true;
  }
  handle_request = false;
  callback_ = callback;
  CefPostTask(TID_UI, base::BindOnce(&JsService::StartSyncCall, base::Unretained(js_), frame_, call,
                                     CefRefPtr<SyncCallResourceHandler>(this), owner_));
  CefPostDelayedTask(TID_IO, base::BindOnce(&SyncCallResourceHandler::DeliverOnIo,
                                            CefRefPtr<SyncCallResourceHandler>(this),
                                            ErrorReply("Java call timed out (no response within 60 seconds)")),
                     kSyncCallTimeoutMs);
  return true;
}

void SyncCallResourceHandler::Deliver(std::string reply) {
  CefPostTask(TID_IO, base::BindOnce(&SyncCallResourceHandler::DeliverOnIo,
                                     CefRefPtr<SyncCallResourceHandler>(this), std::move(reply)));
}

void SyncCallResourceHandler::DeliverOnIo(std::string reply) {
  if (done_) return;
  done_ = true;
  body_ = std::move(reply);
  if (callback_) {
    callback_->Continue();
    callback_ = nullptr;
  }
}

void SyncCallResourceHandler::GetResponseHeaders(CefRefPtr<CefResponse> response,
                                                 int64_t& response_length,
                                                 CefString& redirect_url) {
  response->SetStatus(200);
  response->SetStatusText("OK");
  response->SetMimeType("application/json");
  response->SetCharset("utf-8");
  CefResponse::HeaderMap headers;
  headers.insert({"Access-Control-Allow-Origin", "*"});
  headers.insert({"Cache-Control", "no-store"});
  response->SetHeaderMap(headers);
  response_length = int64_t(body_.size());
}

bool SyncCallResourceHandler::Read(void* data_out, int bytes_to_read, int& bytes_read,
                                   CefRefPtr<CefResourceReadCallback> callback) {
  bytes_read = 0;
  if (offset_ >= body_.size()) return false;
  const size_t count = std::min(body_.size() - offset_, size_t(bytes_to_read));
  memcpy(data_out, body_.data() + offset_, count);
  offset_ += count;
  bytes_read = int(count);
  return true;
}

void SyncCallResourceHandler::Cancel() {
  done_ = true;
  callback_ = nullptr;
}

}  // namespace vlx
