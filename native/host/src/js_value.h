// Cross-process representation of a JavaScript value.
//
// Values cross two IPC boundaries: renderer-to-browser via CefProcessMessage (backed by
// CefListValue) and browser-to-Java via the control-plane binary protocol (byte stream).
// Keeping both codecs side by side prevents field-order drift between the two transports.
//
// Primitives (numbers, strings, booleans, null, undefined) and byte arrays travel by value;
// JS objects, arrays, functions, DOM nodes, and Java object/function proxies travel by handle.

#ifndef VLXHOST_JS_VALUE_H_
#define VLXHOST_JS_VALUE_H_

#include <cstdint>
#include <string>

#include "include/cef_values.h"

#include "protocol.h"
#include "dom_value.h"

namespace vlx {

// Message names used on the CefProcessMessage channel between the browser and renderer processes
// (distinct from the Unix domain socket / named pipe control channel between Java and the host).
namespace jsmsg {
// Browser -> Renderer: evaluate a JavaScript snippet.
constexpr char kEval[] = "vlx.js.eval";
// Renderer -> Browser: evaluation result.
constexpr char kEvalResult[] = "vlx.js.eval-result";
// Renderer -> Browser: page invoked a Java-registered function/object.
constexpr char kCall[] = "vlx.js.call";
// Browser -> Renderer: Java call completed; settle the corresponding Promise.
constexpr char kCallResult[] = "vlx.js.call-result";
// Browser -> Renderer: release an object handle.
constexpr char kRelease[] = "vlx.js.release";
// Perform an operation on an object handle (property access, method call, etc.) and return its result.
constexpr char kObjectOp[] = "vlx.js.object-op";
constexpr char kObjectResult[] = "vlx.js.object-result";
// Renderer -> Browser: a page Promise subscribed via `then` settled.
constexpr char kPromise[] = "vlx.js.promise";
// Context released: invalidated object handles, Promise subscriptions, and unfinished Java calls.
constexpr char kContextReleased[] = "vlx.js.context-released";
}  // namespace jsmsg

enum class JsKind : uint8_t {
  kUndefined = 0,
  kNull = 1,
  kBool = 2,
  kInt = 3,
  kDouble = 4,
  kString = 5,
  // Object, array, or function: represented by handle ID, type name, and optional JSON text.
  kObject = 6,
  // Thrown JS exception (returned values only).
  kException = 7,
  // Binary payload (ArrayBuffer contents; byte[] in Java), stored in `string_value`.
  kBytes = 8,
  // Java object reference passed from Java into the page (`handle` is the Java object ID, wrapped as a proxy).
  kJavaObject = 9,
  // Live DOM node using a DOM-table handle and context ID rather than a JS object-table ID.
  kDomNode = 10,
  // Java JsFunctionCallback: carries a Java object ID like kJavaObject and appears as a callable function in JS.
  kJavaFunction = 11,
};

struct JsValue {
  JsKind kind = JsKind::kUndefined;
  bool bool_value = false;
  int32_t int_value = 0;
  double double_value = 0;
  // String value, binary bytes, or exception message.
  std::string string_value;
  // Used for kObject (0 means JSON-only without a retained handle) and kJavaObject/kJavaFunction.
  int64_t handle = 0;
  std::string type_name;
  std::string json;
  DomNodeRef node;

  static JsValue Undefined();
  static JsValue Null();
  static JsValue Bool(bool value);
  static JsValue Int(int32_t value);
  static JsValue Double(double value);
  static JsValue Str(std::string value);
  static JsValue Object(int64_t handle, std::string type_name, std::string json);
  static JsValue Exception(std::string message);
  static JsValue Bytes(std::string data);
  static JsValue JavaObject(int64_t id);
  static JsValue Node(DomNodeRef node);
};

// CefProcessMessage encoding: a CefListValue where element 0 is `kind` followed by kind-specific fields.
CefRefPtr<CefListValue> EncodeJsValue(const JsValue& value);
bool DecodeJsValue(CefRefPtr<CefListValue> list, JsValue* value);

// Serializes a CefListValue as JSON text (encoding binary values as `{"b64": "..."}`) for
// synchronous JS-to-Java XHR request/response bodies; WireToList returns nullptr on parse error.
std::string ListToWire(CefRefPtr<CefListValue> list);
CefRefPtr<CefListValue> WireToList(const std::string& wire);

// Control-plane binary protocol encoding: uint8 `kind` followed by kind-specific fields.
void WriteJsValue(BodyWriter& writer, const JsValue& value);
bool ReadJsValue(BodyReader& reader, JsValue* value);

}  // namespace vlx

#endif  // VLXHOST_JS_VALUE_H_
