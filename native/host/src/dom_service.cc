#include "dom_service.h"

#include <cstdlib>
#include <utility>

namespace vlx {
namespace {

int64_t ParseId(const CefString& text) {
  return std::strtoll(text.ToString().c_str(), nullptr, 10);
}

}  // namespace

void DomService::Call(CefRefPtr<CefBrowser> browser,
                      int64_t target,
                      uint16_t op,
                      const std::vector<DomValue>& args,
                      uint32_t request_id) {
  if (!browser) {
    channel_->SendError(request_id, "Browser is not created yet; no document is available");
    return;
  }

  CefRefPtr<CefFrame> frame;
  if (target == 0) {
    frame = browser->GetMainFrame();
  } else {
    auto it = handles_.find(target);
    if (it == handles_.end()) {
      channel_->SendError(request_id,
                          "Node handle is invalid (already closed or the page has navigated)");
      return;
    }
    frame = browser->GetFrameByIdentifier(it->second.frame_id);
  }
  if (!frame) {
    channel_->SendError(request_id, "The frame containing this node no longer exists");
    return;
  }

  const int64_t call_id = next_call_id_++;
  pending_calls_[call_id] = request_id;

  CefRefPtr<CefProcessMessage> message = CefProcessMessage::Create(dommsg::kCall);
  CefRefPtr<CefListValue> list = message->GetArgumentList();
  list->SetString(0, std::to_string(call_id));
  list->SetString(1, std::to_string(target));
  list->SetInt(2, int(op));
  list->SetInt(3, int(args.size()));
  for (size_t i = 0; i < args.size(); i++) {
    list->SetList(4 + i, EncodeDomValue(args[i]));
  }
  frame->SendProcessMessage(PID_RENDERER, message);
}

void DomService::Release(CefRefPtr<CefBrowser> browser,
                         const std::vector<int64_t>& handles,
                         uint32_t request_id) {
  // Group handles by frame: the renderer stores handles per process, but
  // CefProcessMessage is dispatched via a specific CefFrame.
  std::map<std::string, std::vector<int64_t>> grouped;
  for (int64_t handle : handles) {
    auto it = handles_.find(handle);
    if (it == handles_.end()) {
      // Stale handles after navigation were already purged; releasing again is a no-op.
      continue;
    }
    grouped[it->second.frame_id].push_back(handle);
    handles_.erase(it);
  }

  for (const auto& group : grouped) {
    CefRefPtr<CefFrame> frame = browser ? browser->GetFrameByIdentifier(group.first) : nullptr;
    if (!frame) {
      continue;
    }
    CefRefPtr<CefProcessMessage> message = CefProcessMessage::Create(dommsg::kRelease);
    CefRefPtr<CefListValue> list = message->GetArgumentList();
    list->SetInt(0, int(group.second.size()));
    for (size_t i = 0; i < group.second.size(); i++) {
      list->SetString(1 + i, std::to_string(group.second[i]));
    }
    frame->SendProcessMessage(PID_RENDERER, message);
  }
  channel_->SendOk(request_id);
}

bool DomService::OnProcessMessage(CefRefPtr<CefFrame> frame,
                                  CefRefPtr<CefProcessMessage> message) {
  const std::string name = message->GetName().ToString();
  if (name == dommsg::kCallResult) {
    OnCallResult(frame, message->GetArgumentList());
    return true;
  }
  if (name == dommsg::kContextGone) {
    OnContextGone(message->GetArgumentList());
    return true;
  }
  if (name == dommsg::kEvent) {
    OnDomEvent(frame, message->GetArgumentList());
    return true;
  }
  return false;
}

void DomService::OnCallResult(CefRefPtr<CefFrame> frame, CefRefPtr<CefListValue> args) {
  if (!args || args->GetSize() < 3) {
    return;
  }
  auto it = pending_calls_.find(ParseId(args->GetString(0)));
  if (it == pending_calls_.end()) {
    return;   // Duplicate reply; ignore.
  }
  const uint32_t request_id = it->second;
  pending_calls_.erase(it);

  if (!args->GetBool(1)) {
    channel_->SendError(request_id, args->GetString(2).ToString());
    return;
  }
  DomValue value;
  if (!DecodeDomValue(args->GetList(2), &value)) {
    channel_->SendError(request_id, "Failed to decode DOM result from renderer process");
    return;
  }
  if (frame) {
    RecordNodes(value, frame->GetIdentifier().ToString());
  }

  BodyWriter writer;
  WriteDomValue(writer, value);
  channel_->Send(Message{msg::kDomResult, request_id, writer.Take()});
}

// A V8 context was released: purge all handles belonging to it and notify Java
// so its Node objects transition to the invalidated state.
//
// Automatic invalidation on navigation is essential because callers may not
// explicitly close every Node before navigating; without it, handle tables would
// leak and Java Node wrappers would appear alive after their document is gone.
void DomService::OnContextGone(CefRefPtr<CefListValue> args) {
  if (!args || args->GetSize() < 1) {
    return;
  }
  const int64_t context_id = ParseId(args->GetString(0));
  for (auto it = handles_.begin(); it != handles_.end();) {
    it = it->second.context_id == context_id ? handles_.erase(it) : std::next(it);
  }
  channel_->SendEvent(msg::kDomInvalidated, BodyWriter().I64(context_id).Take());
}

// During a cross-process navigation, the old renderer process is swapped out and
// its frame disconnects before any OnContextReleased message can arrive. Tracking
// frame detachment in the browser process covers cross-process navigations, while
// kContextGone covers same-process document replacements (same-origin navigations
// and reloads) where the frame stays alive.
void DomService::OnFrameGone(const std::string& frame_id) {
  std::vector<int64_t> gone_contexts;
  for (auto it = handles_.begin(); it != handles_.end();) {
    if (it->second.frame_id != frame_id) {
      ++it;
      continue;
    }
    const int64_t context_id = it->second.context_id;
    bool known = false;
    for (int64_t seen : gone_contexts) {
      known = known || seen == context_id;
    }
    if (!known) {
      gone_contexts.push_back(context_id);
    }
    it = handles_.erase(it);
  }
  for (int64_t context_id : gone_contexts) {
    channel_->SendEvent(msg::kDomInvalidated, BodyWriter().I64(context_id).Take());
  }
}

// Forwards a registered DOM event fired on the page to Java. The field layout
// matches the DOM_EVENT section in docs/control-protocol.md and corresponds 1:1
// to the array packed by packEvent in the renderer.
void DomService::OnDomEvent(CefRefPtr<CefFrame> frame, CefRefPtr<CefListValue> args) {
  if (!args || args->GetSize() < 25) {
    return;
  }
  DomValue target;
  if (!DecodeDomValue(args->GetList(8), &target)) {
    target = DomValue::None();
  }
  // Register the event target handle so Java can invoke subsequent DOM calls on it.
  if (frame) {
    RecordNodes(target, frame->GetIdentifier().ToString());
  }

  BodyWriter writer;
  writer.I64(ParseId(args->GetString(0)))
      .Str(args->GetString(1).ToString())
      .I32(args->GetInt(2))
      .U8(args->GetBool(3) ? 1 : 0)
      .U8(args->GetBool(4) ? 1 : 0)
      .U8(args->GetBool(5) ? 1 : 0)
      .I32(args->GetInt(6))
      .I32(args->GetInt(7));
  WriteDomValue(writer, target);
  for (int i = 0; i < 10; i++) {
    writer.I32(args->GetInt(size_t(9 + i)));
  }
  writer.Str(args->GetString(19).ToString())
      .Str(args->GetString(20).ToString())
      .U8(args->GetBool(21) ? 1 : 0)
      .F64(args->GetDouble(22))
      .F64(args->GetDouble(23))
      .I32(args->GetInt(24))
      // Index 25: JSON payload for CustomEvent detail or TouchEvent touch lists; empty otherwise.
      .Str(args->GetSize() > 25 ? args->GetString(25).ToString() : std::string());
  channel_->SendEvent(msg::kDomEvent, writer.Take());
}

void DomService::RecordNodes(const DomValue& value, const std::string& frame_id) {
  switch (value.kind) {
    case DomKind::kNode:
      RecordNode(value.node, frame_id);
      break;
    case DomKind::kNodeList:
    case DomKind::kXPath:
      for (const DomNodeRef& node : value.nodes) {
        RecordNode(node, frame_id);
      }
      break;
    default:
      break;
  }
}

void DomService::RecordNode(const DomNodeRef& node, const std::string& frame_id) {
  if (node.handle != 0) {
    handles_[node.handle] = HandleLocation{frame_id, node.context_id};
  }
}

}  // namespace vlx
