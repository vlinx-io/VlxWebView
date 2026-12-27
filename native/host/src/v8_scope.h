// RAII helper for entering and exiting a V8 context.
//
// Operations such as CefV8Value::Create*, property access, and function calls
// require the current thread to have entered a V8 context; otherwise CEF
// silently returns null pointers without reporting an error.

#ifndef VLXHOST_V8_SCOPE_H_
#define VLXHOST_V8_SCOPE_H_

#include "include/cef_v8.h"

namespace vlx {

class ScopedContext {
 public:
  explicit ScopedContext(CefRefPtr<CefV8Context> context) : context_(context) {
    entered_ = context_ && context_->Enter();
  }
  ~ScopedContext() {
    if (entered_) {
      context_->Exit();
    }
  }

  ScopedContext(const ScopedContext&) = delete;
  ScopedContext& operator=(const ScopedContext&) = delete;

  bool ok() const { return entered_; }

 private:
  CefRefPtr<CefV8Context> context_;
  bool entered_ = false;
};

}  // namespace vlx

#endif  // VLXHOST_V8_SCOPE_H_
