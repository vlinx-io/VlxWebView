#include "protocol.h"

#include <cstdint>
#include <iostream>
#include <limits>

// Boundary acceptance test for host protocol dimension scaling; does not create frame mappings or initialize CEF.
int main() {
  int passed = 0;
  auto check = [&passed](const char* name, bool result) {
    std::cout << (result ? "PASS " : "FAIL ") << name << '\n';
    if (result) ++passed;
    return result;
  };
  bool success = true;
  success &= check("normal-half-up-rounding", vlx::PhysicalPixels(641, 1500) == 962);
  success &= check("integer-overflow-rejected",
                   vlx::PhysicalPixels(std::numeric_limits<int32_t>::max(), 8000) == 0);
  success &= check("largest-expressible-dimension",
                   vlx::PhysicalPixels(std::numeric_limits<int32_t>::max(), 1000) ==
                       std::numeric_limits<int32_t>::max());
  success &= check("invalid-dimensions-rejected",
                   vlx::PhysicalPixels(0, 1000) == 0 &&
                       vlx::PhysicalPixels(-1, 1000) == 0 &&
                       vlx::PhysicalPixels(1, 0) == 0);
  std::cout << "RESULT " << passed << " PASS / " << 4 - passed << " FAIL\n";
  return success ? 0 : 1;
}
