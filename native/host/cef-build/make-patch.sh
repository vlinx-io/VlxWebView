#!/usr/bin/env zsh
# Export current working-tree modifications into a unified diff patch file.
#
#   ./make-patch.sh chromium 0002-spellcheck-toggle components/spellcheck/...
#   ./make-patch.sh cef      0001-some-change       libcef/browser/...
#
# Argument 1: scope (chromium or cef)
# Argument 2: patch filename (without .patch)
# Remaining arguments: file paths relative to the scope root (omit to include all modified files).
#
# Because 01-sync.sh records a baseline commit immediately after CEF's upstream patches are applied,
# any remaining working-tree diff corresponds exclusively to VlxWebView changes.
#
# After exporting, run ./02-patch.sh --relock to update sha256 entries in cef-lock.json.
source "${0:a:h}/lib/common.sh"

scope="${1:?First argument must be scope: chromium or cef}"
name="${2:?Second argument must be patch filename without .patch}"
shift 2

case "$scope" in
  chromium) root="$CHROMIUM_SRC" ;;
  cef)      root="$CEF_SRC" ;;
  *) die "Scope must be chromium or cef, got: $scope" ;;
esac

out="$CEFBUILD_DIR/patches/$scope/$name.patch"
mkdir -p "$(dirname "$out")"

# Newly created files are untracked by default, and plain `git diff` ignores untracked files.
# Mark them intent-to-add with `git add -N` so `git diff` emits them as new-file diffs without staging content.
if (( $# > 0 )); then
  git -C "$root" add -N -- "$@" 2>/dev/null || true
  git -C "$root" diff -- "$@" > "$out"
else
  git -C "$root" add -N -A 2>/dev/null || true
  git -C "$root" diff > "$out"
fi

[[ -s "$out" ]] || { rm -f "$out"; die "No modifications found; resulting patch is empty"; }

say "Exported $scope/$name.patch ($(grep -c '^+' "$out") insertions, $(grep -c '^-' "$out") deletions)"
say "Next step: ./02-patch.sh --relock"
