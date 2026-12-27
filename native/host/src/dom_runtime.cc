#include "dom_runtime.h"


#include <cstdio>
#include <cstdlib>
#include <iterator>
#include <utility>

#include "platform.h"
#include "v8_scope.h"

namespace vlx {
namespace {

// Per-context JS helper table initialized once in every V8 context.
//
// Three key properties:
//
// 1. **Invisible to the page global scope.** This IIFE returns a helper object
//    retained solely by C++; no global variable references it, so page scripts
//    cannot inspect, tamper with, or collide with it.
//
// 2. **Initialized before any page script executes.** Built inside
//    OnContextCreated, it captures pristine native prototype getters, setters,
//    and methods (such as getAttribute and querySelector) before page code can
//    mutate Element.prototype or other built-ins.
//
// 3. **One handle per distinct DOM node.** The `ids` WeakMap records any handle
//    already assigned to a node so subsequent lookups return the existing ID for
//    C++ to reuse, preventing duplicate handles across repeated traversals and
//    preserving Java Node identity.
//
// Edge case not guarded against: mutating NodeList.prototype.length or installing
// indexed property interceptors, since list iteration reads list.length / list[i].
constexpr char kHelperSource[] = R"JS(
(function () {
  'use strict';
  var getDesc = Object.getOwnPropertyDescriptor;
  var win = window;
  var ids = new WeakMap();

  function protoOf(name) {
    var ctor = win[name];
    return typeof ctor === 'function' ? ctor.prototype : null;
  }
  function descOf(name, protos) {
    for (var i = 0; i < protos.length; i++) {
      if (!protos[i]) continue;
      var d = getDesc(protos[i], name);
      if (d) return d;
    }
    return {};
  }
  function getterOf(name, protos) { return descOf(name, protos).get || null; }
  function setterOf(name, protos) { return descOf(name, protos).set || null; }
  function methodOf(name, protos) {
    for (var i = 0; i < protos.length; i++) {
      var p = protos[i];
      if (p && typeof p[name] === 'function') return p[name];
    }
    return null;
  }

  var NODE = protoOf('Node');
  var ELEMENT = protoOf('Element');
  var ATTR = protoOf('Attr');
  var DOCUMENT = protoOf('Document');
  var FRAGMENT = protoOf('DocumentFragment');
  var DOCS = [DOCUMENT, protoOf('HTMLDocument')];

  var gNodeType = getterOf('nodeType', [NODE]);
  var gNodeName = getterOf('nodeName', [NODE]);
  var gNodeValue = getterOf('nodeValue', [NODE]);
  var sNodeValue = setterOf('nodeValue', [NODE]);
  var gTextContent = getterOf('textContent', [NODE]);
  var sTextContent = setterOf('textContent', [NODE]);
  var gParentNode = getterOf('parentNode', [NODE]);
  var gChildNodes = getterOf('childNodes', [NODE]);
  var gNextSibling = getterOf('nextSibling', [NODE]);
  var gPrevSibling = getterOf('previousSibling', [NODE]);
  var gOwnerDocument = getterOf('ownerDocument', [NODE]);
  var mComparePosition = methodOf('compareDocumentPosition', [NODE]);

  var gAttributes = getterOf('attributes', [ELEMENT]);
  var mAttributeValue = methodOf('getAttribute', [ELEMENT]);
  var mSetAttribute = methodOf('setAttribute', [ELEMENT]);
  var mRemoveAttribute = methodOf('removeAttribute', [ELEMENT]);
  var mHasAttribute = methodOf('hasAttribute', [ELEMENT]);
  var mAttributeNames = methodOf('getAttributeNames', [ELEMENT]);
  var gOwnerElement = getterOf('ownerElement', [ATTR]);

  var mQuerySelector = methodOf('querySelector', [ELEMENT]);
  var mQuerySelectorAll = methodOf('querySelectorAll', [ELEMENT]);
  var mQuerySelectorDoc = methodOf('querySelector', DOCS);
  var mQuerySelectorAllDoc = methodOf('querySelectorAll', DOCS);
  var mQuerySelectorFrag = methodOf('querySelector', [FRAGMENT]);
  var mQuerySelectorAllFrag = methodOf('querySelectorAll', [FRAGMENT]);
  var mTagName = methodOf('getElementsByTagName', [ELEMENT]);
  var mTagNameDoc = methodOf('getElementsByTagName', DOCS);
  var mClassName = methodOf('getElementsByClassName', [ELEMENT]);
  var mClassNameDoc = methodOf('getElementsByClassName', DOCS);

  var aInnerHTML = descOf('innerHTML', [ELEMENT]);
  var aOuterHTML = descOf('outerHTML', [ELEMENT]);
  var aInnerText = descOf('innerText', [protoOf('HTMLElement')]);

  var XPATHRESULT = protoOf('XPathResult');
  var mEvaluate = methodOf('evaluate', DOCS);
  var gResultType = getterOf('resultType', [XPATHRESULT]);
  var gNumberValue = getterOf('numberValue', [XPATHRESULT]);
  var gStringValue = getterOf('stringValue', [XPATHRESULT]);
  var gBooleanValue = getterOf('booleanValue', [XPATHRESULT]);
  var gSingleNodeValue = getterOf('singleNodeValue', [XPATHRESULT]);
  var gSnapshotLength = getterOf('snapshotLength', [XPATHRESULT]);
  var mIterateNext = methodOf('iterateNext', [XPATHRESULT]);
  var mSnapshotItem = methodOf('snapshotItem', [XPATHRESULT]);

  var HTMLELEMENT = protoOf('HTMLElement');
  var mCreateElement = methodOf('createElement', DOCS);
  var mCreateTextNode = methodOf('createTextNode', DOCS);
  var mAppendChild = methodOf('appendChild', [NODE]);
  var mInsertBefore = methodOf('insertBefore', [NODE]);
  var mRemoveChild = methodOf('removeChild', [NODE]);
  var mReplaceChild = methodOf('replaceChild', [NODE]);
  var mClick = methodOf('click', [HTMLELEMENT]);
  var mFocus = methodOf('focus', [HTMLELEMENT]);
  var mBlur = methodOf('blur', [HTMLELEMENT]);
  var mScrollIntoView = methodOf('scrollIntoView', [ELEMENT]);
  var mBoundingRect = methodOf('getBoundingClientRect', [ELEMENT]);
  var mElementFromPoint = methodOf('elementFromPoint', DOCS);
  var mClosest = methodOf('closest', [ELEMENT]);
  var ANCHOR = protoOf('HTMLAnchorElement');
  var AREA = protoOf('HTMLAreaElement');
  var gAnchorHref = getterOf('href', [ANCHOR]);
  var gAreaHref = getterOf('href', [AREA]);
  var gImageSrc = getterOf('currentSrc', [protoOf('HTMLImageElement')]);

  var FORM = protoOf('HTMLFormElement');
  var INPUT = protoOf('HTMLInputElement');
  var SELECT = protoOf('HTMLSelectElement');
  var OPTION = protoOf('HTMLOptionElement');
  var TEXTAREA = protoOf('HTMLTextAreaElement');
  var BUTTON = protoOf('HTMLButtonElement');
  var IMAGE = protoOf('HTMLImageElement');
  var IFRAME = protoOf('HTMLIFrameElement');
  var FRAME = protoOf('HTMLFrameElement');
  var gFormAction = getterOf('action', [FORM]);
  var gFormName = getterOf('name', [FORM]);
  var gFormMethod = getterOf('method', [FORM]);
  var gFormElements = getterOf('elements', [FORM]);
  var mFormSubmit = methodOf('submit', [FORM]);
  var mFormReset = methodOf('reset', [FORM]);

  var gInputChecked = getterOf('checked', [INPUT]);
  var sInputChecked = setterOf('checked', [INPUT]);
  var gInputType = getterOf('type', [INPUT]);
  var gInputFiles = getterOf('files', [INPUT]);
  var gSelectOptions = getterOf('options', [SELECT]);
  var gSelectMultiple = getterOf('multiple', [SELECT]);
  var sSelectMultiple = setterOf('multiple', [SELECT]);
  var gOptionSelected = getterOf('selected', [OPTION]);
  var sOptionSelected = setterOf('selected', [OPTION]);
  var gFrameDocument = getterOf('contentDocument', [IFRAME, FRAME]);
  var gImageWidth = getterOf('naturalWidth', [IMAGE]);
  var gImageHeight = getterOf('naturalHeight', [IMAGE]);

  // Event prototypes and constructors
  var EVENT = protoOf('Event');
  var UIEVENT = protoOf('UIEvent');
  var MOUSEEVENT = protoOf('MouseEvent');
  var KEYEVENT = protoOf('KeyboardEvent');
  var WHEELEVENT = protoOf('WheelEvent');
  var MouseCtor = win.MouseEvent;
  var KeyCtor = win.KeyboardEvent;
  var WheelCtor = win.WheelEvent;
  var EventCtor = win.Event;
  var CustomCtor = win.CustomEvent;
  var TouchCtor = win.TouchEvent;
  var TouchPointCtor = win.Touch;
  var CUSTOMEVENT = protoOf('CustomEvent');
  var TOUCHEVENT = protoOf('TouchEvent');
  var TOUCH = protoOf('Touch');
  var gCustomDetail = getterOf('detail', [CUSTOMEVENT]);
  var gTouches = getterOf('touches', [TOUCHEVENT]);
  var gChangedTouches = getterOf('changedTouches', [TOUCHEVENT]);
  var gTargetTouches = getterOf('targetTouches', [TOUCHEVENT]);
  var touchNumbers = ['identifier', 'clientX', 'clientY', 'screenX', 'screenY',
                      'radiusX', 'radiusY', 'rotationAngle', 'force'];
  var gTouch = {};
  for (var ti = 0; ti < touchNumbers.length; ti++) {
    gTouch[touchNumbers[ti]] = getterOf(touchNumbers[ti], [TOUCH]);
  }
  var mDispatchEvent = methodOf('dispatchEvent', [protoOf('EventTarget')]);
  // Capture JSON helpers at context creation so later window.JSON overrides have no effect.
  var jsonStringify = win.JSON.stringify;
  var jsonParse = win.JSON.parse;
  var mAddEventListener = methodOf('addEventListener', [protoOf('EventTarget')]);
  var mRemoveEventListener = methodOf('removeEventListener', [protoOf('EventTarget')]);
  var mPreventDefault = methodOf('preventDefault', [EVENT]);
  var mStopPropagation = methodOf('stopPropagation', [EVENT]);
  var gEventType = getterOf('type', [EVENT]);
  var gEventPhase = getterOf('eventPhase', [EVENT]);
  var gEventBubbles = getterOf('bubbles', [EVENT]);
  var gEventCancelable = getterOf('cancelable', [EVENT]);
  // isTrusted is [LegacyUnforgeable] per spec: it lives as an unconfigurable own
  // property on each Event instance rather than on Event.prototype, so read it directly.
  var gEventTarget = getterOf('target', [EVENT]);
  var gDetail = getterOf('detail', [UIEVENT]);
  var mouseNumbers = ['clientX', 'clientY', 'screenX', 'screenY', 'offsetX', 'offsetY',
                      'pageX', 'pageY', 'button'];
  var gMouse = {};
  for (var mi = 0; mi < mouseNumbers.length; mi++) {
    gMouse[mouseNumbers[mi]] = getterOf(mouseNumbers[mi], [MOUSEEVENT]);
  }
  var gKeyKey = getterOf('key', [KEYEVENT]);
  var gKeyCode = getterOf('code', [KEYEVENT]);
  var gKeyRepeat = getterOf('repeat', [KEYEVENT]);
  var gDeltaX = getterOf('deltaX', [WHEELEVENT]);
  var gDeltaY = getterOf('deltaY', [WHEELEVENT]);
  var gDeltaMode = getterOf('deltaMode', [WHEELEVENT]);
  // MouseEvent.prototype and KeyboardEvent.prototype each define their own
  // getModifierState; calling the wrong one throws "Illegal invocation".
  var mMouseModifierState = methodOf('getModifierState', [MOUSEEVENT]);
  var mKeyModifierState = methodOf('getModifierState', [KEYEVENT]);

  var gDocumentElement = getterOf('documentElement', DOCS);
  var gBaseURI = getterOf('baseURI', [NODE]);
  var gDocURL = getterOf('URL', DOCS);
  var gActiveElement = getterOf('activeElement', DOCS);

  // Read window.document dynamically since a context may replace its document (e.g., about:blank).
  var gWindowDocument = getterOf('document', [Object.getPrototypeOf(win), protoOf('Window')]);
  var capturedDocument = win.document;
  function currentDocument() {
    return gWindowDocument ? gWindowDocument.call(win) : capturedDocument;
  }

  // Pack a node for C++ as [node, nodeType, nodeName, existingHandleOrEmpty].
  // Including nodeType and nodeName avoids an extra round trip when Java creates
  // the concrete Node wrapper.
  function wrap(node) {
    if (node === null || node === undefined) return null;
    return [node, gNodeType.call(node), gNodeName.call(node), ids.get(node) || ''];
  }
  function wrapAll(list) {
    var out = [];
    if (!list) return out;
    for (var i = 0, len = list.length; i < len; i++) {
      var node = list[i];
      out[out.length] = node;
      out[out.length] = gNodeType.call(node);
      out[out.length] = gNodeName.call(node);
      out[out.length] = ids.get(node) || '';
    }
    return out;
  }

  // Compute the 1-based XPath of a node within its document, disambiguating same-named siblings.
  function xPathOf(node) {
    var parts = [];
    var current = node;
    while (current) {
      var type = gNodeType.call(current);
      if (type === 9) break;                       // Stop at Document
      var name = gNodeName.call(current);
      if (type === 1) {
        name = name.toLowerCase();
      } else if (type === 3) {
        name = 'text()';
      } else if (type === 8) {
        name = 'comment()';
      } else if (type === 2) {
        parts[parts.length] = '@' + name;
        current = gOwnerElement ? gOwnerElement.call(current) : null;
        continue;
      }
      var index = 1;
      var sibling = gPrevSibling.call(current);
      while (sibling) {
        if (gNodeType.call(sibling) === type && gNodeName.call(sibling) === gNodeName.call(current)) {
          index++;
        }
        sibling = gPrevSibling.call(sibling);
      }
      parts[parts.length] = name + '[' + index + ']';
      current = gParentNode.call(current);
    }
    var path = '';
    for (var i = parts.length - 1; i >= 0; i--) {
      path += '/' + parts[i];
    }
    return path === '' ? '/' : path;
  }

  // Select the prototype method matching the node's brand (Element, Document, or
  // DocumentFragment) to avoid "Illegal invocation".
  function byType(node, forElement, forDocument, forFragment) {
    var type = gNodeType.call(node);
    if (type === 9) return forDocument;
    if (type === 11) return forFragment || forDocument;
    return forElement;
  }
  function queryAll(node, selector) {
    return byType(node, mQuerySelectorAll, mQuerySelectorAllDoc, mQuerySelectorAllFrag)
        .call(node, selector);
  }
  function queryOne(node, selector) {
    return byType(node, mQuerySelector, mQuerySelectorDoc, mQuerySelectorFrag)
        .call(node, selector);
  }
  // Escape backslashes and double quotes inside CSS attribute selector string literals.
  function attrSelector(name, value) {
    return '[' + name + '="' + String(value).replace(/\\/g, '\\\\').replace(/"/g, '\\"') + '"]';
  }
  function firstOf(list) {
    return list && list.length > 0 ? list[0] : null;
  }
  function tagNames(node, name) {
    return byType(node, mTagName, mTagNameDoc, null).call(node, name);
  }
)JS"
// Split into adjacent string literals to stay below MSVC's 16 KB per-literal limit (C2026).
R"JS(  function classNames(node, name) {
    return byType(node, mClassName, mClassNameDoc, null).call(node, name);
  }
  // Setters such as innerHTML or outerHTML can throw (e.g., outerHTML on a node
  // with no parent); return a boolean status instead of failing the RPC.
  function trySet(setter, node, value) {
    if (!setter) return false;
    try {
      setter.call(node, value);
      return true;
    } catch (e) {
      return false;
    }
  }
)JS"
// Adjacent string literal continuation (MSVC 16 KB limit); keep segments consistent as one script.
R"JS(
  // Properties like value, disabled, and form live on each form control's own
  // prototype; dispatch based on tag name to avoid "Illegal invocation".
  function controlAccessor(node, name, wantSetter) {
    var tag = gNodeName.call(node);
    var proto = tag === 'INPUT' ? INPUT
        : tag === 'SELECT' ? SELECT
        : tag === 'TEXTAREA' ? TEXTAREA
        : tag === 'BUTTON' ? BUTTON : null;
    if (!proto) return null;
    var d = getDesc(proto, name);
    return d ? (wantSetter ? d.set : d.get) : null;
  }

  var sink = null;
  var listeners = Object.create(null);

  // Fall back gracefully if a prototype getter was unavailable on this engine build.
  function read(getter, target, fallback) {
    return getter ? getter.call(target) : fallback;
  }

  function modifiersOf(e, isKey) {
    var bits = 0;
    var state = isKey ? mKeyModifierState : mMouseModifierState;
    if (!state) return bits;
    if (state.call(e, 'Alt')) bits |= 1;
    if (state.call(e, 'Control')) bits |= 2;
    if (state.call(e, 'Shift')) bits |= 4;
    if (state.call(e, 'Meta')) bits |= 8;
    if (state.call(e, 'AltGraph')) bits |= 16;
    return bits;
  }

  // Flatten event fields into a fixed-position array using pre-captured native
  // getters so page scripts mutating event properties cannot spoof values.
  function packTouchList(list) {
    var out = [];
    if (!list) return out;
    for (var i = 0; i < list.length; i++) {
      var t = list[i];
      var fields = [];
      for (var j = 0; j < touchNumbers.length; j++) {
        fields.push(read(gTouch[touchNumbers[j]], t, 0));
      }
      out.push(fields);
    }
    return out;
  }

  // Non-JSON-serializable custom event payloads (functions, DOM nodes, cycles) fall back to empty.
  function safeStringify(value) {
    try {
      var text = jsonStringify(value);
      return text === undefined ? '' : text;
    } catch (err) {
      return '';
    }
  }

  function packEvent(e) {
    var isMouse = MouseCtor && e instanceof MouseCtor;
    var isWheel = WheelCtor && e instanceof WheelCtor;
    var isKey = KeyCtor && e instanceof KeyCtor;
    var isCustom = CustomCtor && e instanceof CustomCtor;
    var isTouch = TouchCtor && e instanceof TouchCtor;
    var kind = isWheel ? 3 : (isMouse ? 1 : (isKey ? 2 : (isCustom ? 4 : (isTouch ? 5 : 0))));
    var target = read(gEventTarget, e, null);
    var out = [read(gEventType, e, ''), read(gEventPhase, e, 0), read(gEventBubbles, e, false),
               read(gEventCancelable, e, false), e.isTrusted === true, kind,
               (isMouse || isKey) ? modifiersOf(e, isKey && !isMouse) : 0];
    // Event target: include only if it is a DOM Node (targets such as window or XMLHttpRequest are omitted).
    if (target && typeof gNodeType.call === 'function' && target.nodeType !== undefined) {
      out[7] = target;
      out[8] = gNodeType.call(target);
      out[9] = gNodeName.call(target);
      out[10] = ids.get(target) || '';
    } else {
      out[7] = null; out[8] = 0; out[9] = ''; out[10] = '';
    }
    for (var i = 0; i < mouseNumbers.length; i++) {
      out[11 + i] = isMouse ? read(gMouse[mouseNumbers[i]], e, 0) : 0;
    }
    out[20] = (isMouse || isKey) ? read(gDetail, e, 0) : 0;
    out[21] = isKey ? read(gKeyKey, e, '') : '';
    out[22] = isKey ? read(gKeyCode, e, '') : '';
    out[23] = isKey ? read(gKeyRepeat, e, false) : false;
    out[24] = isWheel ? read(gDeltaX, e, 0) : 0;
    out[25] = isWheel ? read(gDeltaY, e, 0) : 0;
    out[26] = isWheel ? read(gDeltaMode, e, 0) : 0;
    if (isCustom) {
      out[27] = safeStringify(read(gCustomDetail, e, null));
    } else if (isTouch) {
      out[27] = safeStringify([packTouchList(read(gTouches, e, null)),
                               packTouchList(read(gChangedTouches, e, null)),
                               packTouchList(read(gTargetTouches, e, null))]);
    } else {
      out[27] = '';
    }
    return out;
  }

  // Convert Java touch descriptors into DOM Touch instances (Touch constructor requires target).
  function makeTouches(list, target) {
    var out = [];
    if (!list || !TouchPointCtor) return out;
    for (var i = 0; i < list.length; i++) {
      var init = list[i];
      init.target = target;
      out.push(new TouchPointCtor(init));
    }
    return out;
  }

  return {
    // Records an assigned handle ID in the WeakMap so future references to the same node reuse it.
    remember: function (node, id) { ids.set(node, id); },
    // Plain objects spoofing nodeType, prototypes, or Symbol.toStringTag fail native Node getters.
    tryWrapNode: function (value) {
      try { return wrap(value); } catch (error) { return null; }
    },
    // Installs the native V8 callback used to deliver DOM events back to C++.
    setEventSink: function (fn) { sink = fn; },
    // Installs auxiliary notifications: hovered link text on contextmenu and DOMContentLoaded.
    setInfoSink: function (fn) {
      win.addEventListener('contextmenu', function (e) {
        try {
          var t = e.target;
          var el = t && t.nodeType === 1 ? t : (t ? t.parentElement : null);
          var a = el && el.closest ? el.closest('a[href],area[href]') : null;
          fn('contextmenu', a ? String(a.textContent || '').trim() : '');
        } catch (err) {}
      }, true);
      var d = currentDocument();
      if (d) {
        if (d.readyState === 'loading') {
          d.addEventListener('DOMContentLoaded', function () { fn('loaded', ''); });
        }
      }
    },

    document: function () { return wrap(currentDocument()); },

    nodeValue: function (n) { return gNodeValue.call(n); },
    setNodeValue: function (n, v) { sNodeValue.call(n, v); },
    parent: function (n) { return wrap(gParentNode.call(n)); },
    children: function (n) { return wrapAll(gChildNodes.call(n)); },
    nextSibling: function (n) { return wrap(gNextSibling.call(n)); },
    previousSibling: function (n) { return wrap(gPrevSibling.call(n)); },
    textContent: function (n) { return gTextContent.call(n); },
    setTextContent: function (n, v) { sTextContent.call(n, v); },
    documentFrame: function (n) { return ''; },
    nodeDocument: function (n) {
      return wrap(gNodeType.call(n) === 9 ? n : gOwnerDocument.call(n));
    },
    comparePosition: function (n, other) { return mComparePosition.call(n, other); },
    xPath: function (n) { return xPathOf(n); },

    attributeValue: function (n, name) {
      var value = mAttributeValue.call(n, name);
      return value === null ? '' : value;
    },
    putAttribute: function (n, name, value) { mSetAttribute.call(n, name, value); },
    removeAttribute: function (n, name) { mRemoveAttribute.call(n, name); },
    hasAttribute: function (n, name) { return mHasAttribute.call(n, name); },
    attributes: function (n) {
      var names = mAttributeNames.call(n);
      var out = [];
      for (var i = 0; i < names.length; i++) {
        out[out.length] = names[i];
        out[out.length] = mAttributeValue.call(n, names[i]);
      }
      return out;
    },
    attributeNodes: function (n) { return wrapAll(gAttributes.call(n)); },
    ownerElement: function (n) { return wrap(gOwnerElement.call(n)); },

    findElementsById: function (n, id) { return wrapAll(queryAll(n, attrSelector('id', id))); },
    findElementById: function (n, id) { return wrap(queryOne(n, attrSelector('id', id))); },
    findElementsByName: function (n, name) {
      return wrapAll(queryAll(n, attrSelector('name', name)));
    },
    findElementByName: function (n, name) {
      return wrap(queryOne(n, attrSelector('name', name)));
    },
    findElementsByTagName: function (n, name) { return wrapAll(tagNames(n, name)); },
    findElementByTagName: function (n, name) { return wrap(firstOf(tagNames(n, name))); },
    findElementsByClassName: function (n, name) { return wrapAll(classNames(n, name)); },
    findElementByClassName: function (n, name) { return wrap(firstOf(classNames(n, name))); },
    findElementsByCssSelector: function (n, selector) { return wrapAll(queryAll(n, selector)); },
    findElementByCssSelector: function (n, selector) { return wrap(queryOne(n, selector)); },

    // Evaluates an XPath expression and packs [resultType, number, string, boolean, nodeQuads...].
    //
    // Iterator results are eagerly drained here rather than keeping a live
    // XPathResult handle in the renderer, avoiding cross-process iterator
    // lifecycle tracking (native DOM iterators invalidate on document mutation
    // anyway; eager draining simply snapshots the matched nodes up front).
    evaluate: function (n, expression, type) {
      var doc = gNodeType.call(n) === 9 ? n : gOwnerDocument.call(n);
      var result = mEvaluate.call(doc, expression, n, null, type, null);
      var actual = gResultType.call(result);
      var out = [actual,
                 actual === 1 ? gNumberValue.call(result) : 0,
                 actual === 2 ? gStringValue.call(result) : '',
                 actual === 3 ? gBooleanValue.call(result) : false];
      function append(node) {
        if (!node) return;
        out[out.length] = node;
        out[out.length] = gNodeType.call(node);
        out[out.length] = gNodeName.call(node);
        out[out.length] = ids.get(node) || '';
      }
      if (actual === 4 || actual === 5) {
        var item = mIterateNext.call(result);
        while (item) {
          append(item);
          item = mIterateNext.call(result);
        }
      } else if (actual === 6 || actual === 7) {
        var length = gSnapshotLength.call(result);
        for (var i = 0; i < length; i++) {
          append(mSnapshotItem.call(result, i));
        }
      } else if (actual === 8 || actual === 9) {
        append(gSingleNodeValue.call(result));
      }
      return out;
    },

    createElement: function (d, tagName) { return wrap(mCreateElement.call(d, tagName)); },
    createTextNode: function (d, text) { return wrap(mCreateTextNode.call(d, text)); },
    // Tree-mutation operations return a boolean flag rather than throwing across
    // IPC when the DOM rejects an invalid hierarchy or non-child argument.
    appendChild: function (n, child) {
      try { mAppendChild.call(n, child); return true; } catch (e) { return false; }
    },
    insertChild: function (n, child, before) {
      try { mInsertBefore.call(n, child, before); return true; } catch (e) { return false; }
    },
    removeChild: function (n, child) {
      try { mRemoveChild.call(n, child); return true; } catch (e) { return false; }
    },
    replaceChild: function (n, newChild, oldChild) {
      try { mReplaceChild.call(n, newChild, oldChild); return true; } catch (e) { return false; }
    },

    click: function (n) {
      if (!mClick) throw new TypeError('click is not supported on this node');
      mClick.call(n);
    },
    focus: function (n) { mFocus.call(n); },
    blur: function (n) { mBlur.call(n); },
    scrollIntoView: function (n, alignToTop) { mScrollIntoView.call(n, alignToTop); },
    // Hit testing in viewport coordinates; links resolve via closest a[href]/area[href]
    // and read the resolved href property rather than the raw attribute.
    elementFromPoint: function (d, x, y) { return wrap(mElementFromPoint.call(d, x, y)); },
    urlElementFromPoint: function (d, x, y) {
      var hit = mElementFromPoint.call(d, x, y);
      return wrap(hit ? mClosest.call(hit, 'a[href],area[href]') : null);
    },
    pointUrls: function (d, x, y) {
      var hit = mElementFromPoint.call(d, x, y);
      var link = hit ? mClosest.call(hit, 'a[href],area[href]') : null;
      var linkUrl = '';
      if (link) linkUrl = (ANCHOR && link instanceof win.HTMLAnchorElement)
          ? read(gAnchorHref, link, '') : read(gAreaHref, link, '');
      var imageUrl = (hit && win.HTMLImageElement && hit instanceof win.HTMLImageElement)
          ? read(gImageSrc, hit, '') : '';
      return ['linkUrl', String(linkUrl), 'imageUrl', String(imageUrl)];
    },
    boundingClientRect: function (n) {
      var rect = mBoundingRect.call(n);
      return [rect.x, rect.y, rect.width, rect.height];
    },

    innerHtml: function (n) { return aInnerHTML.get.call(n); },
    setInnerHtml: function (n, html) { return trySet(aInnerHTML.set, n, html); },
    outerHtml: function (n) { return aOuterHTML.get.call(n); },
    setOuterHtml: function (n, html) { return trySet(aOuterHTML.set, n, html); },
    innerText: function (n) { return aInnerText.get ? aInnerText.get.call(n) : n.innerText; },
)JS"
// Split into adjacent string literals to stay below MSVC's 16 KB per-literal limit (C2026).
R"JS(    setInnerText: function (n, text) { return trySet(aInnerText.set, n, text); },

    formAction: function (n) { return gFormAction.call(n); },
    formName: function (n) { return gFormName.call(n); },
    formMethod: function (n) { return gFormMethod.call(n); },
    formSubmit: function (n) { mFormSubmit.call(n); },
    formReset: function (n) { mFormReset.call(n); },
    formControls: function (n) { return wrapAll(gFormElements.call(n)); },

    controlEnabled: function (n) {
      var getter = controlAccessor(n, 'disabled', false);
      return getter ? !getter.call(n) : true;
    },
    controlValue: function (n) {
      var getter = controlAccessor(n, 'value', false);
      return getter ? getter.call(n) : '';
    },
    setControlValue: function (n, value) {
      var setter = controlAccessor(n, 'value', true);
      if (setter) setter.call(n, value);
    },
    controlForm: function (n) {
      var getter = controlAccessor(n, 'form', false);
      return wrap(getter ? getter.call(n) : null);
    },

    inputType: function (n) { return gInputType.call(n); },
    inputChecked: function (n) { return gInputChecked.call(n); },
    setInputChecked: function (n, checked) { sInputChecked.call(n, checked); },
    inputFileNames: function (n) {
      var files = gInputFiles.call(n);
      var out = [];
      if (!files) return out;
      for (var i = 0; i < files.length; i++) {
        out[out.length] = files[i].name;
      }
      return out;
    },

    selectOptions: function (n) { return wrapAll(gSelectOptions.call(n)); },
    selectMultiple: function (n) { return gSelectMultiple.call(n); },
    setSelectMultiple: function (n, multiple) { sSelectMultiple.call(n, multiple); },
    optionSelected: function (n) { return gOptionSelected.call(n); },
    setOptionSelected: function (n, selected) { sOptionSelected.call(n, selected); },

    // Read image pixels by drawing onto a 2D canvas. Cross-origin images without
    // CORS taint the canvas and cause getImageData to throw SecurityError per browser policy.
    imageContents: function (n) {
      var width = gImageWidth.call(n);
      var height = gImageHeight.call(n);
      if (!width || !height) return ['0', '0', ''];
      var canvas = mCreateElement.call(currentDocument(), 'canvas');
      canvas.width = width;
      canvas.height = height;
      var context = canvas.getContext('2d');
      context.drawImage(n, 0, 0);
      var data = context.getImageData(0, 0, width, height).data;
      // Encode as Base64 because CefV8Value cannot read raw ArrayBuffer bytes directly.
      var binary = '';
      var chunk = 8192;
      for (var i = 0; i < data.length; i += chunk) {
        binary += String.fromCharCode.apply(null, data.subarray(i, i + chunk));
      }
      return [String(width), String(height), win.btoa(binary)];
    },

    frameContentDocument: function (n) {
      return wrap(gFrameDocument ? gFrameDocument.call(n) : null);
    },

    // Event listeners: preventDefault and stopPropagation flags are fixed at
    // registration time because synchronous DOM event dispatch cannot block on
    // an asynchronous cross-process round trip to Java.
    addEventListener: function (n, type, capture, prevent, stop, id) {
      if (!sink) return false;
      var wrapper = function (event) {
        // Never allow internal errors to escape into the page: an uncaught exception
        // here would appear as a page script error and disrupt other page listeners.
        try {
          if (prevent && read(gEventCancelable, event, false)) mPreventDefault.call(event);
          if (stop) mStopPropagation.call(event);
          sink(id, packEvent(event));
        } catch (e) {
          // If reading event fields fails, drop this event rather than throwing
          // into page code, but report the error to the host stderr log so
          // missing events are never silently swallowed.
          sink(id, null, String(e && e.message ? e.message : e));
        }
      };
      listeners[id] = {node: n, type: type, capture: capture, wrapper: wrapper};
      mAddEventListener.call(n, type, wrapper, capture);
      return true;
    },
    removeEventListener: function (n, id) {
      var entry = listeners[id];
      if (!entry) return false;
      mRemoveEventListener.call(entry.node, entry.type, entry.wrapper, entry.capture);
      delete listeners[id];
      return true;
    },
    // Dispatch a synthetic event requested by Java. Kinds: 0 Event, 1 MouseEvent,
    // 2 KeyboardEvent, 3 WheelEvent, 4 CustomEvent, 5 TouchEvent.
    // Creates a real DOM Event instance received by both page and Java listeners,
    // returning false if preventDefault() was called.
    dispatchEvent: function (n, kind, type, initJson) {
      var init = jsonParse(initJson);
      var event;
      switch (kind) {
        case 1: event = new MouseCtor(type, init); break;
        case 2: event = new KeyCtor(type, init); break;
        case 3: event = new WheelCtor(type, init); break;
        case 4: event = new CustomCtor(type, init); break;
        case 5:
          if (!TouchCtor) throw new Error('TouchEvent is not supported on this page');
          init.touches = makeTouches(init.touches, n);
          init.changedTouches = makeTouches(init.changedTouches, n);
          init.targetTouches = makeTouches(init.targetTouches, n);
          event = new TouchCtor(type, init);
          break;
        default: event = new EventCtor(type, init); break;
      }
      return mDispatchEvent.call(n, event);
    },

    documentElement: function (d) { return wrap(gDocumentElement.call(d)); },
    // Fall back to document.URL when baseURI is empty.
    baseUri: function (d) { return gBaseURI.call(d) || gDocURL.call(d); },
    focusedElement: function (d) {
      var active = gActiveElement.call(d);
      // When nothing is focused, activeElement defaults to BODY; treat that as no focused element.
      return wrap(active && gNodeName.call(active) !== 'BODY' ? active : null);
    }
  };
}))JS";

int64_t ParseId(const CefString& text) {
  return std::strtoll(text.ToString().c_str(), nullptr, 10);
}

// Extracts a human-readable message from a V8 exception on `value`.
std::string ExceptionText(CefRefPtr<CefV8Value> value) {
  if (!value || !value->HasException()) {
    return std::string();
  }
  CefRefPtr<CefV8Exception> exception = value->GetException();
  value->ClearException();
  return exception ? exception->GetMessage().ToString() : std::string("Unknown JavaScript exception");
}

}  // namespace

// Forwards contextmenu link text and DOMContentLoaded notifications to the browser process.
class DomInfoSink : public CefV8Handler {
 public:
  bool Execute(const CefString& name,
               CefRefPtr<CefV8Value> object,
               const CefV8ValueList& arguments,
               CefRefPtr<CefV8Value>& retval,
               CefString& exception) override {
    CefRefPtr<CefV8Context> context = CefV8Context::GetCurrentContext();
    CefRefPtr<CefFrame> frame = context ? context->GetFrame() : nullptr;
    retval = CefV8Value::CreateUndefined();
    if (!frame || arguments.size() < 2 || !arguments[0]->IsString()) {
      return true;
    }
    const std::string kind = arguments[0]->GetStringValue().ToString();
    CefRefPtr<CefProcessMessage> message = CefProcessMessage::Create(
        kind == "contextmenu" ? dommsg::kContextMenuInfo : dommsg::kDomLoaded);
    message->GetArgumentList()->SetString(0, arguments[1]->GetStringValue());
    frame->SendProcessMessage(PID_BROWSER, message);
    return true;
  }
  IMPLEMENT_REFCOUNTING(DomInfoSink);
};

bool DomEventSink::Execute(const CefString& name,
                           CefRefPtr<CefV8Value> object,
                           const CefV8ValueList& arguments,
                           CefRefPtr<CefV8Value>& retval,
                           CefString& exception) {
  // A third string argument signals that packing event fields failed; log it before dropping.
  if (arguments.size() >= 3 && arguments[2]->IsString()) {
    fprintf(stderr, "[vlxhost] Failed to read DOM event fields; dropping event: %s\n",
            arguments[2]->GetStringValue().ToString().c_str());
    retval = CefV8Value::CreateUndefined();
    return true;
  }
  if (arguments.size() < 2 || !arguments[0]->IsString() || !arguments[1]->IsArray()) {
    exception = "Invalid arguments passed to internal event sink";
    return true;
  }
  owner_->OnPageEvent(arguments[0]->GetStringValue(), arguments[1]);
  retval = CefV8Value::CreateUndefined();
  return true;
}

DomRuntime::DomRuntime() {
  id_salt_ = 0;
  event_sink_ = new DomEventSink(this);
}

void DomRuntime::OnContextCreated(CefRefPtr<CefFrame> frame, CefRefPtr<CefV8Context> context) {
  id_salt_ = RendererHandleSalt(frame->GetIdentifier().ToString());
  EnsureContext(context);
}

void DomRuntime::OnContextReleased(CefRefPtr<CefFrame> frame, CefRefPtr<CefV8Context> context) {
  ContextEntry* entry = FindContext(context);
  if (!entry) {
    return;
  }
  const int64_t context_id = entry->context_id;

  for (auto it = handles_.begin(); it != handles_.end();) {
    it = it->second.context_id == context_id ? handles_.erase(it) : std::next(it);
  }
  for (auto it = contexts_.begin(); it != contexts_.end(); ++it) {
    if (it->context_id == context_id) {
      contexts_.erase(it);
      break;
    }
  }

  // Notify the browser process so Java invalidates every Node belonging to this
  // context immediately with a clear "page has navigated" state rather than
  // failing later with a generic missing-handle error.
  if (frame) {
    CefRefPtr<CefProcessMessage> message = CefProcessMessage::Create(dommsg::kContextGone);
    message->GetArgumentList()->SetString(0, std::to_string(context_id));
    frame->SendProcessMessage(PID_BROWSER, message);
  }
}

DomRuntime::ContextEntry* DomRuntime::FindContext(CefRefPtr<CefV8Context> context) {
  if (!context) {
    return nullptr;
  }
  for (ContextEntry& entry : contexts_) {
    if (entry.context && entry.context->IsSame(context)) {
      return &entry;
    }
  }
  return nullptr;
}

DomRuntime::ContextEntry* DomRuntime::FindContextById(int64_t context_id) {
  for (ContextEntry& entry : contexts_) {
    if (entry.context_id == context_id) {
      return &entry;
    }
  }
  return nullptr;
}

DomRuntime::ContextEntry* DomRuntime::EnsureContext(CefRefPtr<CefV8Context> context) {
  if (ContextEntry* existing = FindContext(context)) {
    return existing;
  }
  ScopedContext scope(context);
  if (!scope.ok()) {
    return nullptr;
  }
  if (id_salt_ == 0) {
    const auto frame = context->GetFrame();
    id_salt_ = RendererHandleSalt(frame ? frame->GetIdentifier().ToString() : std::string());
  }
  CefRefPtr<CefV8Value> factory;
  CefRefPtr<CefV8Exception> exception;
  if (!context->Eval(kHelperSource, "vlx://dom", 0, factory, exception) || !factory ||
      !factory->IsFunction()) {
    setup_error_ = exception ? exception->GetMessage().ToString() : "No exception message";
    fprintf(stderr, "[vlxhost] Failed to evaluate DOM helper script: %s\n", setup_error_.c_str());
    return nullptr;
  }
  CefRefPtr<CefV8Value> helpers = factory->ExecuteFunction(nullptr, CefV8ValueList());
  if (!helpers || !helpers->IsObject()) {
    setup_error_ = ExceptionText(factory);
    fprintf(stderr, "[vlxhost] Failed to initialize DOM helper table: %s\n", setup_error_.c_str());
    return nullptr;
  }
  setup_error_.clear();

  CefRefPtr<CefV8Value> set_sink = helpers->GetValue("setEventSink");
  if (set_sink && set_sink->IsFunction()) {
    CefV8ValueList args;
    args.push_back(CefV8Value::CreateFunction("vlxDomEvent", event_sink_));
    set_sink->ExecuteFunction(helpers, args);
  }
  CefRefPtr<CefV8Value> set_info = helpers->GetValue("setInfoSink");
  if (set_info && set_info->IsFunction()) {
    CefV8ValueList args;
    args.push_back(CefV8Value::CreateFunction("vlxDomInfo", new DomInfoSink()));
    set_info->ExecuteFunction(helpers, args);
  }

  ContextEntry entry;
  entry.context = context;
  entry.helpers = helpers;
  entry.context_id = id_salt_ | (next_context_++);
  contexts_.push_back(entry);
  ContextEntry* stored = &contexts_.back();
  VerifyOps(*stored);
  return stored;
}

// The opcode table and JS helper script are maintained separately; verify once
// per renderer process that every declared helper name exists on the JS object.
void DomRuntime::VerifyOps(const ContextEntry& entry) {
  if (ops_verified_) {
    return;
  }
  ops_verified_ = true;
  const DomOpInfo* table = DomOpTable();
  for (size_t i = 0; i < DomOpCount(); i++) {
    CefRefPtr<CefV8Value> function = entry.helpers->GetValue(table[i].name);
    if (!function || !function->IsFunction()) {
      fprintf(stderr, "[vlxhost] DOM op %u function '%s' is missing from helper script\n",
              unsigned(table[i].code), table[i].name);
    }
  }
}

void DomRuntime::HandleCall(CefRefPtr<CefFrame> frame, CefRefPtr<CefListValue> args) {
  if (!frame || !args || args->GetSize() < 4) {
    return;
  }
  const std::string call_id = args->GetString(0).ToString();
  const int64_t target = ParseId(args->GetString(1));
  const uint16_t code = uint16_t(args->GetInt(2));
  const int argc = args->GetInt(3);

  const DomOpInfo* op = FindDomOp(code);
  if (!op) {
    ReplyError(frame, call_id, "Unknown DOM operation code: " + std::to_string(code));
    return;
  }

  // The target node determines which V8 context executes the operation.
  // target == 0 fetches the document of the current frame's context.
  ContextEntry* entry = nullptr;
  CefRefPtr<CefV8Value> target_value;
  if (target == 0) {
    entry = EnsureContext(frame->GetV8Context());
    if (!entry) {
      ReplyError(frame, call_id,
                 setup_error_.empty()
                     ? std::string("No V8 context is available for this frame yet")
                     : ("DOM helper table failed to initialize; DOM operations are unavailable: " +
                        setup_error_));
      return;
    }
  } else {
    auto it = handles_.find(target);
    if (it == handles_.end()) {
      ReplyError(frame, call_id,
                 "Node handle is invalid (already closed or the page has navigated)");
      return;
    }
    entry = FindContextById(it->second.context_id);
    if (!entry) {
      ReplyError(frame, call_id, "The page context for this node no longer exists");
      return;
    }
    target_value = it->second.value;
  }

  ScopedContext scope(entry->context);
  if (!scope.ok()) {
    ReplyError(frame, call_id, "Failed to enter the V8 context for this node");
    return;
  }

  CefV8ValueList call_args;
  if (target_value) {
    call_args.push_back(target_value);
  }
  for (int i = 0; i < argc; i++) {
    DomValue argument;
    if (!DecodeDomValue(args->GetList(size_t(4 + i)), &argument)) {
      ReplyError(frame, call_id, "Failed to decode argument " + std::to_string(i + 1));
      return;
    }
    bool missing = false;
    CefRefPtr<CefV8Value> restored = Restore(argument, &missing);
    if (missing) {
      ReplyError(frame, call_id,
                 "Argument " + std::to_string(i + 1) +
                     " is an invalid node handle (already closed or the page has navigated)");
      return;
    }
    call_args.push_back(restored);
  }

  // Resolve which frame owns a document by comparing its defaultView (window)
  // against the global objects of frames in this renderer process. Same-origin
  // child frame documents can be obtained from a parent frame's V8 context, so
  // checking the handle's recorded context alone would misattribute them.
  if (code == uint16_t(DomOp::kDocumentFrame)) {
    CefRefPtr<CefV8Value> document = target_value;
    if (document && document->IsObject()) {
      CefRefPtr<CefV8Value> owner = document->GetValue("ownerDocument");
      if (owner && owner->IsObject()) document = owner;
    }
    CefRefPtr<CefV8Value> window = document && document->IsObject() ? document->GetValue("defaultView") : nullptr;
    // Empty string identifies the main frame on the Java side; "-" means no match.
    std::string found = "-";
    if (window && window->IsObject()) {
      CefRefPtr<CefBrowser> browser = frame->GetBrowser();
      std::vector<CefString> ids;
      if (browser) browser->GetFrameIdentifiers(ids);
      for (const CefString& id : ids) {
        CefRefPtr<CefFrame> candidate = browser->GetFrameByIdentifier(id);
        CefRefPtr<CefV8Context> context = candidate ? candidate->GetV8Context() : nullptr;
        if (context && context->IsValid() && context->GetGlobal()->IsSame(window)) {
          found = candidate->IsMain() ? std::string() : id.ToString();
          break;
        }
      }
    }
    Reply(frame, call_id, DomValue::Str(found));
    return;
  }

  CefRefPtr<CefV8Value> function = entry->helpers->GetValue(op->name);
  if (!function || !function->IsFunction()) {
    ReplyError(frame, call_id, std::string("Helper function not found: ") + op->name);
    return;
  }
  CefRefPtr<CefV8Value> result =
      function->ExecuteFunctionWithContext(entry->context, entry->helpers, call_args);
  if (!result) {
    const std::string text = ExceptionText(function);
    ReplyError(frame, call_id,
               text.empty() ? std::string("DOM operation failed without a V8 exception message")
                            : ("DOM operation threw an exception: " + text));
    return;
  }
  Reply(frame, call_id, ConvertResult(entry, result, op->result));
}

void DomRuntime::HandleRelease(CefRefPtr<CefListValue> args) {
  if (!args || args->GetSize() < 1) {
    return;
  }
  const int count = args->GetInt(0);
  for (int i = 0; i < count && size_t(1 + i) < args->GetSize(); i++) {
    handles_.erase(ParseId(args->GetString(size_t(1 + i))));
  }
}

// Fixed-position array layout produced by packEvent in the JS helper:
//   0: type, 1: eventPhase, 2: bubbles, 3: cancelable, 4: isTrusted, 5: kind, 6: modifiers
//   7..10: target node 4-tuple
//   11..19: nine mouse coordinates/button values (starting at clientX), 20: detail (click count)
//   21: key, 22: code, 23: repeat
//   24: deltaX, 25: deltaY, 26: deltaMode
void DomRuntime::OnPageEvent(const CefString& listener_id, CefRefPtr<CefV8Value> packed) {
  CefRefPtr<CefV8Context> context = CefV8Context::GetCurrentContext();
  CefRefPtr<CefFrame> frame = context ? context->GetFrame() : nullptr;
  ContextEntry* entry = FindContext(context);
  if (!frame || !entry || packed->GetArrayLength() < 27) {
    return;
  }

  CefRefPtr<CefProcessMessage> message = CefProcessMessage::Create(dommsg::kEvent);
  CefRefPtr<CefListValue> args = message->GetArgumentList();
  args->SetString(0, listener_id);
  args->SetString(1, packed->GetValue(0)->GetStringValue());
  args->SetInt(2, packed->GetValue(1)->GetIntValue());
  args->SetBool(3, packed->GetValue(2)->GetBoolValue());
  args->SetBool(4, packed->GetValue(3)->GetBoolValue());
  args->SetBool(5, packed->GetValue(4)->GetBoolValue());
  args->SetInt(6, packed->GetValue(5)->GetIntValue());
  args->SetInt(7, packed->GetValue(6)->GetIntValue());

  // Retain a handle for the event target like any other returned node. Repeated
  // events on the same element (such as mousemove) reuse the remembered handle
  // via the WeakMap rather than allocating unbounded handles.
  DomValue target = DomValue::None();
  if (packed->GetValue(7)->IsObject()) {
    target = DomValue::Node(RetainAt(entry, packed, 7));
  }
  args->SetList(8, EncodeDomValue(target));

  for (int i = 0; i < 10; i++) {
    CefRefPtr<CefV8Value> number = packed->GetValue(11 + i);
    args->SetInt(size_t(9 + i), number->IsInt() ? number->GetIntValue()
                                                : int(number->GetDoubleValue()));
  }
  args->SetString(19, packed->GetValue(21)->GetStringValue());
  args->SetString(20, packed->GetValue(22)->GetStringValue());
  args->SetBool(21, packed->GetValue(23)->GetBoolValue());
  CefRefPtr<CefV8Value> delta_x = packed->GetValue(24);
  CefRefPtr<CefV8Value> delta_y = packed->GetValue(25);
  args->SetDouble(22, delta_x->IsInt() ? double(delta_x->GetIntValue())
                                       : delta_x->GetDoubleValue());
  args->SetDouble(23, delta_y->IsInt() ? double(delta_y->GetIntValue())
                                       : delta_y->GetDoubleValue());
  args->SetInt(24, packed->GetValue(26)->GetIntValue());
  // Index 27: JSON payload for CustomEvent detail or TouchEvent touch lists; empty otherwise.
  CefRefPtr<CefV8Value> extra = packed->GetValue(27);
  args->SetString(25, extra && extra->IsString() ? extra->GetStringValue() : CefString());

  frame->SendProcessMessage(PID_BROWSER, message);
}

DomValue DomRuntime::ConvertResult(ContextEntry* entry,
                                   CefRefPtr<CefV8Value> value,
                                   DomKind expected) {
  // Null or undefined from JS maps uniformly to DomValue::None() (represented
  // as an empty Optional on the Java side).
  if (!value || value->IsNull() || value->IsUndefined()) {
    return DomValue::None();
  }
  switch (expected) {
    case DomKind::kNone:
      return DomValue::None();
    case DomKind::kBool:
      return DomValue::Bool(value->IsBool() && value->GetBoolValue());
    case DomKind::kInt:
      return DomValue::Int(value->IsInt() ? value->GetIntValue()
                                          : int32_t(value->GetDoubleValue()));
    case DomKind::kDouble:
      return DomValue::Double(value->IsInt() ? double(value->GetIntValue())
                                             : value->GetDoubleValue());
    case DomKind::kString:
      return DomValue::Str(value->GetStringValue().ToString());
    case DomKind::kNode: {
      // Convention: JS packs a node as [node, nodeType, nodeName, existingHandle].
      if (!value->IsArray() || value->GetArrayLength() < 4) {
        return DomValue::None();
      }
      return DomValue::Node(RetainAt(entry, value, 0));
    }
    case DomKind::kNodeList: {
      std::vector<DomNodeRef> nodes;
      if (!value->IsArray()) {
        return DomValue::NodeList(nodes);
      }
      const int length = value->GetArrayLength();
      nodes.reserve(size_t(length / 4));
      for (int i = 0; i + 3 < length; i += 4) {
        nodes.push_back(RetainAt(entry, value, i));
      }
      return DomValue::NodeList(std::move(nodes));
    }
    case DomKind::kStringList:
    case DomKind::kStringMap: {
      std::vector<std::string> items;
      if (value->IsArray()) {
        const int length = value->GetArrayLength();
        items.reserve(size_t(length));
        for (int i = 0; i < length; i++) {
          items.push_back(value->GetValue(i)->GetStringValue().ToString());
        }
      }
      return expected == DomKind::kStringList ? DomValue::StringList(std::move(items))
                                              : DomValue::StringMap(std::move(items));
    }
    case DomKind::kRect: {
      if (!value->IsArray() || value->GetArrayLength() < 4) {
        return DomValue::None();
      }
      double parts[4] = {0, 0, 0, 0};
      for (int i = 0; i < 4; i++) {
        CefRefPtr<CefV8Value> part = value->GetValue(i);
        parts[i] = part->IsInt() ? double(part->GetIntValue()) : part->GetDoubleValue();
      }
      return DomValue::Rect(parts[0], parts[1], parts[2], parts[3]);
    }
    case DomKind::kXPath: {
      // Convention: JS packs XPath results as [resultType, number, string, bool, nodeQuads...].
      if (!value->IsArray() || value->GetArrayLength() < 4) {
        return DomValue::None();
      }
      DomValue result;
      result.kind = DomKind::kXPath;
      result.int_value = value->GetValue(0)->GetIntValue();
      CefRefPtr<CefV8Value> number = value->GetValue(1);
      result.double_value = number->IsInt() ? double(number->GetIntValue())
                                            : number->GetDoubleValue();
      result.string_value = value->GetValue(2)->GetStringValue().ToString();
      result.bool_value = value->GetValue(3)->GetBoolValue();
      const int length = value->GetArrayLength();
      for (int i = 4; i + 3 < length; i += 4) {
        result.nodes.push_back(RetainAt(entry, value, i));
      }
      return result;
    }
  }
  return DomValue::None();
}

bool DomRuntime::RetainJavaScriptNode(CefRefPtr<CefV8Context> context,
                                      CefRefPtr<CefV8Value> value, DomNodeRef* node) {
  ContextEntry* entry = FindContext(context);
  if (!entry || !value || !value->IsObject()) return false;
  auto wrap = entry->helpers->GetValue("tryWrapNode");
  if (!wrap || !wrap->IsFunction()) return false;
  auto packed = wrap->ExecuteFunctionWithContext(context, entry->helpers, {value});
  if (!packed || !packed->IsArray() || packed->GetArrayLength() != 4) return false;
  *node = RetainAt(entry, packed, 0);
  return node->handle != 0;
}

CefRefPtr<CefV8Value> DomRuntime::RestoreJavaScriptNode(
    CefRefPtr<CefV8Context> context, const DomNodeRef& node) {
  ContextEntry* entry = FindContext(context);
  auto it = handles_.find(node.handle);
  if (!entry || entry->context_id != node.context_id || it == handles_.end() ||
      it->second.context_id != node.context_id) return CefV8Value::CreateUndefined();
  return it->second.value;
}

DomNodeRef DomRuntime::RetainAt(ContextEntry* entry, CefRefPtr<CefV8Value> packed, int offset) {
  DomNodeRef ref;
  CefRefPtr<CefV8Value> node = packed->GetValue(offset);
  if (!node || !node->IsObject()) {
    return ref;
  }
  ref.node_type = packed->GetValue(offset + 1)->GetIntValue();
  ref.node_name = packed->GetValue(offset + 2)->GetStringValue().ToString();
  ref.context_id = entry->context_id;

  // Reuse an existing active handle if one was already assigned so Java preserves
  // Node object identity and repeated traversals do not duplicate handles. If the
  // remembered handle was already closed/released, allocate a fresh handle.
  const int64_t remembered = ParseId(packed->GetValue(offset + 3)->GetStringValue());
  if (remembered != 0 && handles_.find(remembered) != handles_.end()) {
    ref.handle = remembered;
    return ref;
  }

  ref.handle = id_salt_ | (next_handle_++);
  handles_[ref.handle] = NodeEntry{node, entry->context_id};

  CefRefPtr<CefV8Value> remember = entry->helpers->GetValue("remember");
  if (remember && remember->IsFunction()) {
    CefV8ValueList args;
    args.push_back(node);
    args.push_back(CefV8Value::CreateString(std::to_string(ref.handle)));
    remember->ExecuteFunctionWithContext(entry->context, entry->helpers, args);
  }
  return ref;
}

CefRefPtr<CefV8Value> DomRuntime::Restore(const DomValue& value, bool* handle_missing) {
  switch (value.kind) {
    case DomKind::kBool:
      return CefV8Value::CreateBool(value.bool_value);
    case DomKind::kInt:
      return CefV8Value::CreateInt(value.int_value);
    case DomKind::kDouble:
      return CefV8Value::CreateDouble(value.double_value);
    case DomKind::kString:
      return CefV8Value::CreateString(value.string_value);
    case DomKind::kNode: {
      if (value.node.handle == 0) {
        return CefV8Value::CreateNull();
      }
      auto it = handles_.find(value.node.handle);
      if (it == handles_.end()) {
        *handle_missing = true;
        return CefV8Value::CreateNull();
      }
      return it->second.value;
    }
    default:
      return CefV8Value::CreateNull();
  }
}

void DomRuntime::Reply(CefRefPtr<CefFrame> frame,
                       const std::string& call_id,
                       const DomValue& value) {
  CefRefPtr<CefProcessMessage> reply = CefProcessMessage::Create(dommsg::kCallResult);
  CefRefPtr<CefListValue> args = reply->GetArgumentList();
  args->SetString(0, call_id);
  args->SetBool(1, true);
  args->SetList(2, EncodeDomValue(value));
  frame->SendProcessMessage(PID_BROWSER, reply);
}

void DomRuntime::ReplyError(CefRefPtr<CefFrame> frame,
                            const std::string& call_id,
                            const std::string& message) {
  CefRefPtr<CefProcessMessage> reply = CefProcessMessage::Create(dommsg::kCallResult);
  CefRefPtr<CefListValue> args = reply->GetArgumentList();
  args->SetString(0, call_id);
  args->SetBool(1, false);
  args->SetString(2, message);
  frame->SendProcessMessage(PID_BROWSER, reply);
}

}  // namespace vlx
