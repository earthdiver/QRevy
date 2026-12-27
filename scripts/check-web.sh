#!/usr/bin/env sh
# Validate the browser app from repository sources; Playwright owns its server.
# --build-only stops before the browser tests, which CI runs in one job per Playwright project.
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
# Hold the checkout lock from dependency installation through result publication,
# so a concurrent build or validation stops before changing shared files.
if ! python3 "$ROOT/scripts/browser-validation-lock.py" --held; then
  exec python3 "$ROOT/scripts/browser-validation-lock.py" sh "$ROOT/scripts/check-web.sh" "$@"
fi
cd "$ROOT/webApp"
npm ci --ignore-scripts --no-audit --no-fund
../gradlew -p . test generateJavaScript --console=plain
npm run build
npm test
[ "${1-}" != --build-only ] || exit 0
node scripts/check-browser.mjs "$@"
