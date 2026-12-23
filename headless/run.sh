#!/bin/sh
set -eu
rsync -a --delete --exclude .gradle --exclude build --exclude logs --exclude run /src/ /work/
cd /work
status=0
xvfb-run -a -s "-screen 0 1280x720x24" gradle runClientGameTest --no-daemon --console=plain "$@" || status=$?
mkdir -p /src/build/headless
rm -rf /src/build/headless/*
cp -r build/run/clientGameTest/screenshots /src/build/headless/ 2>/dev/null || true
cp build/run/clientGameTest/logs/latest.log /src/build/headless/ 2>/dev/null || true
exit $status
