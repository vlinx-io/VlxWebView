#!/usr/bin/env zsh
# Step 2: Apply VlxWebView patches to the synced Chromium/CEF source tree in order.
#
# Patches are grouped into two scopes under patches/:
#   patches/chromium/  applied to chromium/src      -- modifies upstream Chromium
#   patches/cef/       applied to chromium/src/cef  -- modifies the CEF layer
# Applied in the order listed in cef-lock.json's patches array (numeric prefixes keep ordering explicit).
#
# Every patch is recorded in cef-lock.json with its scope, filename, and sha256 digest.
# Whenever a patch file changes, refresh the lock entries via: ./02-patch.sh --relock
#
# Re-running is idempotent: already-applied patches are detected and skipped automatically.
source "${0:a:h}/lib/common.sh"

PATCH_DIR="$CEFBUILD_DIR/patches"
RELOCK=0
[[ "${1:-}" == "--relock" ]] && RELOCK=1
# --relock: rewrite the patches array in cef-lock.json from the actual files under patches/, then exit.
if (( RELOCK )); then
  python3 - "$LOCK_FILE" "$PATCH_DIR" <<'PY'
import hashlib, json, os, sys
lock_file, patch_dir = sys.argv[1], sys.argv[2]
entries = []
for scope in ('chromium', 'cef'):
    d = os.path.join(patch_dir, scope)
    if not os.path.isdir(d):
        continue
    for name in sorted(os.listdir(d)):
        if not name.endswith('.patch'):
            continue
        with open(os.path.join(d, name), 'rb') as fp:
            digest = hashlib.sha256(fp.read()).hexdigest()
        entries.append({'scope': scope, 'file': name, 'sha256': digest})
data = json.load(open(lock_file))
data['patches'] = entries
with open(lock_file, 'w') as fp:
    json.dump(data, fp, indent=2, ensure_ascii=False)
    fp.write('\n')
print('Locked %d patches:' % len(entries))
for e in entries:
    print('  %-8s %s' % (e['scope'], e['file']))
PY
  exit 0
fi

# Verify source revisions, all patch digests, and regenerate C API bindings when applying patches.
exec python3 "$CEFBUILD_DIR/build.py" patch --lock "$LOCK_FILE" --target "$CEF_TARGET" --build-root "$BUILD_ROOT" "$@"
