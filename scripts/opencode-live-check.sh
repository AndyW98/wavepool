#!/usr/bin/env bash
# Drives a real OpenCode server through Wave Pool's OpenCode adapter (OpenCodeLiveTest), with a scripted local
# model so no API key or network model is needed. Installs OpenCode from npm into a temporary folder.
#   scripts/opencode-live-check.sh            # OpenCode 1.19.6
#   OPENCODE_VERSION=1.19.7 scripts/opencode-live-check.sh
set -euo pipefail
cd "$(dirname "$0")/.."
VERSION="${OPENCODE_VERSION:-1.19.6}"
WORK="$(mktemp -d)"
PIDS=()
# OpenCode's npm launcher starts the real binary as a child: stop everything started from $WORK.
cleanup() { for pid in "${PIDS[@]}"; do kill "$pid" 2>/dev/null || true; done; pkill -f "$WORK/" 2>/dev/null || true; rm -rf "$WORK"; }
trap cleanup EXIT

npm install --prefix "$WORK/npm" --silent "opencode-ai@$VERSION" >/dev/null
MODEL_PORT=5599
SERVER_PORT=4599
PASSWORD="live-$RANDOM$RANDOM"
WORKSPACE="$WORK/workspace"
SANDBOXES="$WORKSPACE/sandboxes"
mkdir -p "$SANDBOXES"
echo '{"name":"write","args":{"path":"notes/todo.md","content":"- try OpenCode\n"}}' > "$WORK/call.json"

MOCK_CALL="$WORK/call.json" python3 -I scripts/opencode-live/mock_model.py "$MODEL_PORT" "$WORK" &
PIDS+=($!)

# The host set-up from the user guide: the workspace folder is a git repository whose opencode.json holds Wave Pool's
# recommended permissions (sandbox folders below it inherit them), plus here the scripted model.
git -C "$SANDBOXES" init -q
python3 -I - "$SANDBOXES/opencode.json" "$MODEL_PORT" <<'PY'
import json, re, sys
src = open("app/src/main/java/app/stillwater/ai/harness/opencode/OpenCodePermissions.kt").read()
block = re.search(r'RECOMMENDED_JSON = """(.*?)"""', src, re.S).group(1)
config = json.loads(block)
config.update({
    "provider": {"mock": {"npm": "@ai-sdk/openai-compatible", "name": "Mock",
                          "options": {"baseURL": f"http://127.0.0.1:{sys.argv[2]}/v1", "apiKey": "x"},
                          "models": {"m": {"name": "M"}}}},
    "model": "mock/m", "small_model": "mock/m",
})
json.dump(config, open(sys.argv[1], "w"), indent=2)
PY

cd "$WORKSPACE"
OPENCODE_SERVER_PASSWORD="$PASSWORD" "$WORK/npm/node_modules/.bin/opencode" serve --port "$SERVER_PORT" > "$WORK/serve.log" 2>&1 &
PIDS+=($!)
cd - >/dev/null
for _ in $(seq 60); do curl -sf -u "opencode:$PASSWORD" "http://127.0.0.1:$SERVER_PORT/global/health" >/dev/null && break; sleep 1; done
curl -sf -u "opencode:$PASSWORD" "http://127.0.0.1:$SERVER_PORT/global/health" >/dev/null || { cat "$WORK/serve.log"; exit 1; }

./gradlew :app:testDebugUnitTest --tests '*OpenCodeLiveTest' --tests '*OpenCodePtyLiveTest' --tests '*OpenCodeGitLiveTest' --console=plain \
    -Pwavepool.opencode.url="http://127.0.0.1:$SERVER_PORT" \
    -Pwavepool.opencode.password="$PASSWORD" \
    -Pwavepool.opencode.workspace="$SANDBOXES"
echo "OpenCode $VERSION: live check passed"
