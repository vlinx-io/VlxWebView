package io.vlinx.webview.protocol;

/**
 * Control-plane message type opcodes. Definitions correspond one-to-one with
 * {@code docs/control-protocol.md} and {@code native/host/src/protocol.h} on the host; any change
 * must keep all three locations synchronized.
 *
 * <p>Opcodes are partitioned by direction into three ranges: requests (Java to host), responses
 * (host to Java), and events (one-way notifications from host to Java). Unused messages are not
 * pre-allocated because extending the protocol is simpler than shrinking it.
 */
public final class MessageType {

    // Requests sent from Java to the host; every request receives a matching response.
    public static final int NAVIGATE = 0x0001;
    public static final int MOUSE = 0x0002;
    public static final int KEY = 0x0003;
    public static final int SHUTDOWN = 0x0004;
    public static final int RESIZE = 0x0005;
    public static final int EXECUTE_JS = 0x0006;
    public static final int RELEASE_JS_HANDLE = 0x0007;
    public static final int JS_CALL_RESULT = 0x0008;
    public static final int DEVTOOLS = 0x0009;
    public static final int FOCUS = 0x000A;
    public static final int IME_SET_COMPOSITION = 0x000B;
    public static final int IME_COMMIT_TEXT = 0x000C;
    public static final int IME_FINISH_COMPOSING = 0x000D;
    public static final int IME_CANCEL_COMPOSITION = 0x000E;
    public static final int GO_BACK = 0x000F;
    public static final int GO_FORWARD = 0x0010;
    public static final int RELOAD = 0x0011;
    public static final int STOP_LOAD = 0x0012;
    public static final int SCHEME_RESPONSE = 0x0013;
    public static final int FILE_DIALOG_RESULT = 0x0014;
    public static final int SET_POPUP_POLICY = 0x0015;
    public static final int DRAG_ENTER = 0x0016;
    public static final int DRAG_OVER = 0x0017;
    public static final int DRAG_LEAVE = 0x0018;
    public static final int DRAG_DROP = 0x0019;
    public static final int DOM_CALL = 0x001A;
    public static final int DOM_RELEASE = 0x001B;
    public static final int NET_CONFIG = 0x001C;
    public static final int NET_DECISION = 0x001D;
    public static final int COOKIE_LIST = 0x001E;
    public static final int COOKIE_SET = 0x001F;
    public static final int COOKIE_DELETE = 0x0020;
    public static final int COOKIE_FLUSH = 0x0021;
    public static final int NET_PROXY = 0x0022;
    public static final int NET_AUTH_RESULT = 0x0023;
    /** Cookie access filter configuration: u8 filterRead, u8 filterWrite. */
    public static final int NET_COOKIE_FILTER_CONFIG = 0x0076;
    /** Cookie access decision reply: i64 id, u8 allow. */
    public static final int NET_COOKIE_ACCESS_RESULT = 0x0077;
    /** Response body chunk for UrlRequestJob: i64 streamId, bytes chunk. */
    public static final int URL_JOB_DATA = 0x0078;
    /** Completion marker for UrlRequestJob: i64 streamId, u8 ok. */
    public static final int URL_JOB_END = 0x0079;
    /** Engine channel: create a browser. i32 argCount + string arguments (same CLI flags as standalone mode). */
    public static final int ENGINE_NEW_BROWSER = 0x007A;
    /** Engine channel: close all browsers and terminate the host process. */
    public static final int ENGINE_SHUTDOWN = 0x007B;
    /** Engine channel: create a profile. string directory (empty for incognito); replies with i32 profileId. */
    public static final int ENGINE_NEW_PROFILE = 0x007C;
    /** Engine channel: release a profile. i32 profileId. */
    public static final int ENGINE_DELETE_PROFILE = 0x007D;
    /** Engine channel: open a service channel for a profile. i32 profileId + string socketPath. */
    public static final int ENGINE_PROFILE_SERVICE = 0x007E;
    /** Reply to host POPUP_REQUEST: i64 requestId + u8 create. */
    public static final int POPUP_DECISION = 0x007F;
    /** StartNavigationCallback toggle: u8 enabled. */
    public static final int START_NAVIGATION_CONFIG = 0x0080;
    /** Reply to host START_NAVIGATION_REQUEST: i64 requestId + u8 start (1) or ignore (0). */
    public static final int START_NAVIGATION_DECISION = 0x0081;
    /** InjectCssCallback toggle: u8 enabled. */
    public static final int INJECT_CSS_CONFIG = 0x0082;
    /** Reply to host INJECT_CSS_REQUEST: i64 requestId + string css (empty string skips injection). */
    public static final int INJECT_CSS_DECISION = 0x0083;
    /** Drag-and-drop toggle: u8 allowed (when disabled, page-initiated drags are cancelled immediately). */
    public static final int DRAG_CONFIG = 0x0084;
    /** Event: frame started loading and requests CSS to inject. i64 requestId, string frameId, u8 isMain, string url, string frameName. */
    public static final int INJECT_CSS_REQUEST = 0x0266;
    /** Event: pre-navigation check. i64 requestId, string url, u8 isMain, u8 isRedirect. */
    public static final int START_NAVIGATION_REQUEST = 0x0265;
    /** Event: page inside engine requested a popup. i64 requestId, string targetUrl, string targetFrameName. */
    public static final int POPUP_REQUEST = 0x0263;
    /** Event: popup browser created. i64 requestId, string instanceId, string shmName, string socketPath, i32 width, i32 height, i32 x, i32 y. */
    public static final int POPUP_CREATED = 0x0264;
    public static final int NET_CERT_RESULT = 0x0024;
    public static final int NET_CLIENT_CERT_RESULT = 0x0025;
    public static final int NET_REWRITE_RESULT = 0x0026;
    public static final int ZOOM_GET = 0x0027;
    public static final int ZOOM_SET = 0x0028;
    public static final int ZOOM_COMMAND = 0x0029;
    public static final int ZOOM_CONFIG = 0x002A;
    public static final int FIND = 0x002B;
    public static final int FIND_STOP = 0x002C;
    public static final int FULLSCREEN_EXIT = 0x002D;
    public static final int CACHE_CLEAR = 0x002E;
    public static final int PERMISSION_CONFIG = 0x002F;
    public static final int PERMISSION_RESULT = 0x0030;
    public static final int DOWNLOAD_CONFIG = 0x0031;
    public static final int DOWNLOAD_DECISION = 0x0032;
    public static final int DOWNLOAD_CONTROL = 0x0033;
    public static final int PRINT_PDF = 0x0034;
    public static final int PDF_VIEWER = 0x0035;
    public static final int AUDIO_CONFIG = 0x0036;
    public static final int MENU_CONFIG = 0x0037;
    public static final int MENU_RESULT = 0x0038;
    public static final int SPELL_CHECK = 0x0039;
    public static final int AUTOFILL = 0x003A;
    public static final int EXTENSIONS = 0x003B;
    public static final int AUTOFILL_SUGGESTION_PICK = 0x003C;
    public static final int CAPTURE_CONFIG = 0x003D;
    public static final int CAPTURE_SOURCES = 0x003E;
    public static final int CAPTURE_DECISION = 0x003F;
    public static final int CAPTURE_STOP = 0x0040;
    public static final int CAPTURE_PERMISSION = 0x0041;
    public static final int JS_DIALOG_CONFIG = 0x0042;
    public static final int JS_DIALOG_RESULT = 0x0043;
    public static final int FRAME_OP = 0x0044;
    public static final int BROWSER_OP = 0x0045;
    public static final int TOUCH = 0x0046;
    public static final int JS_OBJECT_OP = 0x0047;
    public static final int DEVTOOLS_CALL = 0x0048;
    public static final int INJECT_CONFIG = 0x0049;
    public static final int NAVIGATE_REQUEST = 0x004A;
    /** Windowed mode: reparent the browser window into the UI toolkit's native parent window (body: i64 parentHandle). */
    public static final int WINDOW_ATTACH = 0x004C;
    /** Windowed mode: move the browser window back to the host's hidden parking window. */
    public static final int WINDOW_DETACH = 0x004D;
    public static final int CAST_OP = 0x004B;
    public static final int NAVIGATE_AND_WAIT = 0x0070;
    public static final int CANCEL_NAVIGATION_WAIT = 0x0071;
    public static final int NAVIGATE_REQUEST_AND_WAIT = 0x0072;
    public static final int EXECUTE_FRAME_JS = 0x0073;
    public static final int FILE_DIALOG_CONFIG = 0x0074;
    public static final int MENU_CONFIG_V2 = 0x0075;

    // Responses sent from the host to Java, echoing the original request ID.
    public static final int OK = 0x0101;
    public static final int ERROR = 0x0102;
    public static final int RESIZED = 0x0103;
    public static final int JS_RESULT = 0x0104;
    public static final int DEVTOOLS_INFO = 0x0105;
    public static final int DOM_RESULT = 0x0106;
    public static final int COOKIE_LIST_RESULT = 0x0107;
    public static final int COOKIE_COUNT = 0x0108;
    public static final int ZOOM_LEVEL = 0x0109;
    public static final int AUDIO_INFO = 0x010A;
    public static final int BOOL_RESULT = 0x010B;
    public static final int STRINGS_RESULT = 0x010C;
    public static final int RECORDS_RESULT = 0x010D;
    public static final int CAPTURE_SOURCE_LIST = 0x010E;
    public static final int CAPTURE_PERMISSION_INFO = 0x010F;
    public static final int BITMAP_RESULT = 0x0110;

    // Events pushed one-way from the host to Java; request ID is always 0.
    public static final int BROWSER_CREATED = 0x0201;
    public static final int LOAD_START = 0x0202;
    public static final int LOAD_END = 0x0203;
    public static final int HOST_EXITING = 0x0204;
    public static final int JS_CALL = 0x0205;
    public static final int IME_COMPOSITION_RANGE = 0x0206;
    public static final int POPUP_SHOW = 0x0207;
    public static final int POPUP_SIZE = 0x0208;
    public static final int CURSOR_CHANGE = 0x0209;
    public static final int TITLE_CHANGE = 0x020A;
    public static final int ADDRESS_CHANGE = 0x020B;
    public static final int LOADING_STATE = 0x020C;
    public static final int LOAD_ERROR = 0x020D;
    public static final int CONTEXT_MENU = 0x020E;
    public static final int OPEN_URL = 0x020F;
    public static final int SCHEME_REQUEST = 0x0210;
    public static final int FILE_DIALOG = 0x0211;
    public static final int DOM_INVALIDATED = 0x0212;
    public static final int DOM_EVENT = 0x0213;
    public static final int NET_REQUEST_STARTED = 0x0214;
    public static final int NET_RESPONSE_STARTED = 0x0215;
    public static final int NET_REQUEST_REDIRECTED = 0x0216;
    public static final int NET_REQUEST_COMPLETED = 0x0217;
    public static final int NET_RESPONSE_BYTES = 0x0218;
    public static final int NET_INTERCEPT = 0x0219;
    public static final int NET_AUTH = 0x021A;
    /** Cookie send/save access check event. */
    public static final int NET_COOKIE_ACCESS = 0x023E;
    public static final int NET_CERT_ERROR = 0x021B;
    public static final int NET_CLIENT_CERT = 0x021C;
    public static final int NET_REWRITE = 0x021D;
    public static final int ZOOM_CHANGED = 0x021E;
    public static final int FIND_RESULT = 0x021F;
    public static final int FULLSCREEN_CHANGED = 0x0220;
    public static final int PERMISSION_REQUEST = 0x0221;
    public static final int DOWNLOAD_STARTED = 0x0222;
    public static final int DOWNLOAD_UPDATED = 0x0223;
    public static final int AUDIO_STATE = 0x0224;
    public static final int CONTEXT_MENU_MODEL = 0x0225;
    public static final int AUTOFILL_SUGGESTIONS = 0x0226;
    public static final int AUTOFILL_SUGGESTIONS_HIDDEN = 0x0227;
    public static final int CAPTURE_REQUEST = 0x0228;
    public static final int CAPTURE_STARTED = 0x0229;
    public static final int CAPTURE_STOPPED = 0x022A;
    public static final int JS_DIALOG = 0x022B;
    public static final int CONSOLE_MESSAGE = 0x022C;
    public static final int STATUS_MESSAGE = 0x022D;
    public static final int LOAD_PROGRESS = 0x022E;
    public static final int RENDER_PROCESS = 0x022F;
    public static final int FRAME_CHANGED = 0x0230;
    public static final int FOCUS_CHANGED = 0x0231;
    public static final int FAVICON_CHANGED = 0x0232;
    public static final int JS_PROMISE = 0x0233;
    public static final int JS_CONTEXT_RELEASED = 0x0260;
    public static final int FILE_DIALOG_CLOSED = 0x0261;
    public static final int CONTEXT_MENU_CLOSED = 0x0262;
    public static final int CALLBACK_INVALIDATED = 0x0250;
    public static final int MEDIA_ACCESS = 0x0234;
    public static final int CONTENTS_BOUNDS = 0x0235;
    public static final int FRAME_DOCUMENT_LOADED = 0x0236;
    public static final int NAVIGATION_STARTED = 0x0237;
    public static final int NAVIGATION_FINISHED = 0x0238;
    public static final int NAVIGATION_STOPPED = 0x0239;
    public static final int EXTERNAL_APP = 0x023A;
    public static final int CAST_SINKS = 0x023B;
    public static final int CAST_ROUTES = 0x023C;
    public static final int CAST_ROUTE_STATE = 0x023D;

    /** Returns true if {@code type} falls in the response range and should be matched to a waiting request by ID. */
    public static boolean isResponse(int type) {
        return type >= OK && type <= BITMAP_RESULT;
    }

    /** Returns true if {@code type} is a registered host event; reserved opcode gaps are not treated as known events. */
    public static boolean isEvent(int type) {
        return (type >= BROWSER_CREATED && type <= CAST_ROUTE_STATE)
                || type == NET_COOKIE_ACCESS
                || type == JS_CONTEXT_RELEASED || type == FILE_DIALOG_CLOSED || type == CONTEXT_MENU_CLOSED || type == CALLBACK_INVALIDATED
                || type == POPUP_REQUEST || type == POPUP_CREATED || type == START_NAVIGATION_REQUEST || type == INJECT_CSS_REQUEST;
    }

    private MessageType() {
    }
}
