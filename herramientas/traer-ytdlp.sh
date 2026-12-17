#!/usr/bin/env bash
# Baja la última versión oficial de yt-dlp, comprueba que esté intacta y la incluye en la app.
set -euo pipefail
BASE=https://github.com/yt-dlp/yt-dlp/releases/latest/download
TMP=$(mktemp -d)
curl -fsSL --retry 3 -o "$TMP/yt-dlp" "$BASE/yt-dlp"
curl -fsSL --retry 3 -o "$TMP/SUMAS" "$BASE/SHA2-256SUMS"
(cd "$TMP" && grep -E ' \*?yt-dlp$' SUMAS | sha256sum -c -)
mkdir -p app/src/main/res/raw
mv "$TMP/yt-dlp" app/src/main/res/raw/ytdlp   # reemplaza al que trae la librería
echo "yt-dlp incluido: $(python3 app/src/main/res/raw/ytdlp --version)"
