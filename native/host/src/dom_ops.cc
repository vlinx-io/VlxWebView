#include "dom_ops.h"

namespace vlx {
namespace {

// Opcode, helper function name in the renderer script, and return value kind.
// Each name must match an exported property in dom_runtime.cc; mismatches log a
// warning when the renderer starts up (see DomRuntime::VerifyOps).
constexpr DomOpInfo kOps[] = {
    {uint16_t(DomOp::kDocument), "document", DomKind::kNode},

    {uint16_t(DomOp::kNodeValue), "nodeValue", DomKind::kString},
    {uint16_t(DomOp::kSetNodeValue), "setNodeValue", DomKind::kNone},
    {uint16_t(DomOp::kParent), "parent", DomKind::kNode},
    {uint16_t(DomOp::kChildren), "children", DomKind::kNodeList},
    {uint16_t(DomOp::kNextSibling), "nextSibling", DomKind::kNode},
    {uint16_t(DomOp::kPreviousSibling), "previousSibling", DomKind::kNode},
    {uint16_t(DomOp::kTextContent), "textContent", DomKind::kString},
    {uint16_t(DomOp::kSetTextContent), "setTextContent", DomKind::kNone},
    {uint16_t(DomOp::kNodeDocument), "nodeDocument", DomKind::kNode},
    {uint16_t(DomOp::kComparePosition), "comparePosition", DomKind::kInt},
    {uint16_t(DomOp::kXPath), "xPath", DomKind::kString},

    {uint16_t(DomOp::kAttributeValue), "attributeValue", DomKind::kString},
    {uint16_t(DomOp::kPutAttribute), "putAttribute", DomKind::kNone},
    {uint16_t(DomOp::kRemoveAttribute), "removeAttribute", DomKind::kNone},
    {uint16_t(DomOp::kHasAttribute), "hasAttribute", DomKind::kBool},
    {uint16_t(DomOp::kAttributes), "attributes", DomKind::kStringMap},
    {uint16_t(DomOp::kAttributeNodes), "attributeNodes", DomKind::kNodeList},
    {uint16_t(DomOp::kOwnerElement), "ownerElement", DomKind::kNode},

    {uint16_t(DomOp::kDocumentElement), "documentElement", DomKind::kNode},
    {uint16_t(DomOp::kBaseUri), "baseUri", DomKind::kString},
    {uint16_t(DomOp::kFocusedElement), "focusedElement", DomKind::kNode},

    {uint16_t(DomOp::kFindElementsById), "findElementsById", DomKind::kNodeList},
    {uint16_t(DomOp::kFindElementsByName), "findElementsByName", DomKind::kNodeList},
    {uint16_t(DomOp::kFindElementsByTagName), "findElementsByTagName", DomKind::kNodeList},
    {uint16_t(DomOp::kFindElementsByClassName), "findElementsByClassName", DomKind::kNodeList},
    {uint16_t(DomOp::kFindElementsByCss), "findElementsByCssSelector", DomKind::kNodeList},
    {uint16_t(DomOp::kFindElementById), "findElementById", DomKind::kNode},
    {uint16_t(DomOp::kFindElementByName), "findElementByName", DomKind::kNode},
    {uint16_t(DomOp::kFindElementByTagName), "findElementByTagName", DomKind::kNode},
    {uint16_t(DomOp::kFindElementByClassName), "findElementByClassName", DomKind::kNode},
    {uint16_t(DomOp::kFindElementByCss), "findElementByCssSelector", DomKind::kNode},
    {uint16_t(DomOp::kEvaluate), "evaluate", DomKind::kXPath},

    {uint16_t(DomOp::kInnerHtml), "innerHtml", DomKind::kString},
    {uint16_t(DomOp::kSetInnerHtml), "setInnerHtml", DomKind::kBool},
    {uint16_t(DomOp::kOuterHtml), "outerHtml", DomKind::kString},
    {uint16_t(DomOp::kSetOuterHtml), "setOuterHtml", DomKind::kBool},
    {uint16_t(DomOp::kInnerText), "innerText", DomKind::kString},
    {uint16_t(DomOp::kSetInnerText), "setInnerText", DomKind::kBool},

    {uint16_t(DomOp::kCreateElement), "createElement", DomKind::kNode},
    {uint16_t(DomOp::kCreateTextNode), "createTextNode", DomKind::kNode},
    {uint16_t(DomOp::kAppendChild), "appendChild", DomKind::kBool},
    {uint16_t(DomOp::kInsertChild), "insertChild", DomKind::kBool},
    {uint16_t(DomOp::kRemoveChild), "removeChild", DomKind::kBool},
    {uint16_t(DomOp::kReplaceChild), "replaceChild", DomKind::kBool},

    {uint16_t(DomOp::kClick), "click", DomKind::kNone},
    {uint16_t(DomOp::kFocus), "focus", DomKind::kNone},
    {uint16_t(DomOp::kBlur), "blur", DomKind::kNone},
    {uint16_t(DomOp::kScrollIntoView), "scrollIntoView", DomKind::kNone},
    {uint16_t(DomOp::kBoundingClientRect), "boundingClientRect", DomKind::kRect},
    {uint16_t(DomOp::kElementFromPoint), "elementFromPoint", DomKind::kNode},
    {uint16_t(DomOp::kUrlElementFromPoint), "urlElementFromPoint", DomKind::kNode},
    {uint16_t(DomOp::kPointUrls), "pointUrls", DomKind::kStringMap},

    {uint16_t(DomOp::kFormAction), "formAction", DomKind::kString},
    {uint16_t(DomOp::kFormName), "formName", DomKind::kString},
    {uint16_t(DomOp::kFormMethod), "formMethod", DomKind::kString},
    {uint16_t(DomOp::kFormSubmit), "formSubmit", DomKind::kNone},
    {uint16_t(DomOp::kFormReset), "formReset", DomKind::kNone},
    {uint16_t(DomOp::kFormControls), "formControls", DomKind::kNodeList},
    {uint16_t(DomOp::kControlEnabled), "controlEnabled", DomKind::kBool},
    {uint16_t(DomOp::kControlValue), "controlValue", DomKind::kString},
    {uint16_t(DomOp::kSetControlValue), "setControlValue", DomKind::kNone},
    {uint16_t(DomOp::kControlForm), "controlForm", DomKind::kNode},
    {uint16_t(DomOp::kInputType), "inputType", DomKind::kString},
    {uint16_t(DomOp::kInputChecked), "inputChecked", DomKind::kBool},
    {uint16_t(DomOp::kSetInputChecked), "setInputChecked", DomKind::kNone},
    {uint16_t(DomOp::kInputFileNames), "inputFileNames", DomKind::kStringList},
    {uint16_t(DomOp::kSelectOptions), "selectOptions", DomKind::kNodeList},
    {uint16_t(DomOp::kSelectMultiple), "selectMultiple", DomKind::kBool},
    {uint16_t(DomOp::kSetSelectMultiple), "setSelectMultiple", DomKind::kNone},
    {uint16_t(DomOp::kOptionSelected), "optionSelected", DomKind::kBool},
    {uint16_t(DomOp::kSetOptionSelected), "setOptionSelected", DomKind::kNone},
    {uint16_t(DomOp::kImageContents), "imageContents", DomKind::kStringList},
    {uint16_t(DomOp::kFrameContentDocument), "frameContentDocument", DomKind::kNode},
    {uint16_t(DomOp::kDocumentFrame), "documentFrame", DomKind::kString},

    {uint16_t(DomOp::kAddEventListener), "addEventListener", DomKind::kBool},
    {uint16_t(DomOp::kRemoveEventListener), "removeEventListener", DomKind::kBool},
    {uint16_t(DomOp::kDispatchEvent), "dispatchEvent", DomKind::kBool},
};

}  // namespace

const DomOpInfo* FindDomOp(uint16_t code) {
  for (const DomOpInfo& info : kOps) {
    if (info.code == code) {
      return &info;
    }
  }
  return nullptr;
}

const DomOpInfo* DomOpTable() {
  return kOps;
}

size_t DomOpCount() {
  return sizeof(kOps) / sizeof(kOps[0]);
}

}  // namespace vlx
