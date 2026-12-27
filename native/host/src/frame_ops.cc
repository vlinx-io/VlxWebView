#include "frame_ops.h"


#include "include/cef_string_visitor.h"

#include "protocol.h"

namespace vlx {

void WriteFrameRecord(BodyWriter& writer, CefRefPtr<CefFrame> frame) {
  writer.I32(4);
  writer.Str("id").Str(frame->GetIdentifier().ToString());
  writer.Str("name").Str(frame->GetName().ToString());
  writer.Str("url").Str(frame->GetURL().ToString());
  writer.Str("main").Str(frame->IsMain() ? "1" : "0");
}

namespace {

// Delivers asynchronous CefFrame::GetSource / GetText output back to Java as a single string result.
class StringThenResult : public CefStringVisitor {
 public:
  StringThenResult(ControlChannel* channel, uint32_t request_id)
      : channel_(channel), request_id_(request_id) {}

  void Visit(const CefString& value) override {
    channel_->Send(Message{msg::kStringsResult, request_id_,
                           BodyWriter().I32(1).Str(value.ToString()).Take()});
  }

 private:
  ControlChannel* const channel_;
  const uint32_t request_id_;
  IMPLEMENT_REFCOUNTING(StringThenResult);
};

CefRefPtr<CefFrame> Resolve(CefRefPtr<CefBrowser> browser, const std::string& frame_id) {
  if (frame_id.empty()) {
    return browser->GetMainFrame();
  }
  return browser->GetFrameByIdentifier(frame_id);
}

}  // namespace

void RunFrameOp(ControlChannel* channel,
                CefRefPtr<CefBrowser> browser,
                FrameOp op,
                const std::string& frame_id,
                const std::string& argument,
                uint32_t request_id) {
  if (!browser) {
    channel->SendError(request_id, "Browser has not been created yet");
    return;
  }
  CefRefPtr<CefFrame> frame = Resolve(browser, frame_id);
  if (!frame || !frame->IsValid()) {
    channel->SendError(request_id, "Frame not found: " + frame_id);
    return;
  }
  switch (op) {
    case FrameOp::kSource:
      frame->GetSource(new StringThenResult(channel, request_id));
      return;
    case FrameOp::kText:
      frame->GetText(new StringThenResult(channel, request_id));
      return;
    case FrameOp::kInfo: {
      // Single record with three keys. See docs/control-protocol.md for the RECORDS_RESULT layout.
      BodyWriter writer;
      writer.I32(1).I32(3);
      writer.Str("name").Str(frame->GetName().ToString());
      writer.Str("url").Str(frame->GetURL().ToString());
      writer.Str("main").Str(frame->IsMain() ? "1" : "0");
      channel->Send(Message{msg::kRecordsResult, request_id, writer.Take()});
      return;
    }
    case FrameOp::kLoadUrl:
      frame->LoadURL(argument);
      channel->SendOk(request_id);
      return;
    case FrameOp::kRenderProcess: {
      CefRefPtr<CefProcessMessage> message = CefProcessMessage::Create("vlx.frame.process");
      message->GetArgumentList()->SetString(0, std::to_string(request_id));
      frame->SendProcessMessage(PID_RENDERER, message);
      return;
    }
    case FrameOp::kViewSource:
      frame->ViewSource();
      channel->SendOk(request_id);
      return;
    case FrameOp::kParent: {
      CefRefPtr<CefFrame> parent = frame->GetParent();
      BodyWriter writer;
      writer.I32(parent ? 1 : 0);
      if (parent) {
        WriteFrameRecord(writer, parent);
      }
      channel->Send(Message{msg::kRecordsResult, request_id, writer.Take()});
      return;
    }
    case FrameOp::kChildren: {
      // CEF has no direct API to list child frames; enumerate all frames and filter by parent ID.
      std::vector<CefString> ids;
      browser->GetFrameIdentifiers(ids);
      std::vector<CefRefPtr<CefFrame>> children;
      const std::string self_id = frame->GetIdentifier().ToString();
      for (const CefString& id : ids) {
        CefRefPtr<CefFrame> candidate = browser->GetFrameByIdentifier(id);
        if (!candidate || !candidate->IsValid()) {
          continue;
        }
        CefRefPtr<CefFrame> parent = candidate->GetParent();
        if (parent && parent->GetIdentifier().ToString() == self_id) {
          children.push_back(candidate);
        }
      }
      BodyWriter writer;
      writer.I32(int32_t(children.size()));
      for (const CefRefPtr<CefFrame>& child : children) {
        WriteFrameRecord(writer, child);
      }
      channel->Send(Message{msg::kRecordsResult, request_id, writer.Take()});
      return;
    }
    case FrameOp::kExecuteScript:
      frame->ExecuteJavaScript(argument, frame->GetURL(), 0);
      channel->SendOk(request_id);
      return;
    case FrameOp::kEditCommand: {
      if (argument == "copy") {
        frame->Copy();
      } else if (argument == "cut") {
        frame->Cut();
      } else if (argument == "paste") {
        frame->Paste();
      } else if (argument == "delete") {
        frame->Delete();
      } else if (argument == "selectAll") {
        frame->SelectAll();
      } else if (argument == "undo") {
        frame->Undo();
      } else if (argument == "redo") {
        frame->Redo();
      } else {
        channel->SendError(request_id, "Unsupported edit command on CefFrame: " + argument);
        return;
      }
      channel->SendOk(request_id);
      return;
    }
  }
  channel->SendError(request_id, "Unknown frame operation");
}

}  // namespace vlx
