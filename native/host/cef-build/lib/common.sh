#!/usr/bin/env zsh
# Shared paths, lock-file helpers, disk space guard, and logging for CEF build scripts.
# Usage: source "${0:a:h}/lib/common.sh"

set -e
set -o pipefail

CEFBUILD_DIR="${0:a:h}"
if [[ "$(basename "$CEFBUILD_DIR")" == "lib" ]]; then
  CEFBUILD_DIR="$(dirname "$CEFBUILD_DIR")"
fi
HOST_DIR="$(cd "$CEFBUILD_DIR/.." && pwd)"
LOCK_FILE="${VLX_CEF_LOCK_FILE:-$CEFBUILD_DIR/cef-lock.json}"
CEF_TARGET="${VLX_CEF_TARGET:-$(python3 -c 'import json,sys;print(json.load(open(sys.argv[1]))["target"])' "$LOCK_FILE")}"

# Keep Chromium sources and build outputs under ~/Temp outside the repository tree.
BUILD_ROOT="${VLX_CEF_BUILD_DIR:-$HOME/Temp/vlxbrowser-cef-build}"
CHROMIUM_GIT="$BUILD_ROOT/chromium_git"
CHROMIUM_SRC="$CHROMIUM_GIT/chromium/src"
CEF_SRC="$CHROMIUM_SRC/cef"
DEPOT_TOOLS="$BUILD_ROOT/depot_tools"
AUTOMATE_DIR="$BUILD_ROOT/automate"
LOG_DIR="$BUILD_ROOT/logs"

mkdir -p "$LOG_DIR"

lock() {  # lock <dot.path>, e.g. lock cef.commit
  python3 - "$LOCK_FILE" "$1" <<'PY'
import json, sys
data = json.load(open(sys.argv[1]))
for key in sys.argv[2].split('.'):
    data = data[key]
print(data)
PY
}

say()  { print -r -- "$(date '+%Y-%m-%d %H:%M:%S') [INFO ] [system] $*"; }
die()  { print -r -- "$(date '+%Y-%m-%d %H:%M:%S') [ERROR] [system] $*" >&2; exit 1; }

free_gb() {  # Free disk space on BUILD_ROOT's volume in integer GiB
  python3 - "$BUILD_ROOT" <<'PYDISK'
import pathlib, shutil, sys
p=pathlib.Path(sys.argv[1])
while not p.exists():
    p=p.parent
print(shutil.disk_usage(p).free // 1024**3)
PYDISK
}

used_gb() {  # used_gb <dir>, disk usage in integer GiB (0 if missing)
  [[ -e "$1" ]] || { print 0; return; }
  du -sg "$1" 2>/dev/null | awk '{print $1}'
}

# Disk guard: abort when free space drops below the floor so builds never exhaust disk capacity.
FLOOR_GB="${VLX_CEF_DISK_FLOOR_GB:-40}"
disk_guard() {  # disk_guard <step-name>
  local free
  free=$(free_gb)
  say "Free disk space: ${free} GiB (floor: ${FLOOR_GB} GiB) -- $1"
  if (( free < FLOOR_GB )); then
    die "Free disk space (${free} GiB) is below the ${FLOOR_GB} GiB floor at step '$1'. Free up disk space before continuing."
  fi
}

use_depot_tools() {
  [[ -d "$DEPOT_TOOLS" ]] || die "depot_tools not found; run 01-sync.sh first"
  export PATH="$DEPOT_TOOLS:$PATH"

  # Chromium uses its bundled Go toolchain (third_party/go_toolchain) to build Dawn code generators.
  # If the user environment exports GOROOT or GOPATH pointing to another Go installation, it overrides
  # the bundled standard library and triggers a Go tool/stdlib version mismatch.
  # Unset both variables during the build so the bundled go binary resolves its own GOROOT.
  unset GOROOT GOPATH
}
