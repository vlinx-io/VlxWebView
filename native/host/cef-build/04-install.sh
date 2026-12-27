#!/usr/bin/env zsh
# Legacy shell entry point: validates distributions before installing or switching to official builds, preserving existing backups and other platforms.
set -e
CEFBUILD_DIR="${0:a:h}"
case "${1:-}" in
  --which)
    shift
    exec python3 "$CEFBUILD_DIR/build.py" inspect "$@" ;;
  --official)
    shift
    exec python3 "$CEFBUILD_DIR/../fetch_cef.py" --replace "$@" ;;
  *)
    exec python3 "$CEFBUILD_DIR/build.py" install "$@" ;;
esac
