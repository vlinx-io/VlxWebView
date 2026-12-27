// Merging Chromium feature switches (--enable-features / --disable-features).
//
// When the same switch appears multiple times on the command line, only the last
// value is kept, so separate AppendSwitchWithValue("disable-features", ...) calls
// would overwrite one another. Read any existing comma-separated list, append the
// new entry, and write the combined value back.

#ifndef VLXHOST_FEATURE_SWITCHES_H_
#define VLXHOST_FEATURE_SWITCHES_H_

#include <string>

#include "include/cef_command_line.h"

namespace vlx {

inline void AddFeatureToSwitch(CefRefPtr<CefCommandLine> command_line,
                               const std::string& switch_name,
                               const std::string& features) {
  std::string value = command_line->GetSwitchValue(switch_name).ToString();
  if (!value.empty() && !features.empty()) value += ',';
  value += features;
  command_line->AppendSwitchWithValue(switch_name, value);
}

}  // namespace vlx

#endif  // VLXHOST_FEATURE_SWITCHES_H_
