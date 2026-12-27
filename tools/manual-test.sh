#!/usr/bin/env zsh
# Manual test wizard: compiles the Java modules and opens the wizard window
# to guide you step by step through the four manual test items.
#
#   tools/manual-test.sh            Launch the wizard
#   tools/manual-test.sh --smoke    Smoke check: verify the wizard runs and exit automatically
#
# Test reports are saved under ~/Temp/vlx-webview-manual-test/.
set -e

ROOT="${0:a:h:h}"
if [[ "$(uname)" == Darwin ]]; then
  DEFAULT_HOST="$ROOT/native/host/build/Release/vlxhost.app/Contents/MacOS/vlxhost"
else
  DEFAULT_HOST="$ROOT/native/host/build/Release/vlxhost"
fi
HOST="${VLXWEBVIEW_HOST:-$DEFAULT_HOST}"
JAVA="java"
if [[ -n "${JAVA_HOME:-}" ]]; then
  JAVA="$JAVA_HOME/bin/java"
  if [[ ! -x "$JAVA" ]]; then
    print "Executable java not found in JAVA_HOME: $JAVA"
    exit 2
  fi
fi

if [[ ! -x "$HOST" ]]; then
  print "Host executable not found: $HOST"
  print "Build the native host first:"
  print "  cd $ROOT/native/host/build && ninja vlxhost (or 'make vlxhost' if ninja is unavailable)"
  exit 2
fi

cd "$ROOT/java"
print "Compiling Java modules..."
nice -n 19 mvn -q -o -T 1 -pl vlx-webview-core,vlx-webview-swing -am compile

# The wizard closes only the instances it creates and does not terminate other host processes.
CP="vlx-webview-core/target/classes:vlx-webview-swing/target/classes"
exec nice -n 19 "$JAVA" -Dvlxwebview.host="$HOST" -cp "$CP" io.vlinx.webview.demo.ManualTestGuide "$@"
