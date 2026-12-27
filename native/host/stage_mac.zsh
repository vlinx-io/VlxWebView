#!/usr/bin/env zsh
# Stages a built macOS host bundle into a redistributable directory layout:
#
#   <output_dir>/vlxhost.app      Host bundle (includes CEF framework and five helper apps)
#   <output_dir>/licenses/CEF-LICENSE.txt
#   <output_dir>/licenses/Chromium-CREDITS.html
#   <output_dir>/engine-version.properties
#
# Usage: native/host/stage_mac.zsh <output_dir> [build_dir, defaults to native/host/build]
# Only accepts hosts built against the patched CEF distribution; stock CEF builds lack required features.
set -euo pipefail

here=${0:A:h}
out=${1:?Usage: stage_mac.zsh <output_dir> [build_dir]}
build=${2:-$here/build}
app=$build/Release/vlxhost.app

[[ -x $app/Contents/MacOS/vlxhost ]] || { print -u2 "Host binary not found: $app (build native/host first)"; exit 2 }
# The build directory must have VLX_REQUIRE_PATCHED_CEF enabled so CMake rejects stock CEF distributions.
grep -qx 'VLX_REQUIRE_PATCHED_CEF:BOOL=ON' $build/CMakeCache.txt \
  || { print -u2 "Build directory does not have VLX_REQUIRE_PATCHED_CEF=ON: $build"; exit 3 }
cef=$(sed -n 's/^cef=//p' $app/Contents/Resources/engine-version.properties)
cef_root=$here/third_party/cef_binary_${cef}_macosarm64
[[ -f $cef_root/VLX_DISTRIBUTION.json ]] || { print -u2 "Patched CEF distribution not found: $cef_root"; exit 3 }

# Bundles without CFBundleVersion cannot be distributed (see VLX_HOST_VERSION in CMakeLists.txt).
for plist in $app/Contents/Info.plist $app/Contents/Frameworks/*Helper*.app/Contents/Info.plist; do
  v=$(/usr/libexec/PlistBuddy -c 'Print :CFBundleVersion' $plist 2>/dev/null || true)
  [[ -n $v ]] || { print -u2 "Bundle is missing CFBundleVersion: $plist"; exit 4 }
done
# All symlinks in the framework must resolve; dangling symlinks fail code-signing verification (see framework fixup in CMakeLists.txt).
broken=($app/**/*(N@-@))
(( ${#broken} == 0 )) || { print -u2 "Dangling symlink found in host bundle: ${broken[1]} (rebuild native/host)"; exit 4 }
helpers=($app/Contents/Frameworks/*Helper*.app(N))
(( ${#helpers} == 5 )) || { print -u2 "Expected 5 helper app bundles, found ${#helpers}"; exit 4 }

[[ -e $out ]] && { print -u2 "Output directory already exists: $out"; exit 5 }
mkdir -p $out/licenses
# ditto preserves framework symlinks and extended attributes; cp -R would dereference symlinks into duplicate files.
ditto $app $out/vlxhost.app
cp $cef_root/LICENSE.txt $out/licenses/CEF-LICENSE.txt
cp $cef_root/CREDITS.html $out/licenses/Chromium-CREDITS.html
cp $app/Contents/Resources/engine-version.properties $out/engine-version.properties

print "Staged host bundle to $out ($(du -sh $out | cut -f1)), version $(/usr/libexec/PlistBuddy -c 'Print :CFBundleShortVersionString' $out/vlxhost.app/Contents/Info.plist)"
