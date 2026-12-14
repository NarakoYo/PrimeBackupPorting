# PrimeBackup Porting - Builds an isolated Linux or macOS CPython runtime for target-host builds.
# Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
# SPDX-License-Identifier: LGPL-3.0-only

#!/usr/bin/env bash
set -euo pipefail

OUTPUT="${1:-}"
PYTHON_VERSION="${PYTHON_VERSION:-3.13.11}"
RELEASE_TAG="${RELEASE_TAG:-20251209}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"

case "$(uname -s):$(uname -m)" in
  Linux:x86_64)
    ASSET_ARCH="x86_64-unknown-linux-gnu"
    PLATFORM="linux-x64"
    ;;
  Linux:aarch64|Linux:arm64)
    ASSET_ARCH="aarch64-unknown-linux-gnu"
    PLATFORM="linux-arm64"
    ;;
  Darwin:arm64|Darwin:aarch64)
    ASSET_ARCH="aarch64-apple-darwin"
    PLATFORM="macos-arm64"
    ;;
  Darwin:x86_64)
    ASSET_ARCH="x86_64-apple-darwin"
    PLATFORM="macos-x64"
    ;;
  *)
    echo "Unsupported host: $(uname -s) $(uname -m)" >&2
    exit 1
    ;;
esac

if [[ -z "$OUTPUT" ]]; then
  OUTPUT="$ROOT/build/runtime/primebackup-venv.zip"
fi

ASSET="cpython-$PYTHON_VERSION+$RELEASE_TAG-$ASSET_ARCH-install_only.tar.gz"
URL="https://github.com/astral-sh/python-build-standalone/releases/download/$RELEASE_TAG/$ASSET"
WORK="$ROOT/runtime/stage/embedded-venv-$PLATFORM"
BASE="$WORK/python"
ARCHIVE="$ROOT/runtime/cache/$ASSET"

mkdir -p "$ROOT/runtime/cache" "$WORK" "$(dirname "$OUTPUT")"
if [[ ! -f "$ARCHIVE" ]]; then
  curl -fL "$URL" -o "$ARCHIVE"
fi
if [[ ! -x "$BASE/bin/python3" ]]; then
  tar -xzf "$ARCHIVE" -C "$WORK"
fi

PYTHON="$BASE/bin/python3"
if [[ ! -x "$PYTHON" ]]; then
  echo "Extracted Python executable was not found at $PYTHON" >&2
  exit 1
fi

"$PYTHON" -m pip install --disable-pip-version-check --no-compile --upgrade \
  --target "$BASE/lib/python3.13/site-packages" \
  -r "$ROOT/runtime/requirements.lock"
"$PYTHON" -m pip install --disable-pip-version-check --no-compile --upgrade --no-deps \
  --target "$BASE/lib/python3.13/site-packages" \
  "$ROOT/vendor/MCDReforged"

find "$WORK" -type f \( -name '*.pyc' -o -name '*.pyo' -o -name 'direct_url.json' \) -delete
find "$WORK" -type d -name '__pycache__' -prune -exec rm -rf {} +

"$PYTHON" - "$WORK" "$OUTPUT" "$PYTHON_VERSION" "$PLATFORM" <<'PY'
import hashlib
import json
import pathlib
import shutil
import sys
import zipfile

work = pathlib.Path(sys.argv[1])
output = pathlib.Path(sys.argv[2])
python_version = sys.argv[3]
platform = sys.argv[4]

manifest = {
    "schemaVersion": 2,
    "backend": "BUNDLED_CPYTHON",
    "runtimeType": "isolated-python",
    "layout": "standalone",
    "python": python_version,
    "platform": platform,
    "entrypoint": "python/bin/python3",
    "portableProfile": False,
}
(work / "primebackup-runtime.json").write_text(
    json.dumps(manifest, indent=2) + "\n",
    encoding="utf-8",
)

temporary = output.with_suffix(output.suffix + ".tmp")
with zipfile.ZipFile(temporary, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
    for path in sorted(work.rglob("*")):
        if not path.is_file():
            continue
        relative = path.relative_to(work).as_posix()
        info = zipfile.ZipInfo(relative, date_time=(2026, 1, 1, 0, 0, 0))
        info.create_system = 3
        info.external_attr = (path.stat().st_mode & 0xFFFF) << 16
        info.compress_type = zipfile.ZIP_DEFLATED
        with path.open("rb") as source, archive.open(info, "w") as destination:
            shutil.copyfileobj(source, destination)

temporary.replace(output)
digest = hashlib.sha256(output.read_bytes()).hexdigest()
output.with_suffix(output.suffix + ".sha256").write_text(
    f"{digest}  {output.name}\n",
    encoding="ascii",
)
print(f"Created {output}")
PY
