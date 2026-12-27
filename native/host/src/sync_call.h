// Internal scheme used for synchronous JavaScript-to-Java calls.
//
// Calls on Java proxy objects in the page must return values synchronously.
// Because the renderer main thread cannot block waiting for CEF process messages,
// calls go over a synchronous XHR: the page (kSyncCallSource in render_app.cc)
// POSTs to vlxsync://call/, and the browser process (SyncCallResourceHandler in
// js_service.cc) forwards the call to Java and writes the reply as the HTTP body.
//
// Registration options must match between browser and renderer processes:
// CSP_BYPASSING ensures page connect-src policies do not block this internal call;
// SECURE avoids mixed-content blocks on HTTPS pages; CORS_ENABLED allows any origin.

#ifndef VLXHOST_SYNC_CALL_H_
#define VLXHOST_SYNC_CALL_H_

#include "include/cef_scheme.h"

namespace vlx {

constexpr char kSyncCallScheme[] = "vlxsync";
constexpr char kSyncCallUrlPrefix[] = "vlxsync://";

inline void RegisterSyncCallScheme(CefRawPtr<CefSchemeRegistrar> registrar) {
  registrar->AddCustomScheme(kSyncCallScheme,
                             CEF_SCHEME_OPTION_STANDARD | CEF_SCHEME_OPTION_SECURE |
                                 CEF_SCHEME_OPTION_CORS_ENABLED |
                                 CEF_SCHEME_OPTION_CSP_BYPASSING |
                                 CEF_SCHEME_OPTION_FETCH_ENABLED);
}

}  // namespace vlx

#endif  // VLXHOST_SYNC_CALL_H_
