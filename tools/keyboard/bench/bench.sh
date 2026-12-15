#!/bin/bash
# bench.sh <commands>: builds the bench and runs it from app/ (it reads app/src/main/assets/keyboard).
# Example: tools/keyboard/bench/bench.sh retro live data/chat.txt 0.3 7
# File arguments under data/ are found from here. BOPTS passes JVM flags, e.g. BOPTS="-Ddecoder=1 -Dshow=20".
here="$(cd "$(dirname "$0")" && pwd)"
(cd "$here" && gradle -q installDist) || exit 1
args=(); for a in "$@"; do if [ -f "$here/$a" ]; then args+=("$here/$a"); else args+=("$a"); fi; done
cd "$here/../../../app" && JAVA_OPTS="-Xmx2g $BOPTS" "$here/build/install/bench/bin/bench" "${args[@]}"
