#include "capture_shim.h"


#include <cstdlib>

#include "platform.h"
#include "v8_scope.h"

namespace vlx {
namespace {

// Internal V8 native function name. Not exposed on the global object -- passed only as an
// argument into the shim closure.
constexpr char kNativeFunctionName[] = "vlxCaptureNative";

// JavaScript shim that wraps navigator.mediaDevices.getDisplayMedia using the injected native bridge.
//
// Execution flow:
//
// 1. When the page calls getDisplayMedia, the shim asks the host which source to capture and
//    receives a decision object.
// 2. If a specific source is chosen, it calls getUserMedia with Chromium's desktop capture
//    constraints (`chromeMediaSource: 'desktop'` and `chromeMediaSourceId: '<sourceId>'`),
//    which media_access_query.cc passes to DesktopMediaID::Parse. For system loopback audio,
//    `chromeMediaSource: 'desktop'` is set on the audio constraint as well.
// 3. Once the stream is acquired, it is tracked in `sessions` and reported to the host as
//    started. When all tracks end naturally or are stopped by the host/page, the session is
//    removed and reported as ended.
//
// When the decision delegates to the engine's default behavior, the original getDisplayMedia
// is invoked directly (capturing the primary screen). When denied, a NotAllowedError is thrown,
// matching standard user cancellation behavior.
constexpr char kShimSource[] = R"JS(
(function (nativeCall) {
  var devices = navigator.mediaDevices;
  if (!devices || typeof devices.getDisplayMedia !== 'function'
      || typeof devices.getUserMedia !== 'function') {
    return;
  }
  var originalDisplay = devices.getDisplayMedia.bind(devices);
  var originalUser = devices.getUserMedia.bind(devices);
  var sessions = Object.create(null);

  // Extracts a numeric value from flat or object constraints such as { width: 1920 } or
  // { width: { ideal: 1920 } }, since legacy mandatory constraints only accept plain numbers.
  function number(value) {
    if (typeof value === 'number') { return value; }
    if (value && typeof value === 'object') {
      var candidate = value.exact !== undefined ? value.exact
          : (value.ideal !== undefined ? value.ideal : value.max);
      if (typeof candidate === 'number') { return candidate; }
    }
    return 0;
  }

  // Translates modern MediaTrackConstraints into legacy mandatory desktop constraints.
  //
  // When using chromeMediaSourceId, Chromium ignores modern width/height/frameRate properties
  // and reads only mandatory maxWidth/maxHeight/maxFrameRate; without this translation, explicit
  // resolution or frame-rate requests from the page would silently fall back to defaults.
  function mandatoryFrom(video, sourceId) {
    var out = { chromeMediaSource: 'desktop', chromeMediaSourceId: sourceId };
    if (!video || typeof video !== 'object') { return out; }
    var width = number(video.width);
    var height = number(video.height);
    var rate = number(video.frameRate);
    if (width > 0) { out.maxWidth = width; }
    if (height > 0) { out.maxHeight = height; }
    if (rate > 0) { out.maxFrameRate = rate; }
    return out;
  }

  function finish(sessionId) {
    if (!sessions[sessionId]) {
      return;
    }
    delete sessions[sessionId];
    nativeCall('ended', [String(sessionId)]);
  }

  function allEnded(stream) {
    return stream.getTracks().every(function (item) { return item.readyState === 'ended'; });
  }

  function track(sessionId, stream) {
    sessions[sessionId] = stream;
    var tracks = stream.getTracks();
    var audio = false;
    for (var i = 0; i < tracks.length; i++) {
      var item = tracks[i];
      if (item.kind === 'audio') {
        audio = true;
      }
      // Fired when capture is terminated externally (e.g., OS sharing banner stop or device removal).
      item.addEventListener('ended', function () {
        if (allEnded(stream)) { finish(sessionId); }
      });
      // Per spec, calling track.stop() from page script does NOT fire the 'ended' event.
      // Wrap stop() so host session tracking terminates cleanly when the page stops sharing itself.
      item.stop = (function (original, self) {
        return function () {
          original.call(self);
          if (allEnded(stream)) { finish(sessionId); }
        };
      })(item.stop, item);
    }
    nativeCall('started', [String(sessionId), audio ? '1' : '0']);
    return stream;
  }

  nativeCall('ready', [function (sessionId) {
    var stream = sessions[sessionId];
    if (!stream) {
      return;
    }
    // Calls the wrapped stop() method above, which automatically emits the 'ended' notification.
    stream.getTracks().forEach(function (item) { item.stop(); });
  }]);

  devices.getDisplayMedia = function (constraints) {
    var wanted = constraints || {};
    // Record session ID only after approval so explicit handler denials are not reported as failures.
    var session = '';
    return nativeCall('request', [wanted.audio ? '1' : '0']).then(function (answer) {
      if (answer.action === 1) {
        var denied = new Error('Screen capture request denied by handler');
        denied.name = 'NotAllowedError';
        throw denied;
      }
      session = answer.session;
      if (answer.action === 2) {
        return originalDisplay(wanted).then(function (stream) {
          return track(session, stream);
        });
      }
      var video = { mandatory: mandatoryFrom(wanted.video, answer.source) };
      var audio = answer.audio
          ? { mandatory: { chromeMediaSource: 'desktop' } }
          : false;
      return originalUser({ audio: audio, video: video }).then(function (stream) {
        return track(session, stream);
      });
    }).catch(function (error) {
      if (session) {
        nativeCall('failed', [session,
                              String(error && error.name ? error.name : 'Error'),
                              String(error && error.message ? error.message : error)]);
      }
      throw error;
    });
  };
})
)JS";

int64_t ParseId(const CefString& text) {
  return std::strtoll(text.ToString().c_str(), nullptr, 10);
}

std::string StringArg(const CefV8ValueList& arguments, size_t index) {
  if (index >= arguments.size() || !arguments[index]->IsString()) {
    return std::string();
  }
  return arguments[index]->GetStringValue().ToString();
}

}  // namespace

CaptureShim::CaptureShim() {
  // Process identity is established after zygote fork; do not cache namespace PID in the constructor.
  id_salt_ = 0;
}

void CaptureShim::OnContextCreated(CefRefPtr<CefFrame> frame,
                                   CefRefPtr<CefV8Context> context) {
  id_salt_ = RendererHandleSalt(frame->GetIdentifier().ToString());
  ScopedContext scope(context);
  if (!scope.ok()) {
    return;
  }
  CefRefPtr<CefV8Value> factory;
  CefRefPtr<CefV8Exception> exception;
  if (!context->Eval(kShimSource, "vlx://capture", 0, factory, exception) || !factory
      || !factory->IsFunction()) {
    return;
  }
  CefV8ValueList args;
  args.push_back(CefV8Value::CreateFunction(kNativeFunctionName, this));
  factory->ExecuteFunction(nullptr, args);
}

void CaptureShim::OnContextReleased(CefRefPtr<CefV8Context> context) {
  for (auto it = requests_.begin(); it != requests_.end();) {
    it = it->second.context && it->second.context->IsSame(context) ? requests_.erase(it)
                                                                  : std::next(it);
  }
  for (auto it = installed_.begin(); it != installed_.end();) {
    it = it->second.context && it->second.context->IsSame(context) ? installed_.erase(it)
                                                                  : std::next(it);
  }
}

bool CaptureShim::OnProcessMessage(CefRefPtr<CefFrame> frame,
                                   const std::string& name,
                                   CefRefPtr<CefListValue> args) {
  if (name == capmsg::kAnswer) {
    if (!args || args->GetSize() < 5) {
      return true;
    }
    const int64_t call_id = ParseId(args->GetString(0));
    auto it = requests_.find(call_id);
    if (it == requests_.end()) {
      return true;   // Context was already released and its Promise discarded; normal race.
    }
    PendingRequest pending = it->second;
    requests_.erase(it);

    ScopedContext scope(pending.context);
    if (!scope.ok()) {
      return true;
    }
    CefRefPtr<CefV8Value> answer = CefV8Value::CreateObject(nullptr, nullptr);
    answer->SetValue("action", CefV8Value::CreateInt(args->GetInt(1)),
                     V8_PROPERTY_ATTRIBUTE_NONE);
    answer->SetValue("source", CefV8Value::CreateString(args->GetString(2)),
                     V8_PROPERTY_ATTRIBUTE_NONE);
    answer->SetValue("audio", CefV8Value::CreateBool(args->GetBool(3)),
                     V8_PROPERTY_ATTRIBUTE_NONE);
    answer->SetValue("session", CefV8Value::CreateString(args->GetString(4)),
                     V8_PROPERTY_ATTRIBUTE_NONE);
    pending.promise->ResolvePromise(answer);
    return true;
  }

  if (name == capmsg::kStop) {
    if (!args || args->GetSize() < 1) {
      return true;
    }
    const CefString session = args->GetString(0);
    for (auto& entry : installed_) {
      ScopedContext scope(entry.second.context);
      if (!scope.ok() || !entry.second.stopCallback) {
        continue;
      }
      CefV8ValueList call_args;
      call_args.push_back(CefV8Value::CreateString(session));
      entry.second.stopCallback->ExecuteFunction(nullptr, call_args);
    }
    return true;
  }

  return false;
}

bool CaptureShim::Execute(const CefString& name,
                          CefRefPtr<CefV8Value> object,
                          const CefV8ValueList& arguments,
                          CefRefPtr<CefV8Value>& retval,
                          CefString& exception) {
  if (name.ToString() != kNativeFunctionName) {
    return false;
  }
  if (arguments.size() < 2 || !arguments[0]->IsString() || !arguments[1]->IsArray()) {
    exception = "Invalid arguments for internal capture call";
    return true;
  }
  const std::string operation = arguments[0]->GetStringValue().ToString();

  CefRefPtr<CefV8Context> context = CefV8Context::GetCurrentContext();
  CefRefPtr<CefFrame> frame = context ? context->GetFrame() : nullptr;
  if (!frame) {
    exception = "Call is not associated with any frame";
    return true;
  }

  // Registers the per-context stop callback once the shim finishes installing so the host can terminate sessions.
  if (operation == "ready") {
    CefRefPtr<CefV8Value> list = arguments[1];
    if (list->GetArrayLength() > 0 && list->GetValue(0)->IsFunction()) {
      installed_[next_installed_++] = Installed{list->GetValue(0), context};
    }
    return true;
  }

  CefRefPtr<CefV8Value> list = arguments[1];
  CefV8ValueList unpacked;
  for (int i = 0; i < list->GetArrayLength(); i++) {
    unpacked.push_back(list->GetValue(i));
  }

  if (operation == "request") {
    if (id_salt_ == 0) {
      id_salt_ = RendererHandleSalt(frame->GetIdentifier().ToString());
    }
    CefRefPtr<CefV8Value> promise = CefV8Value::CreatePromise();
    const int64_t call_id = id_salt_ | (next_call_++);
    requests_[call_id] = PendingRequest{promise, context};

    CefRefPtr<CefProcessMessage> message = CefProcessMessage::Create(capmsg::kRequest);
    message->GetArgumentList()->SetString(0, std::to_string(call_id));
    message->GetArgumentList()->SetString(1, StringArg(unpacked, 0));
    frame->SendProcessMessage(PID_BROWSER, message);
    retval = promise;
    return true;
  }

  if (operation == "started") {
    CefRefPtr<CefProcessMessage> message = CefProcessMessage::Create(capmsg::kStarted);
    message->GetArgumentList()->SetString(0, StringArg(unpacked, 0));
    message->GetArgumentList()->SetString(1, StringArg(unpacked, 1));
    frame->SendProcessMessage(PID_BROWSER, message);
    return true;
  }

  if (operation == "ended") {
    CefRefPtr<CefProcessMessage> message = CefProcessMessage::Create(capmsg::kEnded);
    message->GetArgumentList()->SetString(0, StringArg(unpacked, 0));
    frame->SendProcessMessage(PID_BROWSER, message);
    return true;
  }

  if (operation == "failed") {
    CefRefPtr<CefProcessMessage> message = CefProcessMessage::Create(capmsg::kFailed);
    message->GetArgumentList()->SetString(0, StringArg(unpacked, 0));
    message->GetArgumentList()->SetString(1, StringArg(unpacked, 1));
    message->GetArgumentList()->SetString(2, StringArg(unpacked, 2));
    frame->SendProcessMessage(PID_BROWSER, message);
    return true;
  }

  exception = "Unrecognized internal capture operation: " + operation;
  return true;
}

}  // namespace vlx
