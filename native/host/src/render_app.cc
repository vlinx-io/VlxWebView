#include "render_app.h"


#include <cstdlib>
#include <functional>
#include <iterator>
#include <utility>

#include "include/cef_command_line.h"
#include "include/cef_parser.h"
#include "include/cef_process_message.h"
#include "include/cef_scheme.h"

#include "platform.h"
#include "sandbox_probe.h"
#include "sync_call.h"

#include "v8_scope.h"

namespace vlx {
namespace {

// Injected bridge script. Given a native function, returns a Proxy where reading any
// property yields a function that forwards the call to Java.
//
// Why a Proxy instead of binding functions by name: Java can register new functions at
// any time, while cross-site navigations spawn a brand-new renderer process that knows
// nothing about prior registrations. A Proxy avoids synchronizing the registered-name
// set to every renderer; calls to unregistered names receive an error from Java and
// reject the Promise cleanly.
constexpr char kInjectSource[] = R"JS(
(function (nativeCall) {
  var reserved = { then: 1, catch: 1, finally: 1, toJSON: 1, constructor: 1,
                   prototype: 1, valueOf: 1, toString: 1, inspect: 1 };
  return new Proxy(Object.create(null), {
    get: function (target, prop) {
      if (typeof prop !== 'string' || reserved[prop] === 1) {
        return undefined;
      }
      return function () {
        return nativeCall(prop, Array.prototype.slice.call(arguments));
      };
    },
    has: function () { return true; }
  });
})
)JS";

// Name of the native V8 function. Pages cannot see it directly and call it only via the Proxy.
constexpr char kNativeFunctionName[] = "vlxNativeCall";

// Capture the primitive unboxer before page scripts can replace it. CEF retains
// Symbol as an object, while Java's JsSymbol must restore the original primitive.
constexpr char kSymbolBridgeSource[] = R"JS(
(function () {
  var apply = Reflect.apply, valueOf = Symbol.prototype.valueOf;
  return function (fn, self, args, symbols) {
    for (var i = 0; i < args.length; ++i) {
      if (symbols[i]) args[i] = apply(valueOf, args[i], []);
    }
    return apply(fn, self, args);
  };
})()
)JS";

// Proxy for a Java object exposed to the page: reading any property yields a function
// that synchronously invokes the matching Java method, returning the value directly or
// rethrowing any Java exception synchronously. Calls starting with \0java are recognized
// on the Java side. When isFunction is true, the proxy itself is callable (JsFunctionCallback)
// and dispatches to \0invoke. Uses an arrow function as target because a normal function's
// prototype is non-configurable, which would violate Proxy invariants when get returns undefined.
constexpr char kJavaProxySource[] = R"JS(
(function (syncCall, id, isFunction) {
  var reserved = { then: 1, catch: 1, finally: 1, toJSON: 1, constructor: 1,
                   prototype: 1, valueOf: 1, toString: 1, inspect: 1 };
  var slice = Array.prototype.slice;
  function call(method, args) {
    return syncCall('\u0000java', [id, method].concat(slice.call(args)));
  }
  var handler = {
    get: function (target, prop) {
      if (typeof prop !== 'string' || reserved[prop] === 1) {
        return undefined;
      }
      return function () { return call(prop, arguments); };
    },
    has: function () { return true; }
  };
  if (isFunction) {
    handler.apply = function (target, self, args) { return call('\u0000invoke', args); };
  }
  return new Proxy(isFunction ? (() => {}) : Object.create(null), handler);
})
)JS";

// Synchronous JavaScript-to-Java bridge: issues a synchronous XHR to the host's internal
// vlxsync scheme, where the browser process forwards the call to Java and writes the reply
// as the response body. Because the renderer main thread cannot block waiting for process
// messages (which dispatch on that same thread), synchronous XHR is the built-in mechanism
// for pausing execution until the browser process replies. XMLHttpRequest is captured at
// context creation before page scripts run, so later page overrides do not affect it.
constexpr char kSyncCallSource[] = R"JS(
(function (encode, decode) {
  var X = XMLHttpRequest, P = X.prototype, apply = Reflect.apply;
  var open = P.open, send = P.send;
  var text = Object.getOwnPropertyDescriptor(P, 'responseText').get;
  var status = Object.getOwnPropertyDescriptor(P, 'status').get;
  return function (name, args) {
    var body = encode(name, args);
    var x = new X();
    apply(open, x, ['POST', 'vlxsync://call/', false]);
    apply(send, x, [body]);
    if (apply(status, x, []) !== 200) {
      throw new Error('Java call failed');
    }
    return decode(apply(text, x, []));
  };
})
)JS";

constexpr char kSyncEncodeName[] = "vlxSyncEncode";
constexpr char kSyncDecodeName[] = "vlxSyncDecode";

// Reports the outcome of a page Promise back to the browser process. Used for both .then callbacks.
class PromiseSink : public CefV8Handler {
 public:
  PromiseSink(CefRefPtr<CefFrame> frame, std::string subscription, bool fulfilled,
              std::function<JsValue(CefRefPtr<CefV8Context>, CefRefPtr<CefV8Value>)> convert)
      : frame_(frame), subscription_(std::move(subscription)), fulfilled_(fulfilled),
        convert_(std::move(convert)) {}

  bool Execute(const CefString& name,
               CefRefPtr<CefV8Value> object,
               const CefV8ValueList& arguments,
               CefRefPtr<CefV8Value>& retval,
               CefString& exception) override {
    CefRefPtr<CefV8Value> value = arguments.empty() ? CefV8Value::CreateUndefined() : arguments[0];
    CefRefPtr<CefProcessMessage> message = CefProcessMessage::Create(jsmsg::kPromise);
    CefRefPtr<CefListValue> list = message->GetArgumentList();
    list->SetString(0, subscription_);
    list->SetBool(1, fulfilled_);
    list->SetList(2, EncodeJsValue(convert_(CefV8Context::GetCurrentContext(), value)));
    frame_->SendProcessMessage(PID_BROWSER, message);
    // Preserve the original Promise outcome for chained Promises: pass through value or rethrow.
    if (fulfilled_) {
      retval = value;
    } else {
      exception = value->IsString() ? value->GetStringValue() : CefString("rejected");
    }
    return true;
  }

 private:
  CefRefPtr<CefFrame> frame_;
  std::string subscription_;
  bool fulfilled_;
  std::function<JsValue(CefRefPtr<CefV8Context>, CefRefPtr<CefV8Value>)> convert_;
  IMPLEMENT_REFCOUNTING(PromiseSink);
};

// Java Promise handler that returns a Promise via the existing Java call path for V8 chaining.
class PromiseCallback : public CefV8Handler {
 public:
  using Invoke = std::function<bool(const CefV8ValueList&, CefRefPtr<CefV8Value>&, CefString&)>;
  explicit PromiseCallback(Invoke invoke) : invoke_(std::move(invoke)) {}
  bool Execute(const CefString&, CefRefPtr<CefV8Value>, const CefV8ValueList& arguments,
               CefRefPtr<CefV8Value>& retval, CefString& exception) override {
    return invoke_(arguments, retval, exception);
  }
 private:
  Invoke invoke_;
  IMPLEMENT_REFCOUNTING(PromiseCallback);
};

int64_t ParseId(const CefString& text) {
  return std::strtoll(text.ToString().c_str(), nullptr, 10);
}

std::vector<std::string> DecodeInjectList(const std::string& joined) {
  std::vector<std::string> out;
  size_t start = 0;
  while (!joined.empty() && start <= joined.size()) {
    size_t comma = joined.find(',', start);
    std::string item = joined.substr(start, comma == std::string::npos ? std::string::npos : comma - start);
    if (!item.empty()) {
      CefRefPtr<CefBinaryValue> bytes = CefBase64Decode(item);
      if (bytes && bytes->GetSize() > 0) {
        std::string text(bytes->GetSize(), '\0');
        bytes->GetData(text.data(), text.size(), 0);
        out.push_back(text);
      }
    }
    if (comma == std::string::npos) {
      break;
    }
    start = comma + 1;
  }
  return out;
}

// Stylesheet injection: document.head may not exist before parsing begins, so defer to DOMContentLoaded.
constexpr char kInjectCssSource[] = R"JS(
(function (css) {
  function add() {
    var s = document.createElement('style');
    s.setAttribute('data-vlx-injected', '');
    s.textContent = css;
    (document.head || document.documentElement).appendChild(s);
  }
  if (document.head || document.documentElement) { add(); }
  else { document.addEventListener('DOMContentLoaded', add); }
})
)JS";

}  // namespace

void RenderApp::OnRegisterCustomSchemes(CefRawPtr<CefSchemeRegistrar> registrar) {
  RegisterSyncCallScheme(registrar);
  CefRefPtr<CefCommandLine> command_line = CefCommandLine::GetGlobalCommandLine();
  if (!command_line || !command_line->HasSwitch("vlx-scheme")) {
    return;
  }
  // Comma-separated list because a command-line switch can hold only a single value.
  const std::string joined = command_line->GetSwitchValue("vlx-scheme").ToString();
  size_t start = 0;
  while (start <= joined.size()) {
    size_t comma = joined.find(',', start);
    std::string name =
        joined.substr(start, comma == std::string::npos ? std::string::npos : comma - start);
    if (!name.empty()) {
      // Options must match the browser process registration (see main.mm); mismatches cause CORS failures.
      registrar->AddCustomScheme(name, CEF_SCHEME_OPTION_STANDARD | CEF_SCHEME_OPTION_SECURE |
                                           CEF_SCHEME_OPTION_CORS_ENABLED |
                                           CEF_SCHEME_OPTION_FETCH_ENABLED);
    }
    if (comma == std::string::npos) {
      break;
    }
    start = comma + 1;
  }
}

RenderApp::RenderApp() {
  object_name_ = "vlx";
  // Leave identity unset initially; OnContextCreated computes the renderer salt after zygote fork.
  // Linux uses CEF child_id while other platforms use the OS PID to avoid cross-process handle collisions.
  id_salt_ = 0;
}

// Command-line switches are only populated after CefExecuteProcess initializes; reading them
// in the constructor returns empty values and silently drops injection config and object name.
void RenderApp::OnWebKitInitialized() {
  CefRefPtr<CefCommandLine> command_line = CefCommandLine::GetGlobalCommandLine();
  if (command_line && command_line->HasSwitch("vlx-js-object")) {
    object_name_ = command_line->GetSwitchValue("vlx-js-object").ToString();
  }
  if (object_name_.empty()) {
    object_name_ = "vlx";
  }
  // Injection rules arrive via command line: semicolon-separated entries of "<browserId>:<js>:<css>",
  // where js and css are comma-separated base64 strings; later updates arrive via process messages.
  if (command_line) {
    std::string all = command_line->GetSwitchValue("vlx-inject-browsers").ToString();
    size_t start = 0;
    while (start < all.size()) {
      size_t end = all.find(';', start);
      std::string entry = all.substr(start, end == std::string::npos ? std::string::npos : end - start);
      size_t first = entry.find(':');
      size_t second = first == std::string::npos ? std::string::npos : entry.find(':', first + 1);
      if (second != std::string::npos) {
        Injections& injections = injections_[atoi(entry.substr(0, first).c_str())];
        injections.js = DecodeInjectList(entry.substr(first + 1, second - first - 1));
        injections.css = DecodeInjectList(entry.substr(second + 1));
      }
      if (end == std::string::npos) break;
      start = end + 1;
    }
  }
}

void RenderApp::OnContextCreated(CefRefPtr<CefBrowser> browser,
                                 CefRefPtr<CefFrame> frame,
                                 CefRefPtr<CefV8Context> context) {
  // Obtain the renderer's CEF identity after zygote fork instead of inheriting the zygote's PID salt.
  id_salt_ = RendererHandleSalt(frame->GetIdentifier().ToString());
  // Build the DOM native-method table before page scripts run so built-in prototypes are pristine.
  dom_.OnContextCreated(frame, context);
  // Install the capture shim early before page scripts can cache getDisplayMedia.
  capture_->OnContextCreated(frame, context);

  ScopedContext scope(context);
  if (!scope.ok()) {
    return;
  }

  CefRefPtr<CefV8Value> factory;
  CefRefPtr<CefV8Exception> exception;
  CefRefPtr<CefV8Value> symbol_bridge;
  if (context->Eval(kSymbolBridgeSource, "vlx://symbol-bridge", 0,
                    symbol_bridge, exception) && symbol_bridge && symbol_bridge->IsFunction()) {
    symbol_bridges_.push_back(SymbolBridge{context, symbol_bridge});
  }
  CefRefPtr<CefV8Value> sync_factory;
  if (context->Eval(kSyncCallSource, "vlx://sync-call", 0, sync_factory, exception) && sync_factory &&
      sync_factory->IsFunction()) {
    CefRefPtr<CefV8Value> caller = sync_factory->ExecuteFunction(nullptr, CefV8ValueList{
        CefV8Value::CreateFunction(kSyncEncodeName, this),
        CefV8Value::CreateFunction(kSyncDecodeName, this)});
    if (caller && caller->IsFunction()) sync_callers_.push_back(SyncCaller{context, caller});
  }
  if (!context->Eval(kInjectSource, "vlx://inject", 0, factory, exception) || !factory ||
      !factory->IsFunction()) {
    return;
  }

  CefV8ValueList args;
  args.push_back(CefV8Value::CreateFunction(kNativeFunctionName, this));
  CefRefPtr<CefV8Value> injected = factory->ExecuteFunction(nullptr, args);
  if (!injected) {
    return;
  }
  context->GetGlobal()->SetValue(object_name_, injected, V8_PROPERTY_ATTRIBUTE_DONTDELETE);
  ApplyInjections(browser->GetIdentifier(), context);
}

void RenderApp::ApplyInjections(int browser_id, CefRefPtr<CefV8Context> context) {
  auto found = injections_.find(browser_id);
  if (found == injections_.end()) {
    return;
  }
  for (const std::string& code : found->second.js) {
    CefRefPtr<CefV8Value> retval;
    CefRefPtr<CefV8Exception> exception;
    context->Eval(code, "vlx://inject-js", 0, retval, exception);
  }
  for (const std::string& css : found->second.css) {
    CefRefPtr<CefV8Value> fn;
    CefRefPtr<CefV8Exception> exception;
    if (context->Eval(kInjectCssSource, "vlx://inject-css", 0, fn, exception) && fn &&
        fn->IsFunction()) {
      fn->ExecuteFunction(nullptr, CefV8ValueList{CefV8Value::CreateString(css)});
    }
  }
}

// When a context is released, all its handles and unsettled Promises become invalid.
// Failing to clear them leaks table entries and pins the entire V8 context in memory.
void RenderApp::OnContextReleased(CefRefPtr<CefBrowser> browser,
                                  CefRefPtr<CefFrame> frame,
                                  CefRefPtr<CefV8Context> context) {
  CefRefPtr<CefProcessMessage> released = CefProcessMessage::Create(jsmsg::kContextReleased);
  CefRefPtr<CefListValue> ids = CefListValue::Create();
  CefRefPtr<CefListValue> subscriptions = CefListValue::Create();
  CefRefPtr<CefListValue> calls = CefListValue::Create();
  for (auto it = handles_.begin(); it != handles_.end();) {
    if (it->second.context && it->second.context->IsSame(context)) {
      ids->SetString(ids->GetSize(), std::to_string(it->first));
      it = handles_.erase(it);
    } else {
      ++it;
    }
  }
  for (auto it = calls_.begin(); it != calls_.end();) {
    if (it->second.context && it->second.context->IsSame(context)) {
      calls->SetString(calls->GetSize(), std::to_string(it->first));
      it = calls_.erase(it);
    } else {
      ++it;
    }
  }
  for (auto it = promise_subscriptions_.begin(); it != promise_subscriptions_.end();) {
    if (it->second && it->second->IsSame(context)) {
      subscriptions->SetString(subscriptions->GetSize(), std::to_string(it->first));
      it = promise_subscriptions_.erase(it);
    } else {
      ++it;
    }
  }
  for (auto it = java_proxies_.begin(); it != java_proxies_.end();) {
    it = it->context && it->context->IsSame(context) ? java_proxies_.erase(it) : std::next(it);
  }
  for (auto it = symbol_bridges_.begin(); it != symbol_bridges_.end();) {
    it = it->context && it->context->IsSame(context) ? symbol_bridges_.erase(it) : std::next(it);
  }
  for (auto it = sync_callers_.begin(); it != sync_callers_.end();) {
    it = it->context && it->context->IsSame(context) ? sync_callers_.erase(it) : std::next(it);
  }
  released->GetArgumentList()->SetList(0, ids);
  released->GetArgumentList()->SetList(1, subscriptions);
  released->GetArgumentList()->SetList(2, calls);
  if (frame) {
    frame->SendProcessMessage(PID_BROWSER, released);
  }
  dom_.OnContextReleased(frame, context);
  capture_->OnContextReleased(context);
}

bool RenderApp::OnProcessMessageReceived(CefRefPtr<CefBrowser> browser,
                                         CefRefPtr<CefFrame> frame,
                                         CefProcessId source_process,
                                         CefRefPtr<CefProcessMessage> message) {
  const std::string name = message->GetName().ToString();
  if (name == "vlx.frame.process") {
    CefRefPtr<CefListValue> args = message->GetArgumentList();
    if (frame && args && args->GetSize() == 1 && args->GetType(0) == VTYPE_STRING) {
      CefRefPtr<CefProcessMessage> reply = CefProcessMessage::Create("vlx.frame.process-result");
      reply->GetArgumentList()->SetString(0, args->GetString(0));
      reply->GetArgumentList()->SetString(1, std::to_string(CurrentProcessId()));
      frame->SendProcessMessage(PID_BROWSER, reply);
    }
    return true;
  }
  if (name == jsmsg::kEval) {
    HandleEval(frame, message->GetArgumentList());
    return true;
  }
  if (name == jsmsg::kCallResult) {
    HandleCallResult(message->GetArgumentList());
    return true;
  }
  if (name == jsmsg::kRelease) {
    HandleRelease(message->GetArgumentList());
    return true;
  }
  if (name == jsmsg::kObjectOp) {
    HandleObjectOp(frame, message->GetArgumentList());
    return true;
  }
  if (name == "vlx.inject.update") {
    CefRefPtr<CefListValue> args = message->GetArgumentList();
    Injections& injections = injections_[browser->GetIdentifier()];
    injections.js = DecodeInjectList(args->GetString(0).ToString());
    injections.css = DecodeInjectList(args->GetString(1).ToString());
    if (frame && args->GetSize() > 2 && args->GetString(2).ToString() != "0") {
      CefRefPtr<CefProcessMessage> ack = CefProcessMessage::Create("vlx.inject.ack");
      ack->GetArgumentList()->SetString(0, args->GetString(2));
      frame->SendProcessMessage(PID_BROWSER, ack);
    }
    return true;
  }
  if (name == dommsg::kCall) {
    dom_.HandleCall(frame, message->GetArgumentList());
    return true;
  }
  if (name == sandboxmsg::kProbe) {
    CefRefPtr<CefListValue> args = message->GetArgumentList();
    if (!frame || !args || args->GetSize() < 2) {
      return true;
    }
    SandboxProbeResult probe = ProbeSandbox(args->GetString(1).ToString());
#if defined(__linux__)
    // Inside a Linux PID namespace every renderer may see PID 1; correlate host PID via CEF child_id.
    const int64_t child_id = RendererHandleSalt(frame->GetIdentifier().ToString()) >> 32;
    probe.detail = "cefChildId=" + std::to_string(child_id) + "; " + probe.detail;
#endif
    CefRefPtr<CefProcessMessage> reply = CefProcessMessage::Create(sandboxmsg::kProbeResult);
    CefRefPtr<CefListValue> out = reply->GetArgumentList();
    out->SetString(0, args->GetString(0));
    out->SetInt(1, probe.pid);
    out->SetInt(2, probe.sandboxed);
    out->SetBool(3, probe.readable);
    out->SetString(4, probe.detail);
    frame->SendProcessMessage(PID_BROWSER, reply);
    return true;
  }
  if (name == dommsg::kRelease) {
    dom_.HandleRelease(message->GetArgumentList());
    return true;
  }
  return capture_->OnProcessMessage(frame, name, message->GetArgumentList());
}

void RenderApp::HandleEval(CefRefPtr<CefFrame> frame, CefRefPtr<CefListValue> args) {
  if (!frame || !args || args->GetSize() < 4) {
    return;
  }
  const CefString call_id = args->GetString(0);
  const CefString code = args->GetString(1);
  const CefString source_url = args->GetString(2);
  const int start_line = args->GetInt(3);

  CefRefPtr<CefV8Context> context = frame->GetV8Context();
  JsValue result;
  {
    ScopedContext scope(context);
    if (!scope.ok()) {
      result = JsValue::Exception("This frame does not have an active V8 context yet");
    } else {
      CefRefPtr<CefV8Value> retval;
      CefRefPtr<CefV8Exception> exception;
      if (context->Eval(code, source_url, start_line, retval, exception)) {
        result = Convert(context, retval, true);
      } else if (exception) {
        std::string message = exception->GetMessage().ToString();
        int line = exception->GetLineNumber();
        if (line > 0) {
          message += " (line " + std::to_string(line) + ")";
        }
        result = JsValue::Exception(message);
      } else {
        result = JsValue::Exception("Script execution failed without a V8 exception message");
      }
    }
  }

  CefRefPtr<CefProcessMessage> reply = CefProcessMessage::Create(jsmsg::kEvalResult);
  reply->GetArgumentList()->SetString(0, call_id);
  reply->GetArgumentList()->SetList(1, EncodeJsValue(result));
  frame->SendProcessMessage(PID_BROWSER, reply);
}

// Page invoked window.<injectedName>.someFunc(...). Creates a Promise and forwards the call
// to the browser process, storing the pending Promise in calls_ until Java replies.
bool RenderApp::Execute(const CefString& name,
                        CefRefPtr<CefV8Value> object,
                        const CefV8ValueList& arguments,
                        CefRefPtr<CefV8Value>& retval,
                        CefString& exception) {
  if (name.ToString() == kSyncEncodeName) return SyncEncode(arguments, retval, exception);
  if (name.ToString() == kSyncDecodeName) return SyncDecode(arguments, retval, exception);
  if (name.ToString() != kNativeFunctionName) {
    return false;
  }
  if (arguments.size() < 2 || !arguments[0]->IsString()) {
    exception = "Invalid arguments for internal call";
    return true;
  }

  CefRefPtr<CefV8Context> context = CefV8Context::GetCurrentContext();
  CefRefPtr<CefFrame> frame = context ? context->GetFrame() : nullptr;
  if (!frame) {
    exception = "Call is not associated with any frame and cannot be forwarded to Java";
    return true;
  }

  CefRefPtr<CefV8Value> promise = CefV8Value::CreatePromise();
  if (id_salt_ == 0) {
    id_salt_ = RendererHandleSalt(frame->GetIdentifier().ToString());
  }
  const int64_t call_id = id_salt_ | (next_call_++);
  calls_[call_id] = PendingCall{promise, context};

  CefRefPtr<CefListValue> encoded_args = CefListValue::Create();
  CefRefPtr<CefV8Value> list = arguments[1];
  const int count = list->IsArray() ? list->GetArrayLength() : 0;
  for (int i = 0; i < count; i++) {
    // Retain handles for object arguments so Java receives live JsObjects capable of property/method access.
    encoded_args->SetList(size_t(i), EncodeJsValue(Convert(context, list->GetValue(i), true)));
  }

  CefRefPtr<CefProcessMessage> message = CefProcessMessage::Create(jsmsg::kCall);
  message->GetArgumentList()->SetString(0, std::to_string(call_id));
  message->GetArgumentList()->SetString(1, arguments[0]->GetStringValue());
  message->GetArgumentList()->SetList(2, encoded_args);
  frame->SendProcessMessage(PID_BROWSER, message);

  retval = promise;
  return true;
}

void RenderApp::HandleCallResult(CefRefPtr<CefListValue> args) {
  if (!args || args->GetSize() < 3) {
    return;
  }
  const int64_t call_id = ParseId(args->GetString(0));
  auto it = calls_.find(call_id);
  if (it == calls_.end()) {
    return;   // Context was released and the Promise was invalidated; normal case.
  }
  PendingCall pending = it->second;
  calls_.erase(it);

  ScopedContext scope(pending.context);
  if (!scope.ok()) {
    return;
  }
  if (args->GetBool(1)) {
    JsValue value;
    if (!DecodeJsValue(args->GetList(2), &value)) {
      pending.promise->RejectPromise("Failed to decode return value from Java");
      return;
    }
    pending.promise->ResolvePromise(Restore(pending.context, value));
  } else {
    pending.promise->RejectPromise(args->GetString(2));
  }
}

void RenderApp::HandleRelease(CefRefPtr<CefListValue> args) {
  if (!args || args->GetSize() < 1) {
    return;
  }
  handles_.erase(ParseId(args->GetString(0)));
}

JsValue RenderApp::Convert(CefRefPtr<CefV8Context> context,
                           CefRefPtr<CefV8Value> value,
                           bool keep_handle) {
  if (!value || value->IsUndefined()) {
    return JsValue::Undefined();
  }
  // CEF's V8 wrapper only supports undefined / null / bool / number / date / string / object
  // (InitFromV8Value in libcef/renderer/v8_impl.cc); bare Symbol and BigInt remain invalid.
  if (!value->IsValid()) {
    return JsValue::Exception("CEF's V8 wrapper cannot transfer this value (bare Symbol or BigInt); "
                              "wrap Symbols with Object(sym) in the page before returning them");
  }
  if (value->IsNull()) {
    return JsValue::Null();
  }
  if (value->IsBool()) {
    return JsValue::Bool(value->GetBoolValue());
  }
  if (value->IsInt()) {
    return JsValue::Int(value->GetIntValue());
  }
  if (value->IsUInt()) {
    // Integers exceeding signed int32 range are sent as double (both are JS Number).
    return JsValue::Double(double(value->GetUIntValue()));
  }
  if (value->IsDouble()) {
    return JsValue::Double(value->GetDoubleValue());
  }
  if (value->IsString()) {
    return JsValue::Str(value->GetStringValue().ToString());
  }

  for (const auto& proxy : java_proxies_) {
    if (proxy.context && context && proxy.context->IsSame(context) &&
        proxy.value && proxy.value->IsSame(value)) {
      return JsValue::JavaObject(proxy.java_id);
    }
  }

  DomNodeRef node;
  if (keep_handle && dom_.RetainJavaScriptNode(context, value, &node)) {
    return JsValue::Node(std::move(node));
  }
  const std::string type_name = TypeNameOf(context, value);
  int64_t handle = 0;
  if (keep_handle) {
    if (id_salt_ == 0) {
      const auto frame = context ? context->GetFrame() : nullptr;
      id_salt_ = RendererHandleSalt(frame ? frame->GetIdentifier().ToString() : std::string());
    }
    handle = id_salt_ | (next_handle_++);
    handles_[handle] = HandleEntry{value, context, type_name == "Symbol"};
  }
  return JsValue::Object(handle, type_name,
                         type_name == "BigInt" || type_name == "Symbol" ? std::string()
                                                                         : Stringify(context, value));
}

std::string RenderApp::Stringify(CefRefPtr<CefV8Context> context,
                                 CefRefPtr<CefV8Value> value) {
  if (!context) {
    return std::string();
  }
  CefRefPtr<CefV8Value> json = context->GetGlobal()->GetValue("JSON");
  if (!json || !json->IsObject()) {
    return std::string();
  }
  CefRefPtr<CefV8Value> stringify = json->GetValue("stringify");
  if (!stringify || !stringify->IsFunction()) {
    return std::string();
  }
  CefV8ValueList args;
  args.push_back(value);
  CefRefPtr<CefV8Value> text = stringify->ExecuteFunction(json, args);
  // Cyclic objects, functions, or objects containing BigInt cannot be stringified;
  // return empty string so Java still receives the handle and type name.
  return text && text->IsString() ? text->GetStringValue().ToString() : std::string();
}

CefRefPtr<CefV8Value> RenderApp::Restore(CefRefPtr<CefV8Context> context, const JsValue& value) {
  switch (value.kind) {
    case JsKind::kNull:
      return CefV8Value::CreateNull();
    case JsKind::kBool:
      return CefV8Value::CreateBool(value.bool_value);
    case JsKind::kInt:
      return CefV8Value::CreateInt(value.int_value);
    case JsKind::kDouble:
      return CefV8Value::CreateDouble(value.double_value);
    case JsKind::kString:
      return CefV8Value::CreateString(value.string_value);
    case JsKind::kObject: {
      // Java passed a handle back: restore the corresponding V8 object from the handle table.
      auto it = handles_.find(value.handle);
      return it == handles_.end() ? CefV8Value::CreateUndefined() : it->second.value;
    }
    case JsKind::kBytes:
      return CefV8Value::CreateArrayBufferWithCopy(
          const_cast<char*>(value.string_value.data()), value.string_value.size());
    case JsKind::kJavaObject:
      return MakeJavaProxy(context, value.handle);
    case JsKind::kJavaFunction:
      return MakeJavaProxy(context, value.handle, true);
    case JsKind::kDomNode:
      return dom_.RestoreJavaScriptNode(context, value.node);
    default:
      return CefV8Value::CreateUndefined();
  }
}

CefRefPtr<CefV8Value> RenderApp::MakeJavaProxy(CefRefPtr<CefV8Context> context, int64_t id,
                                             bool function) {
  for (const auto& proxy : java_proxies_) {
    if (proxy.java_id == id && proxy.context && context && proxy.context->IsSame(context)) {
      return proxy.value;
    }
  }
  CefRefPtr<CefV8Value> factory;
  CefRefPtr<CefV8Exception> exception;
  if (!context || !context->Eval(kJavaProxySource, "vlx://java-proxy", 0, factory, exception) ||
      !factory || !factory->IsFunction()) {
    return CefV8Value::CreateUndefined();
  }
  // The synchronous caller is prepared at context creation; if unavailable, fall back to
  // the async native bridge so the page receives a Promise.
  CefRefPtr<CefV8Value> caller;
  for (const auto& sync : sync_callers_) {
    if (sync.context && sync.context->IsSame(context)) {
      caller = sync.function;
      break;
    }
  }
  if (!caller) caller = CefV8Value::CreateFunction(kNativeFunctionName, this);
  CefV8ValueList args;
  args.push_back(caller);
  args.push_back(CefV8Value::CreateString(std::to_string(id)));
  args.push_back(CefV8Value::CreateBool(function));
  CefRefPtr<CefV8Value> proxy = factory->ExecuteFunction(nullptr, args);
  if (proxy) java_proxies_.push_back(JavaProxyEntry{proxy, context, id});
  return proxy ? proxy : CefV8Value::CreateUndefined();
}

bool RenderApp::SyncEncode(const CefV8ValueList& arguments, CefRefPtr<CefV8Value>& retval,
                           CefString& exception) {
  CefRefPtr<CefV8Context> context = CefV8Context::GetCurrentContext();
  if (arguments.size() < 2 || !arguments[0]->IsString() || !context) {
    exception = "Invalid arguments for internal call";
    return true;
  }
  CefRefPtr<CefListValue> encoded_args = CefListValue::Create();
  CefRefPtr<CefV8Value> list = arguments[1];
  const int count = list->IsArray() ? list->GetArrayLength() : 0;
  for (int i = 0; i < count; i++) {
    encoded_args->SetList(size_t(i), EncodeJsValue(Convert(context, list->GetValue(i), true)));
  }
  CefRefPtr<CefListValue> call = CefListValue::Create();
  call->SetString(0, arguments[0]->GetStringValue());
  call->SetList(1, encoded_args);
  retval = CefV8Value::CreateString(ListToWire(call));
  return true;
}

bool RenderApp::SyncDecode(const CefV8ValueList& arguments, CefRefPtr<CefV8Value>& retval,
                           CefString& exception) {
  CefRefPtr<CefV8Context> context = CefV8Context::GetCurrentContext();
  CefRefPtr<CefListValue> reply =
      arguments.size() == 1 && arguments[0]->IsString()
          ? WireToList(arguments[0]->GetStringValue().ToString()) : nullptr;
  if (!reply || reply->GetSize() < 2 || !context) {
    exception = "Failed to decode result from Java";
    return true;
  }
  if (!reply->GetBool(0)) {
    exception = reply->GetString(1);
    return true;
  }
  JsValue value;
  if (!DecodeJsValue(reply->GetList(1), &value)) {
    exception = "Failed to decode return value from Java";
    return true;
  }
  retval = Restore(context, value);
  return true;
}

JsValue RenderApp::Invoke(CefRefPtr<CefV8Context> context, CefRefPtr<CefV8Value> function,
                          CefRefPtr<CefV8Value> self, const CefV8ValueList& arguments) {
  CefRefPtr<CefV8Value> values = CefV8Value::CreateArray(int(arguments.size()));
  CefRefPtr<CefV8Value> flags = CefV8Value::CreateArray(int(arguments.size()));
  bool unbox = false;
  for (size_t i = 0; i < arguments.size(); ++i) {
    bool symbol = false;
    if (arguments[i] && arguments[i]->IsObject()) {
      for (const auto& handle : handles_) {
        if (handle.second.symbol_box && handle.second.value &&
            handle.second.value->IsSame(arguments[i])) { symbol = true; break; }
      }
    }
    values->SetValue(int(i), arguments[i]);
    flags->SetValue(int(i), CefV8Value::CreateBool(symbol));
    unbox = unbox || symbol;
  }
  CefRefPtr<CefV8Value> caller = function;
  CefRefPtr<CefV8Value> value;
  if (unbox) {
    caller = nullptr;
    for (const auto& bridge : symbol_bridges_) {
      if (bridge.context && context && bridge.context->IsSame(context)) {
        caller = bridge.invoke; break;
      }
    }
    if (!caller) return JsValue::Exception("The Symbol context has been released");
    value = caller->ExecuteFunction(nullptr, CefV8ValueList{
        function, self ? self : CefV8Value::CreateUndefined(), values, flags});
  } else {
    value = function->ExecuteFunction(self, arguments);
  }
  if (caller->HasException()) return ExceptionOf(caller, "The page function threw an exception");
  return Convert(context, value, true);
}

// Type name: Array, Function, Promise, ArrayBuffer, and Date are checked directly;
// all other values use Object.prototype.toString to extract Xxx from "[object Xxx]".
std::string RenderApp::TypeNameOf(CefRefPtr<CefV8Context> context, CefRefPtr<CefV8Value> value) {
  if (value->IsArray()) {
    return "Array";
  }
  if (value->IsFunction()) {
    return "Function";
  }
  if (value->IsPromise()) {
    return "Promise";
  }
  if (value->IsArrayBuffer()) {
    return "ArrayBuffer";
  }
  if (value->IsDate()) {
    return "Date";
  }
  if (context) {
    // Primitives like Symbol cannot be passed as `this` to ExecuteFunction, so pass as an argument.
    CefRefPtr<CefV8Value> fn;
    CefRefPtr<CefV8Exception> exception;
    if (context->Eval("(function (v) { return Object.prototype.toString.call(v); })",
                      "vlx://type-name", 0, fn, exception) && fn && fn->IsFunction()) {
      CefRefPtr<CefV8Value> text = fn->ExecuteFunction(nullptr, CefV8ValueList{value});
      if (text && text->IsString()) {
        std::string tag = text->GetStringValue().ToString();   // [object Xxx]
        if (tag.size() > 9 && tag.rfind("[object ", 0) == 0) {
          return tag.substr(8, tag.size() - 9);
        }
      }
    }
  }
  return "Object";
}

JsValue RenderApp::ExceptionOf(CefRefPtr<CefV8Value> value, const char* fallback) {
  if (value && value->HasException()) {
    CefRefPtr<CefV8Exception> exception = value->GetException();
    value->ClearException();
    return JsValue::Exception(exception ? exception->GetMessage().ToString() : fallback);
  }
  return JsValue::Exception(fallback);
}

void RenderApp::HandleObjectOp(CefRefPtr<CefFrame> frame, CefRefPtr<CefListValue> args) {
  if (!frame || !args || args->GetSize() < 5) {
    return;
  }
  const CefString op_id = args->GetString(0);
  const int64_t handle = ParseId(args->GetString(1));
  const int op = args->GetInt(2);
  const std::string name = args->GetString(3).ToString();
  CefRefPtr<CefListValue> op_args = args->GetList(4);

  JsValue result;
  CefRefPtr<CefV8Context> context;
  CefRefPtr<CefV8Value> target;
  if (handle == 0) {
    context = frame->GetV8Context();
  } else {
    auto it = handles_.find(handle);
    if (it == handles_.end()) {
      result = JsValue::Exception("Handle " + std::to_string(handle) +
                                  " is no longer valid (the page navigated or the handle was released)");
    } else {
      context = it->second.context;
      target = it->second.value;
    }
  }
  if (result.kind != JsKind::kException) {
    ScopedContext scope(context);
    if (!scope.ok()) {
      result = JsValue::Exception("The V8 context owning this object has been released");
    } else {
      if (!target) {
        target = context->GetGlobal();
      }
      result = RunObjectOp(frame, context, target, op, name, op_args);
    }
  }

  CefRefPtr<CefProcessMessage> reply = CefProcessMessage::Create(jsmsg::kObjectResult);
  reply->GetArgumentList()->SetString(0, op_id);
  reply->GetArgumentList()->SetList(1, EncodeJsValue(result));
  frame->SendProcessMessage(PID_BROWSER, reply);
}

// Op codes map 1:1 to constants in Java's io.vlinx.webview.js.JsObjects:
//   0 all property names (including prototype chain)  1 own property names  2 has property
//   3 get property  4 set property  5 delete property  6 call method
//   7 invoke object as function (first arg is `this`)  8 apply source function to object
//   9 subscribe to Promise  10 read ArrayBuffer bytes  11 chain Promise handler
JsValue RenderApp::RunObjectOp(CefRefPtr<CefFrame> frame,
                               CefRefPtr<CefV8Context> context,
                               CefRefPtr<CefV8Value> target,
                               int op,
                               const std::string& name,
                               CefRefPtr<CefListValue> args) {
  const size_t argc = args ? args->GetSize() : 0;
  CefV8ValueList restored;
  for (size_t i = 0; i < argc; i++) {
    JsValue value;
    if (!DecodeJsValue(args->GetList(i), &value)) {
      value = JsValue::Undefined();
    }
    restored.push_back(Restore(context, value));
  }
  auto convert = [this](CefRefPtr<CefV8Context> ctx, CefRefPtr<CefV8Value> v) {
    return Convert(ctx, v, true);
  };

  switch (op) {
    case 0:
    case 1: {
      // GetKeys returns own enumerable properties only; enumerate full prototype chain via for...in.
      std::vector<CefString> keys;
      if (op == 1) {
        target->GetKeys(keys);
      } else {
        CefRefPtr<CefV8Value> fn;
        CefRefPtr<CefV8Exception> exception;
        context->Eval("(function (o) { var r = []; for (var k in o) r.push(k); return r; })",
                      "vlx://keys", 0, fn, exception);
        CefRefPtr<CefV8Value> list = fn && fn->IsFunction()
                                         ? fn->ExecuteFunction(nullptr, CefV8ValueList{target})
                                         : nullptr;
        const int length = list && list->IsArray() ? list->GetArrayLength() : 0;
        for (int i = 0; i < length; i++) {
          keys.push_back(list->GetValue(i)->GetStringValue());
        }
      }
      std::string json = "[";
      for (size_t i = 0; i < keys.size(); i++) {
        if (i > 0) json += ",";
        json += "\"";
        for (char c : keys[i].ToString()) {
          if (c == '"' || c == '\\') { json += '\\'; json += c; }
          else if (c == '\n') json += "\\n";
          else json += c;
        }
        json += "\"";
      }
      json += "]";
      return JsValue::Str(json);
    }
    case 2:
      return JsValue::Bool(target->HasValue(name));
    case 3: {
      CefRefPtr<CefV8Value> value = target->GetValue(name);
      if (target->HasException()) {
        return ExceptionOf(target, "Page threw an exception while reading property");
      }
      return Convert(context, value, true);
    }
    case 4: {
      const bool ok = target->SetValue(name, restored.empty() ? CefV8Value::CreateUndefined()
                                                              : restored[0],
                                       V8_PROPERTY_ATTRIBUTE_NONE);
      if (target->HasException()) {
        return ExceptionOf(target, "Page threw an exception while setting property");
      }
      return JsValue::Bool(ok);
    }
    case 5:
      return JsValue::Bool(target->DeleteValue(name));
    case 6: {
      CefRefPtr<CefV8Value> method = target->GetValue(name);
      if (!method || !method->IsFunction()) {
        return JsValue::Exception("Object has no method named " + name);
      }
      return Invoke(context, method, target, restored);
    }
    case 7: {
      if (!target->IsFunction()) {
        return JsValue::Exception("This object is not a function");
      }
      CefRefPtr<CefV8Value> self = restored.empty() ? nullptr : restored[0];
      CefV8ValueList rest(restored.size() > 1 ? restored.begin() + 1 : restored.end(),
                          restored.end());
      return Invoke(context, target,
                    self && !self->IsUndefined() && !self->IsNull() ? self : nullptr, rest);
    }
    case 8: {
      CefRefPtr<CefV8Value> fn;
      CefRefPtr<CefV8Exception> exception;
      if (!context->Eval(name, "vlx://apply", 0, fn, exception) || !fn || !fn->IsFunction()) {
        return JsValue::Exception(exception ? exception->GetMessage().ToString()
                                            : std::string("Failed to compile function source"));
      }
      CefV8ValueList all;
      all.push_back(target);
      all.insert(all.end(), restored.begin(), restored.end());
      return Invoke(context, fn, nullptr, all);
    }
    case 9: {
      if (!target->IsPromise()) {
        return JsValue::Exception("This object is not a Promise");
      }
      CefRefPtr<CefV8Value> then = target->GetValue("then");
      if (!then || !then->IsFunction()) {
        return JsValue::Exception("This Promise has no 'then' method");
      }
      CefV8ValueList callbacks;
      callbacks.push_back(CefV8Value::CreateFunction(
          "vlxPromiseFulfilled", new PromiseSink(frame, name, true, convert)));
      callbacks.push_back(CefV8Value::CreateFunction(
          "vlxPromiseRejected", new PromiseSink(frame, name, false, convert)));
      CefRefPtr<CefV8Value> derived = then->ExecuteFunction(target, callbacks);
      if (then->HasException()) {
        return ExceptionOf(then, "Page threw an exception while subscribing to Promise");
      }
      return Convert(context, derived, true);
    }
    case 11: {
      if (!target->IsPromise() || restored.size() != 3 || !restored[0]->IsString() ||
          !restored[1]->IsInt() || !restored[2]->IsString()) {
        return JsValue::Exception("Invalid Promise chain arguments: expected subscription ID, handler mask, and then/finally method name");
      }
      const int64_t subscription = ParseId(restored[0]->GetStringValue());
      const int mask = restored[1]->GetIntValue();
      const std::string method_name = restored[2]->GetStringValue().ToString();
      if (subscription <= 0 || mask < 0 || mask > 3 ||
          (method_name != "then" && method_name != "finally")) {
        return JsValue::Exception("Promise chain arguments out of valid range");
      }
      CefRefPtr<CefV8Value> method = target->GetValue(method_name);
      if (!method || !method->IsFunction()) {
        return JsValue::Exception("Promise is missing method: " + method_name);
      }
      promise_subscriptions_[subscription] = context;
      auto callback = [this, subscription, mask](bool fulfilled) -> CefRefPtr<CefV8Value> {
        return CefV8Value::CreateFunction("vlxPromiseCallback", new PromiseCallback(
            [this, subscription, fulfilled, mask](const CefV8ValueList& arguments,
                CefRefPtr<CefV8Value>& retval, CefString& exception) {
              promise_subscriptions_.erase(subscription);
              if (!(mask & (fulfilled ? 1 : 2))) {
                CefRefPtr<CefProcessMessage> released = CefProcessMessage::Create(jsmsg::kContextReleased);
                CefRefPtr<CefListValue> subscriptions = CefListValue::Create();
                subscriptions->SetString(0, std::to_string(subscription));
                released->GetArgumentList()->SetList(0, CefListValue::Create());
                released->GetArgumentList()->SetList(1, subscriptions);
                released->GetArgumentList()->SetList(2, CefListValue::Create());
                CefRefPtr<CefV8Context> current = CefV8Context::GetCurrentContext();
                if (current && current->GetFrame()) {
                  current->GetFrame()->SendProcessMessage(PID_BROWSER, released);
                }
                retval = CefV8Value::CreateUndefined();
                return true;
              }
              CefRefPtr<CefV8Value> values = CefV8Value::CreateArray(int(arguments.size()) + 2);
              values->SetValue(0, CefV8Value::CreateString(std::to_string(subscription)));
              values->SetValue(1, CefV8Value::CreateBool(fulfilled));
              for (size_t i = 0; i < arguments.size(); ++i) {
                values->SetValue(int(i) + 2, arguments[i]);
              }
              return Execute(kNativeFunctionName, nullptr,
                  CefV8ValueList{CefV8Value::CreateString(std::string("\0promise", 8)), values},
                  retval, exception);
            }));
      };
      CefRefPtr<CefV8Value> derived;
      if (method_name == "finally") {
        derived = method->ExecuteFunction(target, CefV8ValueList{callback(true)});
      } else {
        // Pass-through handlers must still release the subscription while preserving the exact
        // rejection reason rather than converting object reasons to strings.
        CefRefPtr<CefV8Value> chain;
        CefRefPtr<CefV8Exception> exception;
        if (!context->Eval(R"JS((function(p,ok,err,mask){
          return p.then(function(v){if(mask&1)return ok(v);ok();return v;},
                        function(e){if(mask&2)return err(e);err();throw e;});
        }))JS", "vlx://promise-chain", 0, chain, exception) || !chain || !chain->IsFunction()) {
          promise_subscriptions_.erase(subscription);
          return JsValue::Exception("Failed to initialize Promise chain helper function");
        }
        derived = chain->ExecuteFunction(nullptr,
            CefV8ValueList{target, callback(true), callback(false), CefV8Value::CreateInt(mask)});
        if (chain->HasException()) {
          promise_subscriptions_.erase(subscription);
          return ExceptionOf(chain, "Failed to register Promise chain");
        }
      }
      if (method->HasException() || !derived || !derived->IsPromise()) {
        promise_subscriptions_.erase(subscription);
        return ExceptionOf(method, "Failed to register Promise chain");
      }
      return Convert(context, derived, true);
    }
    case 10: {
      if (!target->IsArrayBuffer()) {
        return JsValue::Exception("This object is not an ArrayBuffer");
      }
      const size_t length = target->GetArrayBufferByteLength();
      const char* data = static_cast<const char*>(target->GetArrayBufferData());
      return JsValue::Bytes(data && length > 0 ? std::string(data, length) : std::string());
    }
    default:
      return JsValue::Exception("Unknown object op: " + std::to_string(op));
  }
}

}  // namespace vlx
