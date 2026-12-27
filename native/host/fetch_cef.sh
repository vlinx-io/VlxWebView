#!/usr/bin/env zsh
# Entry-point wrapper delegating to the cross-platform Python fetcher pinned by cef-lock.json.
set -e
exec python3 "${0:a:h}/fetch_cef.py" "$@"
