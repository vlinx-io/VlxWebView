// IPC representation of DOM values and message names for the two DOM channels.
//
// Like js_value.h, a single value crosses two transports: CefProcessMessage
// (backed by CefListValue) between renderer and browser processes, and the
// binary control-plane protocol between the browser process and Java. Keeping
// both codecs side by side ensures their field layouts stay aligned.
//
// Unlike JsValue (primitives plus an opaque JS object reference), DomValue
// carries structured DOM types: nodes, node lists, bounding rects, attribute
// maps, and XPath evaluation results.

#ifndef VLXHOST_DOM_VALUE_H_
#define VLXHOST_DOM_VALUE_H_

#include <cstdint>
#include <string>
#include <vector>

#include "include/cef_values.h"

#include "protocol.h"

namespace vlx {

// CefProcessMessage names between the browser and renderer processes. These
// share the same IPC pipe as jsmsg::* and are demultiplexed by message name.
namespace dommsg {
// Browser -> Renderer: execute a DOM operation.
constexpr char kCall[] = "vlx.dom.call";
// Renderer -> Browser: DOM operation result.
constexpr char kCallResult[] = "vlx.dom.call-result";
// Browser -> Renderer: release a batch of node handles.
constexpr char kRelease[] = "vlx.dom.release";
// Renderer -> Browser: a V8 context was released; invalidate all its handles.
constexpr char kContextGone[] = "vlx.dom.context-gone";
// Renderer -> Browser: a registered DOM event fired on the page.
constexpr char kEvent[] = "vlx.dom.event";
// Renderer -> Browser: link text captured on contextmenu, and DOMContentLoaded notification.
constexpr char kContextMenuInfo[] = "vlx.dom.contextmenu-info";
constexpr char kDomLoaded[] = "vlx.dom.loaded";
}  // namespace dommsg

enum class DomKind : uint8_t {
  // Empty: null/undefined return from JS, or a void operation.
  kNone = 0,
  kBool = 1,
  kInt = 2,
  kDouble = 3,
  kString = 4,
  // Single node reference; handle == 0 represents an absent node result.
  kNode = 5,
  kNodeList = 6,
  kStringList = 7,
  // Bounding rectangle: four doubles (x, y, width, height).
  kRect = 8,
  // Flat list of alternating key/value strings used for attribute maps.
  kStringMap = 9,
  // XPath result: int_value holds the XPathResult type and the value lives in the matching field.
  kXPath = 10,
};

// XPath evaluation result types, matching XPathResultType on the Java side.
enum class DomXPathType : int32_t {
  kNumber = 0,
  kString = 1,
  kBoolean = 2,
  kNodes = 3,
};

// Cross-process node reference bundling the handle with its most frequently
// needed metadata.
//
// Bundling nodeType and nodeName avoids an extra cross-process round trip when
// Java instantiates the concrete Node subclass (Element, Text, Document, etc.).
struct DomNodeRef {
  // 0 indicates a null node.
  int64_t handle = 0;
  int32_t node_type = 0;
  std::string node_name;
  // ID of the owning V8 context, used for bulk invalidation when the context goes away.
  int64_t context_id = 0;
};

struct DomValue {
  DomKind kind = DomKind::kNone;
  bool bool_value = false;
  int32_t int_value = 0;
  double double_value = 0;
  std::string string_value;
  DomNodeRef node;
  std::vector<DomNodeRef> nodes;
  // String list; also used by kStringMap as alternating [name, value, ...] pairs.
  std::vector<std::string> strings;
  // Rectangle: x, y, width, height.
  double rect[4] = {0, 0, 0, 0};

  static DomValue None();
  static DomValue Bool(bool value);
  static DomValue Int(int32_t value);
  static DomValue Double(double value);
  static DomValue Str(std::string value);
  static DomValue Node(DomNodeRef node);
  static DomValue NodeList(std::vector<DomNodeRef> nodes);
  static DomValue StringList(std::vector<std::string> values);
  static DomValue StringMap(std::vector<std::string> pairs);
  static DomValue Rect(double x, double y, double width, double height);
};

// Renderer/browser IPC encoding: a CefListValue with kind at index 0 followed by payload.
CefRefPtr<CefListValue> EncodeDomValue(const DomValue& value);
bool DecodeDomValue(CefRefPtr<CefListValue> list, DomValue* value);

// Control-plane wire encoding: uint8 kind tag followed by kind-specific payload.
void WriteDomValue(BodyWriter& writer, const DomValue& value);
bool ReadDomValue(BodyReader& reader, DomValue* value);

}  // namespace vlx

#endif  // VLXHOST_DOM_VALUE_H_
