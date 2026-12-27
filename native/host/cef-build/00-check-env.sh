#!/usr/bin/env zsh
# Shared seven-target Python build entry point; supports --target, --lock, and --build-root.
set -e
exec python3 "${0:a:h}/build.py" check "$@"
