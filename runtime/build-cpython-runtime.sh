#!/usr/bin/env bash
set -euo pipefail

PYTHON_VERSION="${PYTHON_VERSION:-3.13.11}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
STAGE="$ROOT/runtime/stage/cpython-$PYTHON_VERSION-linux-x64"
DIST="$ROOT/dist/runtime"
ASSET="cpython-$PYTHON_VERSION+20251209-x86_64-unknown-linux-gnu-install_only.tar.gz"
URL="https://github.com/astral-sh/python-build-standalone/releases/download/20251209/$ASSET"

mkdir -p "$ROOT/runtime/cache" "$STAGE" "$DIST"
if [[ ! -f "$ROOT/runtime/cache/$ASSET" ]]; then
  curl -fL "$URL" -o "$ROOT/runtime/cache/$ASSET"
fi
if [[ ! -x "$STAGE/python/bin/python3" ]]; then
  tar -xzf "$ROOT/runtime/cache/$ASSET" --strip-components=1 -C "$STAGE"
fi

"$STAGE/python/bin/python3" -m pip install --disable-pip-version-check --no-compile --upgrade \
  --target "$STAGE/python/lib/python3.13/site-packages" \
  -r "$ROOT/runtime/requirements.lock"
"$STAGE/python/bin/python3" -m pip install --disable-pip-version-check --no-compile --upgrade --no-deps \
  --target "$STAGE/python/lib/python3.13/site-packages" \
  "$ROOT/vendor/MCDReforged"

find "$STAGE" -type f \( -name '*.pyc' -o -name '*.pyo' -o -name 'direct_url.json' \) -delete
find "$STAGE" -type d -name '__pycache__' -prune -exec rm -rf {} +

cat > "$STAGE/primebackup-runtime.json" <<JSON
{
  "schemaVersion": 1,
  "backend": "BUNDLED_CPYTHON",
  "python": "$PYTHON_VERSION",
  "platform": "linux-x64",
  "entrypoint": "python/bin/python3",
  "portableProfile": false
}
JSON

OUTPUT="$DIST/primebackup-runtime-cpython-$PYTHON_VERSION-linux-x64.tar.gz"
tar -czf "$OUTPUT" -C "$STAGE" .
sha256sum "$OUTPUT" > "$OUTPUT.sha256"
echo "Created $OUTPUT"

