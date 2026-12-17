import { loadPyodide } from "./runtime/pyodide.mjs";

// The sandbox folder is copied into /workspace before the run, and what changed is sent back after it.
// Limits mirror SandboxLimits in the app, which checks everything again before saving.
const LIMIT = 16 * 1024;
const MAX_FILE_BYTES = 8 * 1024 * 1024;
const MAX_TOTAL_BYTES = 16 * 1024 * 1024;
const MAX_FILES = 1000;
const WORKSPACE = "/workspace";
let pendingHttp;

self.onmessage = async ({ data }) => {
    if (typeof data?.httpResult === "string") {
        const resolve = pendingHttp;
        pendingHttp = undefined;
        resolve?.(data.httpResult);
        return;
    }
    let output = "";
    const append = (text) => { output = (output + text + "\n").slice(0, LIMIT); };
    try {
        const runtime = new URL("./runtime/", self.location.href).href;
        const python = await loadPyodide({
            indexURL: runtime,
            lockFileURL: new URL("pyodide-lock.json", runtime).href,
            stdout: append,
            stderr: append,
        });
        const fs = python.FS;
        fs.mkdir(WORKSPACE);
        fs.chdir(WORKSPACE);
        for (const folder of data.folders) fs.mkdirTree(WORKSPACE + "/" + folder);
        const given = new Map();
        for (const [path, encoded] of Object.entries(data.files)) {
            const bytes = fromBase64(encoded);
            const slash = path.lastIndexOf("/");
            if (slash > 0) fs.mkdirTree(WORKSPACE + "/" + path.slice(0, slash));
            fs.writeFile(WORKSPACE + "/" + path, bytes);
            given.set(path, bytes);
        }

        try {
            python.registerJsModule("_stillwater_http", {
                send: async (request) => {
                    if (!data.networkEnabled) return JSON.stringify({ error: "Sandbox network access is off." });
                    if (pendingHttp) return JSON.stringify({ error: "Wait for the previous HTTP request to finish." });
                    return new Promise(resolve => {
                        pendingHttp = resolve;
                        self.postMessage({ request });
                    });
                },
            });
            python.runPython(`
import sys as _sys
from types import ModuleType as _ModuleType
_http = _ModuleType("stillwater_http")
exec("""
import json
from _stillwater_http import send

async def request(url, method="GET", *, headers=None, body=None):
    response = json.loads(await send(json.dumps({
        "url": url, "method": method, "headers": headers or {}, "body": body,
    })))
    if response.get("error"):
        raise RuntimeError(response["error"])
    return response
""", _http.__dict__)
_sys.modules[_http.__name__] = _http
del _http, _sys, _ModuleType
`);
            await python.runPythonAsync(data.code);
        } catch (error) {
            self.postMessage({ error: String(error).slice(0, LIMIT), output });
            return;
        }

        const changed = Object.create(null);
        const folders = [];
        const seen = new Set();
        let count = 0;
        let total = 0;
        const walk = (dir, prefix) => {
            for (const name of fs.readdir(dir)) {
                // Names starting with "." (and links) aren't saved back to the sandbox.
                if (name.startsWith(".")) continue;
                const path = prefix ? prefix + "/" + name : name;
                const full = dir + "/" + name;
                const stat = fs.lstat(full);
                if (fs.isDir(stat.mode)) {
                    folders.push(path);
                    walk(full, path);
                } else if (fs.isFile(stat.mode)) {
                    seen.add(path);
                    const bytes = fs.readFile(full);
                    const before = given.get(path);
                    if (before && equal(before, bytes)) continue;
                    if (bytes.length > MAX_FILE_BYTES) throw new Error(path + " is over 8 MiB, the most a run can save per file.");
                    total += bytes.length;
                    if (++count > MAX_FILES || total > MAX_TOTAL_BYTES) throw new Error("The run changed more than a run can save (16 MiB, 1000 files).");
                    changed[path] = toBase64(bytes);
                }
            }
        };
        walk(WORKSPACE, "");
        const deleted = [...given.keys()].filter(path => !seen.has(path));
        self.postMessage({ output, changed, deleted, folders });
    } catch (error) {
        self.postMessage({ error: String(error).slice(0, LIMIT), output });
    }
};

function fromBase64(encoded) {
    const binary = atob(encoded);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
    return bytes;
}

function toBase64(bytes) {
    let binary = "";
    for (let i = 0; i < bytes.length; i += 0x8000) {
        binary += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
    }
    return btoa(binary);
}

function equal(a, b) {
    if (a.length !== b.length) return false;
    for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false;
    return true;
}
