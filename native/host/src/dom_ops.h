// Opcode table for DOM operations.
//
// Every DOM call is described by three items: the target node handle, an opcode
// from this table, and an argument list. Opcodes appear in three places that
// must be kept in sync whenever changed:
//
//   1. The DomOp enum in this header
//   2. The dispatch table in dom_ops.cc (opcode -> JS helper name -> return kind)
//   3. io.vlinx.webview.dom.DomOps on the Java side
//
// Opcodes are grouped by category with gaps reserved for future additions:
//   1..99     Document entry, node tree traversal, and attributes
//   100..149  Queries and content
//   150..199  Tree mutations and element actions
//   200..299  Form elements, images, and frames
//   300..349  DOM events
//
// Opcodes do not map 1:1 to Java methods: nodeName and nodeType travel inline
// with every returned node reference without needing dedicated opcodes, while a
// single opcode such as attributeNodes backs several Java methods.

#ifndef VLXHOST_DOM_OPS_H_
#define VLXHOST_DOM_OPS_H_

#include <cstddef>
#include <cstdint>

#include "dom_value.h"

namespace vlx {

enum class DomOp : uint16_t {
  // Fetch the main frame's document; target handle is ignored.
  kDocument = 1,

  // ---- Node ----
  kNodeValue = 10,
  kSetNodeValue = 11,
  kParent = 12,
  kChildren = 13,
  kNextSibling = 14,
  kPreviousSibling = 15,
  kTextContent = 16,
  kSetTextContent = 17,
  kNodeDocument = 18,
  kComparePosition = 19,
  kXPath = 20,

  // ---- Element attributes ----
  kAttributeValue = 30,
  kPutAttribute = 31,
  kRemoveAttribute = 32,
  kHasAttribute = 33,
  kAttributes = 34,
  kAttributeNodes = 35,
  kOwnerElement = 36,

  // ---- Document ----
  kDocumentElement = 40,
  kBaseUri = 41,
  kFocusedElement = 42,
  // Identifier of the frame owning this document (recognizes same-origin child
  // frame documents as well); resolved in C++ rather than via JS helpers.
  kDocumentFrame = 49,

  // ---- Queries ----
  kFindElementsById = 100,
  kFindElementsByName = 101,
  kFindElementsByTagName = 102,
  kFindElementsByClassName = 103,
  kFindElementsByCss = 104,
  kFindElementById = 105,
  kFindElementByName = 106,
  kFindElementByTagName = 107,
  kFindElementByClassName = 108,
  kFindElementByCss = 109,
  kEvaluate = 110,

  // ---- Content ----
  kInnerHtml = 120,
  kSetInnerHtml = 121,
  kOuterHtml = 122,
  kSetOuterHtml = 123,
  kInnerText = 124,
  kSetInnerText = 125,

  // ---- Tree mutations ----
  kCreateElement = 150,
  kCreateTextNode = 151,
  kAppendChild = 160,
  kInsertChild = 161,
  kRemoveChild = 162,
  kReplaceChild = 163,

  // ---- Element actions ----
  kClick = 170,
  kFocus = 171,
  kBlur = 172,
  kScrollIntoView = 173,
  kBoundingClientRect = 180,
  // Hit testing: element at point, nearest link ancestor, and resolved link/image URLs.
  kElementFromPoint = 181,
  kUrlElementFromPoint = 182,
  kPointUrls = 183,

  // ---- Form controls, images, and frames ----
  kFormAction = 200,
  kFormName = 201,
  kFormMethod = 202,
  kFormSubmit = 203,
  kFormReset = 204,
  kFormControls = 205,
  kControlEnabled = 210,
  kControlValue = 211,
  kSetControlValue = 212,
  kControlForm = 213,
  kInputType = 220,
  kInputChecked = 221,
  kSetInputChecked = 222,
  kInputFileNames = 223,
  kSelectOptions = 230,
  kSelectMultiple = 231,
  kSetSelectMultiple = 232,
  kOptionSelected = 240,
  kSetOptionSelected = 241,
  kImageContents = 250,
  kFrameContentDocument = 260,

  // ---- DOM events ----
  kAddEventListener = 300,
  kRemoveEventListener = 301,
  // Dispatch a synthetic event constructed on the Java side: arguments are
  // event kind code, event type string, and JSON initializer dictionary.
  kDispatchEvent = 302,
};

struct DomOpInfo {
  uint16_t code;
  // Property name on the renderer-side helper table.
  const char* name;
  // Expected return value kind. Null or undefined from JS always maps to kNone.
  DomKind result;
};

// Looks up metadata for an opcode, or returns nullptr if unknown.
const DomOpInfo* FindDomOp(uint16_t code);

// Returns the dispatch table pointer and size for startup verification against
// the renderer helper script.
const DomOpInfo* DomOpTable();
size_t DomOpCount();

}  // namespace vlx

#endif  // VLXHOST_DOM_OPS_H_
