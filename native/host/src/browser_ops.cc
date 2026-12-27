#include "browser_ops.h"

#include <cstdio>
#include <cstdlib>
#include <vector>

#include "include/cef_pack_strings.h"
#include "include/cef_resource_bundle.h"
#include "include/cef_callback.h"
#include "include/cef_client.h"
#include "include/cef_image.h"
#include "include/cef_navigation_entry.h"
#include "include/cef_preference.h"
#include "include/cef_process_message.h"
#include "include/cef_request_context.h"
#include "include/cef_task.h"
#include "include/base/cef_callback.h"
#include "include/wrapper/cef_closure_task.h"
#include "include/cef_version.h"

#include "frame_ops.h"
#include "platform.h"
#include "protocol.h"
#include "sandbox_probe.h"

namespace vlx {

#if defined(__APPLE__)
namespace {
void PlaceDevToolsWindow(std::vector<void*> before, CefRect bounds, int tries_left) {
  if (MoveNewWindows(before, bounds.x, bounds.y, bounds.width, bounds.height) > 0 || tries_left <= 0) return;
  CefPostDelayedTask(TID_UI, base::BindOnce(&PlaceDevToolsWindow, std::move(before), bounds, tries_left - 1), 50);
}
}  // namespace
#endif
namespace {

// Sends a 0x0 empty bitmap when no favicon exists, download fails, or the engine returns
// an empty image. Java interprets 0x0 as "no favicon" without needing a separate error path.
void SendEmptyBitmap(ControlChannel* channel, uint32_t request_id) {
  channel->Send(Message{msg::kBitmapResult, request_id,
                        BodyWriter().I32(0).I32(0).Bytes({}).Take()});
}

// Callback invoked when favicon download finishes. Extracts the 1x scale bitmap in
// premultiplied BGRA format, matching the pixel layout in shared memory.
class FaviconThenResult : public CefDownloadImageCallback {
 public:
  FaviconThenResult(ControlChannel* channel, uint32_t request_id)
      : channel_(channel), request_id_(request_id) {}

  void OnDownloadImageFinished(const CefString& image_url,
                               int http_status_code,
                               CefRefPtr<CefImage> image) override {
    if (!image || image->IsEmpty()) {
      SendEmptyBitmap(channel_, request_id_);
      return;
    }
    int width = 0;
    int height = 0;
    CefRefPtr<CefBinaryValue> pixels =
        image->GetAsBitmap(1.0f, CEF_COLOR_TYPE_BGRA_8888, CEF_ALPHA_TYPE_PREMULTIPLIED,
                           width, height);
    if (!pixels || width <= 0 || height <= 0) {
      SendEmptyBitmap(channel_, request_id_);
      return;
    }
    std::vector<uint8_t> bytes(pixels->GetSize());
    if (!bytes.empty()) {
      pixels->GetData(bytes.data(), bytes.size(), 0);
    }
    channel_->Send(Message{msg::kBitmapResult, request_id_,
                           BodyWriter().I32(width).I32(height).Bytes(bytes).Take()});
  }

 private:
  ControlChannel* const channel_;
  const uint32_t request_id_;
  IMPLEMENT_REFCOUNTING(FaviconThenResult);
};

// Resolves the preference manager owning a preference: checks the instance's request context
// first (Profile-level preferences such as intl.accept_languages), then falls back to the
// global manager (Local State preferences such as auth.server_allowlist). Returns nullptr if neither has it.
CefRefPtr<CefPreferenceManager> PreferenceManagerFor(CefRefPtr<CefRequestContext> context,
                                                     const std::string& name) {
  if (context && context->HasPreference(name)) {
    return context;
  }
  CefRefPtr<CefPreferenceManager> global = CefPreferenceManager::GetGlobalPreferenceManager();
  if (global && global->HasPreference(name)) {
    return global;
  }
  return nullptr;
}

// Visits navigation history entries and encodes each entry as a key-value record.
class EntriesThenResult : public CefNavigationEntryVisitor {
 public:
  EntriesThenResult(ControlChannel* channel, uint32_t request_id)
      : channel_(channel), request_id_(request_id) {}

  bool Visit(CefRefPtr<CefNavigationEntry> entry,
             bool current,
             int index,
             int total) override {
    if (total_ < 0) {
      total_ = total;
      writer_.I32(total);
    }
    writer_.I32(8);
    writer_.Str("index").Str(std::to_string(index));
    // Entries created via HTTP POST: reloading will resubmit form data, so Java uses this flag to prompt if needed.
    writer_.Str("hasPostData").Str(entry->HasPostData() ? "1" : "0");
    writer_.Str("current").Str(current ? "1" : "0");
    writer_.Str("url").Str(entry->GetURL().ToString());
    writer_.Str("originalUrl").Str(entry->GetOriginalURL().ToString());
    writer_.Str("title").Str(entry->GetTitle().ToString());
    writer_.Str("httpStatus").Str(std::to_string(entry->GetHttpStatusCode()));
    // Last completion timestamp; cef_basetime_t uses microseconds since the 1601 epoch,
    // converted here to Unix epoch microseconds (0 if never completed).
    const int64_t completed = entry->GetCompletionTime().val;
    writer_.Str("completedMicros").Str(std::to_string(completed > 0 ? completed - 11644473600000000LL : 0));
    if (index == total - 1) {
      channel_->Send(Message{msg::kRecordsResult, request_id_, writer_.Take()});
      done_ = true;
    }
    return true;
  }

  ~EntriesThenResult() override {
    // Visit is never invoked when history is empty, so send an empty record list on destruction.
    if (!done_) {
      channel_->Send(Message{msg::kRecordsResult, request_id_, BodyWriter().I32(0).Take()});
    }
  }

 private:
  ControlChannel* const channel_;
  const uint32_t request_id_;
  BodyWriter writer_;
  int total_ = -1;
  bool done_ = false;
  IMPLEMENT_REFCOUNTING(EntriesThenResult);
};

// Shared completion callback for operations (such as clearing HTTP auth credentials) that reply OK when finished.
class CompletionThenOk : public CefCompletionCallback {
 public:
  CompletionThenOk(ControlChannel* channel, uint32_t request_id)
      : channel_(channel), request_id_(request_id) {}

  void OnComplete() override { channel_->SendOk(request_id_); }

 private:
  ControlChannel* const channel_;
  const uint32_t request_id_;
  IMPLEMENT_REFCOUNTING(CompletionThenOk);
};

}  // namespace

void RunPreferenceOp(ControlChannel* channel,
                     CefRefPtr<CefRequestContext> context,
                     BrowserOp op,
                     const std::string& argument,
                     uint32_t request_id) {
  switch (op) {
    case BrowserOp::kPrefGet: {
      CefRefPtr<CefPreferenceManager> prefs = PreferenceManagerFor(context, argument);
      BodyWriter writer;
      if (!prefs) {
        writer.I32(0);
      } else {
        // Format booleans, integers, and floats as text since the Java side exchanges string values.
        CefRefPtr<CefValue> value = prefs->GetPreference(argument);
        std::string text;
        if (value) {
          switch (value->GetType()) {
            case VTYPE_STRING: text = value->GetString().ToString(); break;
            case VTYPE_BOOL: text = value->GetBool() ? "true" : "false"; break;
            case VTYPE_INT: text = std::to_string(value->GetInt()); break;
            case VTYPE_DOUBLE: text = std::to_string(value->GetDouble()); break;
            default: break;
          }
        }
        writer.I32(1).Str(text);
      }
      channel->Send(Message{msg::kStringsResult, request_id, writer.Take()});
      return;
    }
    case BrowserOp::kPrefSet: {
      const size_t split = argument.find('\n');
      const std::string name = argument.substr(0, split);
      const std::string text = split == std::string::npos ? std::string() : argument.substr(split + 1);
      CefRefPtr<CefPreferenceManager> prefs = PreferenceManagerFor(context, name);
      if (!prefs) {
        channel->SendError(request_id, "Preference '" + name + "' does not exist in this Chromium version");
        return;
      }
      if (!prefs->CanSetPreference(name)) {
        channel->SendError(request_id, "Preference '" + name + "' cannot be modified");
        return;
      }
      // Preferences are strongly typed: convert the string value to match the existing preference type,
      // otherwise Chromium rejects it ("Trying to set a preference of type BOOLEAN to value of type STRING").
      CefRefPtr<CefValue> current = prefs->GetPreference(name);
      CefRefPtr<CefValue> value = CefValue::Create();
      switch (current ? current->GetType() : VTYPE_STRING) {
        case VTYPE_BOOL:
          value->SetBool(text == "true" || text == "1");
          break;
        case VTYPE_INT:
          value->SetInt(int(strtol(text.c_str(), nullptr, 10)));
          break;
        case VTYPE_DOUBLE:
          value->SetDouble(strtod(text.c_str(), nullptr));
          break;
        default:
          value->SetString(text);
          break;
      }
      CefString error;
      if (!prefs->SetPreference(name, value, error)) {
        channel->SendError(request_id, "Failed to set preference '" + name + "': " + error.ToString());
        return;
      }
      channel->SendOk(request_id);
      return;
    }
    default:
      channel->SendError(request_id, "Not a preference operation");
      return;
  }
}

void RunBrowserOp(ControlChannel* channel,
                  CefRefPtr<CefBrowser> browser,
                  BrowserOp op,
                  const std::string& argument,
                  const std::string& favicon_url,
                  uint32_t request_id) {
  if (op == BrowserOp::kVersion) {
    BodyWriter writer;
    writer.I32(1).I32(2);
    writer.Str("cef").Str(CEF_VERSION);
    writer.Str("chromium").Str(std::to_string(CHROME_VERSION_MAJOR) + "." +
                               std::to_string(CHROME_VERSION_MINOR) + "." +
                               std::to_string(CHROME_VERSION_BUILD) + "." +
                               std::to_string(CHROME_VERSION_PATCH));
    channel->Send(Message{msg::kRecordsResult, request_id, writer.Take()});
    return;
  }
  if (op == BrowserOp::kRepostTexts) {
    // Localized strings used by Chromium's built-in "Confirm Form Resubmission" dialog in the current UI locale.
    CefRefPtr<CefResourceBundle> bundle = CefResourceBundle::GetGlobal();
    auto text = [&bundle](int id) { return bundle ? bundle->GetLocalizedString(id).ToString() : std::string(); };
    BodyWriter writer;
    writer.I32(1).I32(4);
    writer.Str("title").Str(text(IDS_HTTP_POST_WARNING_TITLE));
    writer.Str("message").Str(text(IDS_HTTP_POST_WARNING));
    writer.Str("repost").Str(text(IDS_HTTP_POST_WARNING_RESEND));
    writer.Str("cancel").Str(text(IDS_CANCEL));
    channel->Send(Message{msg::kRecordsResult, request_id, writer.Take()});
    return;
  }
  if (!browser) {
    channel->SendError(request_id, "Browser has not been created yet");
    return;
  }
  switch (op) {
    case BrowserOp::kDownloadUrl:
      browser->GetHost()->StartDownload(argument);
      channel->SendOk(request_id);
      return;
    case BrowserOp::kCloseWithBeforeUnload:
      // Pass force_close = false so any registered beforeunload handler runs first
      // (routed through the JS_DIALOG handler).
      browser->GetHost()->CloseBrowser(false);
      channel->SendOk(request_id);
      return;
    case BrowserOp::kClearHttpAuth:
      browser->GetHost()->GetRequestContext()->ClearHttpAuthCredentials(
          new CompletionThenOk(channel, request_id));
      return;
    case BrowserOp::kNavigationEntries:
      browser->GetHost()->GetNavigationEntries(new EntriesThenResult(channel, request_id),
                                               false);
      return;
    case BrowserOp::kFavicon:
      if (favicon_url.empty()) {
        SendEmptyBitmap(channel, request_id);
        return;
      }
      // Pass is_favicon = true so cookies are neither sent nor stored via Set-Cookie.
      // Pass max_image_size = 0 (unlimited) to receive the original image size fetched by the engine.
      browser->GetHost()->DownloadImage(favicon_url, true, 0, false,
                                        new FaviconThenResult(channel, request_id));
      return;
    case BrowserOp::kPrefGet:
    case BrowserOp::kPrefSet:
      RunPreferenceOp(channel, browser->GetHost()->GetRequestContext(), op, argument, request_id);
      return;
    case BrowserOp::kFocusedFrame: {
      CefRefPtr<CefFrame> frame = browser->GetFocusedFrame();
      BodyWriter writer;
      writer.I32(frame && frame->IsValid() ? 1 : 0);
      if (frame && frame->IsValid()) {
        WriteFrameRecord(writer, frame);
      }
      channel->Send(Message{msg::kRecordsResult, request_id, writer.Take()});
      return;
    }
    case BrowserOp::kAllFrames: {
      std::vector<CefString> ids;
      browser->GetFrameIdentifiers(ids);
      std::vector<CefRefPtr<CefFrame>> frames;
      CefRefPtr<CefFrame> main = browser->GetMainFrame();
      if (main) {
        frames.push_back(main);
      }
      for (const CefString& id : ids) {
        CefRefPtr<CefFrame> frame = browser->GetFrameByIdentifier(id);
        if (frame && frame->IsValid() && !frame->IsMain()) {
          frames.push_back(frame);
        }
      }
      BodyWriter writer;
      writer.I32(int32_t(frames.size()));
      for (const CefRefPtr<CefFrame>& frame : frames) {
        WriteFrameRecord(writer, frame);
      }
      channel->Send(Message{msg::kRecordsResult, request_id, writer.Take()});
      return;
    }
    case BrowserOp::kOpenExternal:
      // Log the external URL handed off to the OS since the launched target app is opaque to the host.
      fprintf(stderr, "[vlxhost] Opening external URL via OS: %s\n", argument.c_str());
      if (!OpenExternalUrl(argument)) {
        channel->SendError(request_id, "OS failed to open URL: " + argument);
        return;
      }
      channel->SendOk(request_id);
      return;
    case BrowserOp::kShowDevTools: {
      // By passing a non-windowless CefWindowInfo, CEF opens a native top-level window
      // for DevTools even when the inspected browser runs in OSR mode (matching cefclient).
      // Window bounds are computed on the Java side and passed in argument.
      CefWindowInfo window_info;
      int x = 0, y = 0, w = 0, h = 0;
      if (sscanf(argument.c_str(), "%d,%d,%d,%d", &x, &y, &w, &h) == 4 && w > 0 && h > 0) {
        window_info.bounds = CefRect(x, y, w, h);
      }
      CefBrowserSettings settings;
#if defined(__APPLE__)
      // In Chrome runtime style on macOS, CEF ignores window_info.bounds and opens DevTools
      // at the default position on the primary display. Poll every 50 ms (up to 2 s) to locate
      // the newly created window and move it to the requested bounds.
      const std::vector<void*> before = TopLevelWindows();
#endif
      browser->GetHost()->ShowDevTools(window_info, CefRefPtr<CefClient>(), settings, CefPoint());
#if defined(__APPLE__)
      if (w > 0 && h > 0) PlaceDevToolsWindow(before, CefRect(x, y, w, h), 40);
#endif
      channel->SendOk(request_id);
      return;
    }
    case BrowserOp::kCloseDevTools:
      browser->GetHost()->CloseDevTools();
      channel->SendOk(request_id);
      return;
    case BrowserOp::kHasDevTools:
      channel->Send(Message{msg::kBoolResult, request_id,
                            BodyWriter().U8(browser->GetHost()->HasDevTools() ? 1 : 0).Take()});
      return;
    case BrowserOp::kSetHidden:
      browser->GetHost()->WasHidden(argument == "1");
      if (argument != "1") {
        // Becoming visible again does not guarantee a new frame for static pages, and if the view
        // was resized while hidden the newly allocated framebuffer may still be blank. Explicitly
        // invalidate the view, and schedule two delayed retries in case the compositor drops the
        // initial invalidation while waking up.
        browser->GetHost()->Invalidate(PET_VIEW);
        for (int delay : {100, 400}) {
          CefPostDelayedTask(TID_UI, base::BindOnce([](CefRefPtr<CefBrowser> target) {
            if (target->IsValid()) target->GetHost()->Invalidate(PET_VIEW);
          }, browser), delay);
        }
      }
      channel->SendOk(request_id);
      return;
    case BrowserOp::kSandboxProbe: {
      CefRefPtr<CefFrame> frame = browser->GetMainFrame();
      if (!frame || !frame->IsValid()) {
        channel->SendError(request_id, "Main frame does not have an active renderer process yet");
        return;
      }
      CefRefPtr<CefProcessMessage> message = CefProcessMessage::Create(sandboxmsg::kProbe);
      message->GetArgumentList()->SetString(0, std::to_string(request_id));
      message->GetArgumentList()->SetString(1, argument);
      frame->SendProcessMessage(PID_RENDERER, message);
      return;
    }
    case BrowserOp::kVersion:
    case BrowserOp::kRepostTexts:
      return;  // Handled above.
  }
  channel->SendError(request_id, "Unrecognized browser operation");
}

}  // namespace vlx
