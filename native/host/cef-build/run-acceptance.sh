#!/usr/bin/env zsh
# Run the nine acceptance suites, reporting PASS or FAIL for each and exiting 0 if all pass.
#
# Use this after replacing CEF binaries to verify acceptance:
#   ./run-acceptance.sh                              # Run all nine suites
#   ./run-acceptance.sh JsAcceptance DomAcceptance   # Run only selected suites
#
# This script invokes the existing acceptance suites under java/ without modifying them.
source "${0:a:h}/lib/common.sh"

REPO="$(cd "$HOST_DIR/../.." && pwd)"
JAVA_DIR="$REPO/java"
HOST_BIN="$HOST_DIR/build/Release/vlxhost.app/Contents/MacOS/vlxhost"
CORE="$JAVA_DIR/vlx-webview-core/target/classes"
SWING="$JAVA_DIR/vlx-webview-swing/target/classes"

[[ -x "$HOST_BIN" ]] || die "Host executable not found: $HOST_BIN (run: cd $HOST_DIR/build && ninja vlxhost)"
[[ -d "$CORE" && -d "$SWING" ]] || die "Java classes not compiled; run: cd $JAVA_DIR && mvn -o compile"

# Nine acceptance suites: five core-only suites and four Swing suites.
typeset -A SUITE_CP
SUITE_CP=(
  ExtrasAcceptance "$CORE"
  NetAcceptance    "$CORE"
  DomAcceptance    "$CORE"
  JsAcceptance     "$CORE"
  PageAcceptance   "$CORE:$SWING"
  KeyAcceptance    "$CORE:$SWING"
  ImeAcceptance    "$CORE:$SWING"
  ResizeAcceptance "$CORE:$SWING"
  EngineAcceptance "$CORE"
)
ORDER=(ExtrasAcceptance NetAcceptance DomAcceptance JsAcceptance
       PageAcceptance KeyAcceptance ImeAcceptance ResizeAcceptance
       EngineAcceptance)

suites=("${@:-}")
[[ -z "${suites[1]}" ]] && suites=("${ORDER[@]}")

OUT="$LOG_DIR/acceptance-$(date '+%Y%m%d_%H%M')"
mkdir -p "$OUT"
say "Acceptance log directory: $OUT"
"$CEFBUILD_DIR/04-install.sh" --which | sed 's/^/  /'
print

failed=()
for suite in "${suites[@]}"; do
  cp="${SUITE_CP[$suite]}"
  [[ -n "$cp" ]] || die "Unknown acceptance suite: $suite"
  printf '%-18s ' "$suite"
  start=$SECONDS
  if java -cp "$cp" -Dvlxwebview.host="$HOST_BIN" \
       "io.vlinx.webview.demo.$suite" > "$OUT/$suite.log" 2>&1; then
    print "PASS ($((SECONDS - start))s)"
  else
    print "FAIL ($((SECONDS - start))s), log: $OUT/$suite.log"
    failed+=("$suite")
  fi
done

print
if (( ${#failed[@]} == 0 )); then
  say "All ${#suites[@]} suites passed"
else
  say "Failed suites: ${failed[*]}"
  exit 1
fi
