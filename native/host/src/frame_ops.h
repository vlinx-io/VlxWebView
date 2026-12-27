// Frame operations: retrieve HTML source, retrieve plain text, read basic frame info,
// load a URL in a specific frame, and view page source.
//
// These wrap existing CefFrame methods as one-message-per-call adapters. Retrieving HTML
// source and plain text are asynchronous in CEF (via CefStringVisitor), so those operations
// reply once the renderer delivers the content rather than immediately.

#ifndef VLXHOST_FRAME_OPS_H_
#define VLXHOST_FRAME_OPS_H_

#include <cstdint>
#include <string>

#include "include/cef_browser.h"

#include "control_channel.h"
#include "protocol.h"

namespace vlx {

// Sub-operation codes matching FrameOps on the Java side.
enum class FrameOp {
  // Retrieve the frame's HTML source; replies with STRINGS_RESULT (1 item).
  kSource = 0,
  // Retrieve the frame's rendered plain text; replies with STRINGS_RESULT (1 item).
  kText = 1,
  // Frame name, URL, and main-frame flag; replies with RECORDS_RESULT (1 item).
  kInfo = 2,
  // Navigate this frame to a URL; replies with OK.
  kLoadUrl = 3,
  // Save source to a temporary file and open it in the system default text editor; replies with OK.
  kViewSource = 4,
  // Parent frame; replies with RECORDS_RESULT: 1 item (id, name, url, main), or 0 items for the main frame.
  kParent = 5,
  // Direct child frames; replies with RECORDS_RESULT, 1 item per child with the same keys as above.
  kChildren = 6,
  // Execute a script in this frame without returning a result; replies with OK.
  kExecuteScript = 7,
  // Run a built-in CefFrame edit command: argument is copy / cut / paste / delete / selectAll / undo / redo; replies with OK.
  kEditCommand = 8,
  // Renderer process identity; asynchronously returns the real PID in the host PID namespace.
  kRenderProcess = 9,
};

// Executes a frame operation on the UI thread. An empty frame_id targets the main frame.
// Replies with ERROR if the target frame cannot be found.
// Encodes basic frame metadata into a single record with four keys: id, name, url, main.
void WriteFrameRecord(BodyWriter& writer, CefRefPtr<CefFrame> frame);

void RunFrameOp(ControlChannel* channel,
                CefRefPtr<CefBrowser> browser,
                FrameOp op,
                const std::string& frame_id,
                const std::string& argument,
                uint32_t request_id);

}  // namespace vlx

#endif  // VLXHOST_FRAME_OPS_H_
