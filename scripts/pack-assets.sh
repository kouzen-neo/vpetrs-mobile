#!/usr/bin/env bash
# Pack a VPet 0000_core folder into the archive the Android app downloads.
# Usage: scripts/pack-assets.sh [0000_core folder] [output folder]
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
source "$ROOT/scripts/assets.env"
CORE_DIR="${1:-${VPET_CORE_DIR:-${XDG_DATA_HOME:-$HOME/.local/share}/vpet-rs/content/0000_core}}"
OUT_DIR="${2:-$ROOT/dist}"

if [[ ! -f "$CORE_DIR/info.lps" || ! -d "$CORE_DIR/pet/vup" ]]; then
    echo "error: $CORE_DIR is not a VPet 0000_core folder (see scripts/fetch-assets.sh)" >&2
    exit 1
fi

mkdir -p "$OUT_DIR"
python3 -I - "$CORE_DIR" "$OUT_DIR" "$ASSETS_VERSION" "$ROOT/scripts/ASSET-LICENCE.txt" <<'PY'
import hashlib
import json
import os
import sys
import zipfile

core_dir, out_dir, version, licence = sys.argv[1:]
out_zip = os.path.join(out_dir, "0000_core.zip")

# `file` and `photo` hold desktop-only mod payloads and are not used on Android.
SKIP_TOP_LEVEL = {"file", "photo"}
with zipfile.ZipFile(out_zip, "w") as zf:
    zf.write(licence, "ASSET-LICENCE.txt")
    for root, dirs, files in os.walk(core_dir, followlinks=True):
        dirs.sort()
        rel_root = os.path.relpath(root, core_dir)
        if rel_root.split(os.sep)[0] in SKIP_TOP_LEVEL:
            continue
        for name in sorted(files):
            full_path = os.path.join(root, name)
            # PNG frames are compressed already; storing them packs and unpacks much faster.
            method = zipfile.ZIP_STORED if name.lower().endswith(".png") else zipfile.ZIP_DEFLATED
            zf.write(full_path, os.path.relpath(full_path, core_dir), compress_type=method)

digest = hashlib.sha256()
with open(out_zip, "rb") as f:
    while block := f.read(1 << 20):
        digest.update(block)
manifest = {
    "version": int(version),
    "file": "0000_core.zip",
    "size": os.path.getsize(out_zip),
    "sha256": digest.hexdigest(),
}
with open(os.path.join(out_dir, "manifest.json"), "w") as f:
    json.dump(manifest, f, indent=2)
print(f"{out_zip}: {manifest['size'] / 1e6:.0f} MB, sha256 {manifest['sha256']}")
PY
