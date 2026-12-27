// Host-side encoding/decoding for the control-plane protocol. Defined in
// docs/control-protocol.md; the Java side lives under
// java/src/main/java/io/vlinx/webview/protocol/. Any protocol change must update all three.

#ifndef VLXHOST_PROTOCOL_H_
#define VLXHOST_PROTOCOL_H_

#include <cstdint>
#include <string>
#include <vector>

namespace vlx {

// Fixed 10-byte header: uint16 type + uint32 request_id + uint32 body length, big-endian.
constexpr size_t kHeaderSize = 10;

// Maximum message body length. Anything larger indicates a peer protocol error and disconnects.
//
// Set to 16 MB for custom scheme responses, where the entire body is sent in one message
// (non-streaming) and a large image or bundled script can easily exceed 1 MB. All other
// control-plane messages are on the order of a few hundred bytes; this cap is a safety valve,
// not steady-state overhead.
constexpr uint32_t kMaxBodySize = 16 * 1024 * 1024;

namespace msg {
// Requests sent by Java; every request expects a response.
constexpr uint16_t kNavigate = 0x0001;
constexpr uint16_t kMouse = 0x0002;
constexpr uint16_t kKey = 0x0003;
constexpr uint16_t kShutdown = 0x0004;
constexpr uint16_t kResize = 0x0005;
constexpr uint16_t kExecuteJs = 0x0006;
constexpr uint16_t kReleaseJsHandle = 0x0007;
constexpr uint16_t kJsCallResult = 0x0008;
constexpr uint16_t kDevTools = 0x0009;
constexpr uint16_t kFocus = 0x000A;
constexpr uint16_t kImeSetComposition = 0x000B;
constexpr uint16_t kImeCommitText = 0x000C;
constexpr uint16_t kImeFinishComposing = 0x000D;
constexpr uint16_t kImeCancelComposition = 0x000E;
constexpr uint16_t kGoBack = 0x000F;
constexpr uint16_t kGoForward = 0x0010;
constexpr uint16_t kReload = 0x0011;
constexpr uint16_t kStopLoad = 0x0012;
constexpr uint16_t kSchemeResponse = 0x0013;
constexpr uint16_t kFileDialogResult = 0x0014;
constexpr uint16_t kSetPopupPolicy = 0x0015;
constexpr uint16_t kDragEnter = 0x0016;
constexpr uint16_t kDragOver = 0x0017;
constexpr uint16_t kDragLeave = 0x0018;
constexpr uint16_t kDragDrop = 0x0019;
constexpr uint16_t kDomCall = 0x001A;
constexpr uint16_t kDomRelease = 0x001B;
constexpr uint16_t kNetConfig = 0x001C;
constexpr uint16_t kNetDecision = 0x001D;
constexpr uint16_t kCookieList = 0x001E;
constexpr uint16_t kCookieSet = 0x001F;
constexpr uint16_t kCookieDelete = 0x0020;
constexpr uint16_t kCookieFlush = 0x0021;
constexpr uint16_t kNetProxy = 0x0022;
constexpr uint16_t kNetAuthResult = 0x0023;
// Cookie access filtering: toggle (u8 read, u8 write) and per-item reply (i64 id, u8 allow).
constexpr uint16_t kNetCookieFilterConfig = 0x0076;
constexpr uint16_t kNetCookieAccessResult = 0x0077;
// Streaming body for UrlRequestJob: data chunk (streamId int64, bytes) and end marker (streamId int64, ok uint8).
constexpr uint16_t kUrlJobData = 0x0078;
constexpr uint16_t kUrlJobEnd = 0x0079;
// Engine channel (--vlx-engine-socket) requests; see engine_host.h.
// Create a browser: i32 arg count + that many string arguments (same format as single-browser CLI flags).
constexpr uint16_t kEngineNewBrowser = 0x007A;
// Close all browsers and exit the process.
constexpr uint16_t kEngineShutdown = 0x007B;
// Create a profile: str directory (empty string for incognito). Replies OK with body i32 profile_id;
// 0 is the default profile and needs no creation.
constexpr uint16_t kEngineNewProfile = 0x007C;
// Release a profile: i32 profile_id. Java deletes the directory afterward.
constexpr uint16_t kEngineDeleteProfile = 0x007D;
// Open a service channel for a profile: i32 profile_id + str socket_path. The host creates a
// browser-less client bound to that profile's request context, starts listening, and replies OK;
// messages use the same format as a browser control channel, accepting only page-independent ops.
constexpr uint16_t kEngineProfileService = 0x007E;
// Reply to kPopupRequest: i64 request_id + u8 create (1 = create, 0 = suppress). Handled directly
// on the reader thread because the UI thread is blocked inside OnBeforePopup waiting for it.
constexpr uint16_t kPopupDecision = 0x007F;
// StartNavigationCallback toggle: u8 installed. When set, the host sends kStartNavigationRequest
// before each navigation starts and waits for a decision.
constexpr uint16_t kStartNavigationConfig = 0x0080;
// Reply to kStartNavigationRequest: i64 request_id + u8 start (1) or ignore (0). Handled on reader thread.
constexpr uint16_t kStartNavigationDecision = 0x0081;
// InjectCssCallback toggle: u8 installed. When set, the host sends kInjectCssRequest when each frame
// starts loading to ask whether to inject CSS.
constexpr uint16_t kInjectCssConfig = 0x0082;
// Reply to kInjectCssRequest: i64 request_id + str stylesheet (empty string means no injection). Handled on reader thread.
constexpr uint16_t kInjectCssDecision = 0x0083;
// Drag-and-drop toggle: u8 allow. When disabled, page-initiated drags are cancelled immediately (StartDragging returns false).
constexpr uint16_t kDragConfig = 0x0084;
constexpr uint16_t kNetCertResult = 0x0024;
constexpr uint16_t kNetClientCertResult = 0x0025;
constexpr uint16_t kNetRewriteResult = 0x0026;
constexpr uint16_t kZoomGet = 0x0027;
constexpr uint16_t kZoomSet = 0x0028;
constexpr uint16_t kZoomCommand = 0x0029;
constexpr uint16_t kZoomConfig = 0x002A;
constexpr uint16_t kFind = 0x002B;
constexpr uint16_t kFindStop = 0x002C;
constexpr uint16_t kFullscreenExit = 0x002D;
constexpr uint16_t kCacheClear = 0x002E;
constexpr uint16_t kPermissionConfig = 0x002F;
constexpr uint16_t kPermissionResult = 0x0030;
constexpr uint16_t kDownloadConfig = 0x0031;
constexpr uint16_t kDownloadDecision = 0x0032;
constexpr uint16_t kDownloadControl = 0x0033;
constexpr uint16_t kPrintPdf = 0x0034;
constexpr uint16_t kPdfViewer = 0x0035;
constexpr uint16_t kAudioConfig = 0x0036;
constexpr uint16_t kMenuConfig = 0x0037;
constexpr uint16_t kMenuResult = 0x0038;
// Three patched-engine services; each carries a sub-operation code, see docs/control-protocol.md.
constexpr uint16_t kSpellCheck = 0x0039;
constexpr uint16_t kAutofill = 0x003A;
constexpr uint16_t kExtensions = 0x003B;
constexpr uint16_t kAutofillSuggestionPick = 0x003C;
constexpr uint16_t kCaptureConfig = 0x003D;
constexpr uint16_t kCaptureSources = 0x003E;
constexpr uint16_t kCaptureDecision = 0x003F;
constexpr uint16_t kCaptureStop = 0x0040;
constexpr uint16_t kCapturePermission = 0x0041;
constexpr uint16_t kJsDialogConfig = 0x0042;
constexpr uint16_t kJsDialogResult = 0x0043;
constexpr uint16_t kFrameOp = 0x0044;
constexpr uint16_t kBrowserOp = 0x0045;
constexpr uint16_t kTouch = 0x0046;
constexpr uint16_t kJsObjectOp = 0x0047;
constexpr uint16_t kDevToolsCall = 0x0048;
constexpr uint16_t kInjectConfig = 0x0049;
constexpr uint16_t kNavigateRequest = 0x004A;
constexpr uint16_t kCastOp = 0x004B;
// Windowed mode (--vlx-windowed): reparent browser window into a Java component's native window
// (body: i64 parent handle -- HWND or X11 window ID; followed on macOS by a surface service name),
// or move it back to the parking window.
constexpr uint16_t kWindowAttach = 0x004C;
constexpr uint16_t kWindowDetach = 0x004D;
constexpr uint16_t kNavigateAndWait = 0x0070;
constexpr uint16_t kCancelNavigationWait = 0x0071;
constexpr uint16_t kNavigateRequestAndWait = 0x0072;
constexpr uint16_t kExecuteFrameJs = 0x0073;
constexpr uint16_t kFileDialogConfig = 0x0074;
constexpr uint16_t kMenuConfigV2 = 0x0075;

// Responses sent back to Java, echoing the original request_id.
constexpr uint16_t kOk = 0x0101;
constexpr uint16_t kError = 0x0102;
constexpr uint16_t kResized = 0x0103;
constexpr uint16_t kJsResult = 0x0104;
constexpr uint16_t kDevToolsInfo = 0x0105;
constexpr uint16_t kDomResult = 0x0106;
constexpr uint16_t kCookieListResult = 0x0107;
constexpr uint16_t kCookieCount = 0x0108;
constexpr uint16_t kZoomLevel = 0x0109;
constexpr uint16_t kAudioInfo = 0x010A;
// Generic result shapes shared by spell check, autofill, and extensions.
constexpr uint16_t kBoolResult = 0x010B;
constexpr uint16_t kStringsResult = 0x010C;
constexpr uint16_t kRecordsResult = 0x010D;
constexpr uint16_t kCaptureSourceList = 0x010E;
constexpr uint16_t kCapturePermissionInfo = 0x010F;
constexpr uint16_t kBitmapResult = 0x0110;

// One-way events pushed to Java; request_id is always 0.
constexpr uint16_t kBrowserCreated = 0x0201;
constexpr uint16_t kLoadStart = 0x0202;
constexpr uint16_t kLoadEnd = 0x0203;
constexpr uint16_t kHostExiting = 0x0204;
constexpr uint16_t kJsCall = 0x0205;
constexpr uint16_t kImeCompositionRange = 0x0206;
constexpr uint16_t kPopupShow = 0x0207;
constexpr uint16_t kPopupSize = 0x0208;
constexpr uint16_t kCursorChange = 0x0209;
constexpr uint16_t kTitleChange = 0x020A;
constexpr uint16_t kAddressChange = 0x020B;
constexpr uint16_t kLoadingState = 0x020C;
constexpr uint16_t kLoadError = 0x020D;
constexpr uint16_t kContextMenu = 0x020E;
constexpr uint16_t kOpenUrl = 0x020F;
constexpr uint16_t kSchemeRequest = 0x0210;
constexpr uint16_t kFileDialog = 0x0211;
constexpr uint16_t kDomInvalidated = 0x0212;
constexpr uint16_t kDomEvent = 0x0213;
constexpr uint16_t kNetRequestStarted = 0x0214;
constexpr uint16_t kNetResponseStarted = 0x0215;
constexpr uint16_t kNetRequestRedirected = 0x0216;
constexpr uint16_t kNetRequestCompleted = 0x0217;
constexpr uint16_t kNetResponseBytes = 0x0218;
constexpr uint16_t kNetIntercept = 0x0219;
constexpr uint16_t kNetAuth = 0x021A;
constexpr uint16_t kNetCertError = 0x021B;
constexpr uint16_t kNetClientCert = 0x021C;
constexpr uint16_t kNetRewrite = 0x021D;
constexpr uint16_t kZoomChanged = 0x021E;
constexpr uint16_t kFindResult = 0x021F;
constexpr uint16_t kFullscreenChanged = 0x0220;
constexpr uint16_t kPermissionRequest = 0x0221;
constexpr uint16_t kDownloadStarted = 0x0222;
constexpr uint16_t kDownloadUpdated = 0x0223;
constexpr uint16_t kAudioState = 0x0224;
constexpr uint16_t kContextMenuModel = 0x0225;
constexpr uint16_t kAutofillSuggestions = 0x0226;
constexpr uint16_t kAutofillSuggestionsHidden = 0x0227;
constexpr uint16_t kCaptureRequest = 0x0228;
constexpr uint16_t kCaptureStarted = 0x0229;
constexpr uint16_t kCaptureStopped = 0x022A;
constexpr uint16_t kJsDialog = 0x022B;
constexpr uint16_t kConsoleMessage = 0x022C;
constexpr uint16_t kStatusMessage = 0x022D;
constexpr uint16_t kLoadProgress = 0x022E;
constexpr uint16_t kRenderProcess = 0x022F;
constexpr uint16_t kFrameChanged = 0x0230;
constexpr uint16_t kFocusChanged = 0x0231;
constexpr uint16_t kFaviconChanged = 0x0232;
constexpr uint16_t kJsPromise = 0x0233;
constexpr uint16_t kJsContextReleased = 0x0260;
constexpr uint16_t kFileDialogClosed = 0x0261;
constexpr uint16_t kContextMenuClosed = 0x0262;
// In engine mode, when a page requests a popup (under real-popup policy):
// i64 request_id, str url, str target_frame_name. Java replies via kPopupDecision.
constexpr uint16_t kPopupRequest = 0x0263;
// Popup created: i64 request_id, str instance_id, str shm_path, str control_socket_path,
// i32 width, i32 height, i32 x, i32 y (requested position, 0 if unspecified).
// Java connects to its control channel to obtain a new Browser instance.
constexpr uint16_t kPopupCreated = 0x0264;
// Query Java before navigation starts: i64 request_id, str url, u8 is_main_frame, u8 is_redirect.
// Java replies via kStartNavigationDecision.
constexpr uint16_t kStartNavigationRequest = 0x0265;
// Frame starting load; ask Java for CSS to inject: i64 request_id, str frame_id, u8 is_main_frame, str url, str frame_name.
constexpr uint16_t kInjectCssRequest = 0x0266;
constexpr uint16_t kCallbackInvalidated = 0x0250;
constexpr uint16_t kMediaAccess = 0x0234;
constexpr uint16_t kContentsBounds = 0x0235;
constexpr uint16_t kFrameDocumentLoaded = 0x0236;
constexpr uint16_t kNavigationStarted = 0x0237;
constexpr uint16_t kNavigationFinished = 0x0238;
constexpr uint16_t kNavigationStopped = 0x0239;
constexpr uint16_t kExternalApp = 0x023A;
constexpr uint16_t kCastSinks = 0x023B;
constexpr uint16_t kCastRoutes = 0x023C;
constexpr uint16_t kCastRouteState = 0x023D;
// Whether to allow sending/saving a cookie: i64 id, u8 is_save, str url, str name, str value, str domain, str path, u8 secure, u8 httponly.
constexpr uint16_t kNetCookieAccess = 0x023E;
}  // namespace msg

// Convert logical pixels (DIP) to physical pixels. scale_permille is the scale factor
// in permille (1000 = 1x, 2000 = 2x Retina). Java's FrameBuffer uses the exact same formula
// (including rounding); both sides must compute byte-identical shared memory sizes or mapping fails.
// Returns 0 for non-positive inputs or int32 overflow; writers reject the invalid size.
int PhysicalPixels(int logical, int scale_permille);

struct Message {
  uint16_t type = 0;
  uint32_t request_id = 0;
  std::vector<uint8_t> body;
};

// Sequential reader for message bodies. Reading past the end sets ok() to false and
// returns zeros thereafter, so callers only need to check ok() once at the end.
class BodyReader {
 public:
  explicit BodyReader(const std::vector<uint8_t>& body) : body_(body) {}

  uint8_t U8();
  uint16_t U16();
  int32_t I32();
  int64_t I64();
  double F64();
  std::string Str();
  // Length-prefixed binary payload; same wire encoding as Str() without UTF-8 semantics.
  std::vector<uint8_t> Bytes();

  bool ok() const { return ok_; }
  // Whether all bytes in the message body have been consumed. Used to detect optional trailing
  // fields added in newer protocol versions.
  bool AtEnd() const { return pos_ >= body_.size(); }

 private:
  bool Require(size_t count);

  const std::vector<uint8_t>& body_;
  size_t pos_ = 0;
  bool ok_ = true;
};

// Sequential writer for message bodies.
class BodyWriter {
 public:
  BodyWriter& U8(uint8_t value);
  BodyWriter& U16(uint16_t value);
  BodyWriter& I32(int32_t value);
  BodyWriter& I64(int64_t value);
  BodyWriter& F64(double value);
  BodyWriter& Str(const std::string& value);
  BodyWriter& Bytes(const std::vector<uint8_t>& value);

  std::vector<uint8_t> Take() { return std::move(buffer_); }

 private:
  std::vector<uint8_t> buffer_;
};

// Serialize a message into a header + body byte stream.
std::vector<uint8_t> EncodeMessage(const Message& message);

}  // namespace vlx

#endif  // VLXHOST_PROTOCOL_H_
