#!/usr/bin/env bash
# Builds signed release APKs for VERSION and collects them in dist/.
# Called by semantic-release (prepare step); also usable by hand:
#   WAVE_POOL_KEYSTORE_FILE=... WAVE_POOL_KEYSTORE_PASSWORD=... WAVE_POOL_KEY_ALIAS=... \
#   WAVE_POOL_KEY_PASSWORD=... ./scripts/build-release.sh 1.4.0
# In CI those four come from the file named by WAVE_POOL_SIGNING_ENV (see release.yml), which keeps
# them out of semantic-release's environment and so out of its secret masking of release notes.
set -euo pipefail
cd "$(dirname "$0")/.."

if [[ -n "${WAVE_POOL_SIGNING_ENV:-}" ]]; then
  # shellcheck source=/dev/null
  source "$WAVE_POOL_SIGNING_ENV"
fi

version="${1:?usage: build-release.sh <version>}"
if [[ -z "${WAVE_POOL_KEYSTORE_FILE:-}" || ! -f "${WAVE_POOL_KEYSTORE_FILE}" ]]; then
  echo "Release signing key missing (WAVE_POOL_KEYSTORE_FILE). Refusing to publish unsigned APKs." >&2
  exit 1
fi

echo "version=$version" > app/version.properties
./gradlew --no-daemon -q :app:assembleRelease -PappVersion="$version"

rm -rf dist && mkdir -p dist
for apk in app/build/outputs/apk/release/app-*-release.apk; do
  abi=$(basename "$apk" | sed -E 's/^app-(.*)-release\.apk$/\1/')
  cp "$apk" "dist/wave-pool-$version-$abi.apk"
done
(cd dist && sha256sum ./*.apk | sed 's# \./# #' > SHA256SUMS.txt)
ls -l dist
