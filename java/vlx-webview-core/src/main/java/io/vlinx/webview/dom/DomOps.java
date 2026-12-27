package io.vlinx.webview.dom;

/**
 * Operation opcodes for DOM calls. The matching host table lives in
 * {@code native/host/src/dom_ops.h}, and the renderer-side handlers live in
 * {@code native/host/src/dom_runtime.cc}; <b>all three must be updated in lockstep</b>.
 *
 * <p>Opcodes are grouped into ranges with gaps reserved for future additions without renumbering.
 * Opcode count does not match public Java method count 1-to-1: node type and name travel inline
 * with every node reference without needing dedicated opcodes, while a single {@code ATTRIBUTES}
 * opcode backs multiple Java methods.
 */
final class DomOps {

    /** Fetches the main frame's document; target handle is ignored. */
    static final int DOCUMENT = 1;

    // Node
    static final int NODE_VALUE = 10;
    static final int SET_NODE_VALUE = 11;
    static final int PARENT = 12;
    static final int CHILDREN = 13;
    static final int NEXT_SIBLING = 14;
    static final int PREVIOUS_SIBLING = 15;
    static final int TEXT_CONTENT = 16;
    static final int SET_TEXT_CONTENT = 17;
    static final int NODE_DOCUMENT = 18;
    static final int DOCUMENT_FRAME = 49;
    static final int COMPARE_POSITION = 19;
    static final int XPATH = 20;

    // Element attributes
    static final int ATTRIBUTE_VALUE = 30;
    static final int PUT_ATTRIBUTE = 31;
    static final int REMOVE_ATTRIBUTE = 32;
    static final int HAS_ATTRIBUTE = 33;
    static final int ATTRIBUTES = 34;
    static final int ATTRIBUTE_NODES = 35;
    static final int OWNER_ELEMENT = 36;

    // Document
    static final int DOCUMENT_ELEMENT = 40;
    static final int BASE_URI = 41;
    static final int FOCUSED_ELEMENT = 42;

    // Element queries
    static final int FIND_ELEMENTS_BY_ID = 100;
    static final int FIND_ELEMENTS_BY_NAME = 101;
    static final int FIND_ELEMENTS_BY_TAG_NAME = 102;
    static final int FIND_ELEMENTS_BY_CLASS_NAME = 103;
    static final int FIND_ELEMENTS_BY_CSS = 104;
    static final int FIND_ELEMENT_BY_ID = 105;
    static final int FIND_ELEMENT_BY_NAME = 106;
    static final int FIND_ELEMENT_BY_TAG_NAME = 107;
    static final int FIND_ELEMENT_BY_CLASS_NAME = 108;
    static final int FIND_ELEMENT_BY_CSS = 109;
    static final int EVALUATE = 110;

    // Element content
    static final int INNER_HTML = 120;
    static final int SET_INNER_HTML = 121;
    static final int OUTER_HTML = 122;
    static final int SET_OUTER_HTML = 123;
    static final int INNER_TEXT = 124;
    static final int SET_INNER_TEXT = 125;

    // Tree mutation
    static final int CREATE_ELEMENT = 150;
    static final int CREATE_TEXT_NODE = 151;
    static final int APPEND_CHILD = 160;
    static final int INSERT_CHILD = 161;
    static final int REMOVE_CHILD = 162;
    static final int REPLACE_CHILD = 163;

    // Element actions
    static final int CLICK = 170;
    static final int FOCUS = 171;
    static final int BLUR = 172;
    static final int SCROLL_INTO_VIEW = 173;
    static final int BOUNDING_CLIENT_RECT = 180;
    // Hit testing: node at point, enclosing link element, and resolved link/image URLs
    static final int ELEMENT_FROM_POINT = 181;
    static final int URL_ELEMENT_FROM_POINT = 182;
    static final int POINT_URLS = 183;

    // Form elements
    static final int FORM_ACTION = 200;
    static final int FORM_NAME = 201;
    static final int FORM_METHOD = 202;
    static final int FORM_SUBMIT = 203;
    static final int FORM_RESET = 204;
    static final int FORM_CONTROLS = 205;
    static final int CONTROL_ENABLED = 210;
    static final int CONTROL_VALUE = 211;
    static final int SET_CONTROL_VALUE = 212;
    static final int CONTROL_FORM = 213;
    static final int INPUT_TYPE = 220;
    static final int INPUT_CHECKED = 221;
    static final int SET_INPUT_CHECKED = 222;
    static final int INPUT_FILE_NAMES = 223;
    static final int SELECT_OPTIONS = 230;
    static final int SELECT_MULTIPLE = 231;
    static final int SET_SELECT_MULTIPLE = 232;
    static final int OPTION_SELECTED = 240;
    static final int SET_OPTION_SELECTED = 241;
    static final int IMAGE_CONTENTS = 250;
    static final int FRAME_CONTENT_DOCUMENT = 260;

    // DOM events
    static final int ADD_EVENT_LISTENER = 300;
    static final int REMOVE_EVENT_LISTENER = 301;
    static final int DISPATCH_EVENT = 302;

    private DomOps() {
    }
}
