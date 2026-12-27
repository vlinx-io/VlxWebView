// Queries the default macOS application name for a URL scheme (used in external
// protocol confirmation prompts), plus macOS spell-checker and window helpers.

#import <Cocoa/Cocoa.h>

#include "platform.h"

namespace vlx {

std::string ExternalAppName(const std::string& url) {
  @autoreleasepool {
    NSURL* target = [NSURL URLWithString:[NSString stringWithUTF8String:url.c_str()]];
    if (!target) {
      return std::string();
    }
    NSURL* app = [[NSWorkspace sharedWorkspace] URLForApplicationToOpenURL:target];
    if (!app) {
      return std::string();
    }
    NSString* name = [[NSFileManager defaultManager] displayNameAtPath:[app path]];
    if ([[name pathExtension] isEqualToString:@"app"]) {
      name = [name stringByDeletingPathExtension];
    }
    return name ? std::string([name UTF8String]) : std::string();
  }
}

std::vector<std::string> SpellingGuesses(const std::string& word, size_t max) {
  std::vector<std::string> out;
  @autoreleasepool {
    NSString* text = [NSString stringWithUTF8String:word.c_str()];
    if (!text || [text length] == 0) {
      return out;
    }
    NSArray<NSString*>* guesses = [[NSSpellChecker sharedSpellChecker] guessesForWordRange:NSMakeRange(0, [text length])
                                                                                  inString:text
                                                                                  language:nil
                                                                    inSpellDocumentWithTag:0];
    for (NSString* guess in guesses) {
      if (out.size() >= max) break;
      out.push_back(std::string([guess UTF8String]));
    }
  }
  return out;
}

std::vector<void*> TopLevelWindows() {
  std::vector<void*> out;
  @autoreleasepool {
    for (NSWindow* window in [NSApp windows]) {
      out.push_back((__bridge void*)window);
    }
  }
  return out;
}

int MoveNewWindows(const std::vector<void*>& before, int x, int y, int w, int h) {
  int moved = 0;
  @autoreleasepool {
    // Cocoa screen coordinates put the origin at the bottom-left of the primary display with Y pointing up.
    const CGFloat main_height = NSMaxY([[[NSScreen screens] firstObject] frame]);
    const NSRect frame = NSMakeRect(x, main_height - y - h, w, h);
    for (NSWindow* window in [NSApp windows]) {
      if (![window isVisible] || [window parentWindow]) continue;
      bool known = false;
      for (void* old : before) {
        if (old == (__bridge void*)window) known = true;
      }
      if (known) continue;
      [window setFrame:frame display:YES];
      moved++;
    }
  }
  return moved;
}

}  // namespace vlx
