"use strict";

// The page between the app and the Python worker. The app sends a run's input in chunks
// (stillwaterInputChunk), starts it (stillwaterRun), polls stillwaterMessage for network requests and the
// end of the run, and then reads the result in chunks (stillwaterResultChunk). Limits mirror SandboxLimits.
const MAX_FILE_BYTES = 8 * 1024 * 1024;
const MAX_TOTAL_BYTES = 16 * 1024 * 1024;
const MAX_FILES = 1000;
const OUTPUT_LIMIT = 16384;

let worker;
let timer;
let input = [];
let resultText = "";
// Time left on the run's limit. The timer is paused while a network request is pending, because the app
// may be waiting for the owner to allow it ("Ask each time").
let remaining = 0;
let started = 0;

function startTimer() {
    started = Date.now();
    timer = setTimeout(() => complete({ error: "Python execution timed out." }), remaining);
}

function pauseTimer() {
    clearTimeout(timer);
    remaining = Math.max(0, remaining - (Date.now() - started));
}
window.stillwaterMessage = null;

function complete(result) {
    clearTimeout(timer);
    worker?.terminate();
    worker = undefined;
    resultText = JSON.stringify(result);
    window.stillwaterMessage = { done: resultText.length };
}

window.stillwaterInputReset = function () { input = []; };
window.stillwaterInputChunk = function (chunk) { if (typeof chunk === "string") input.push(chunk); };

window.stillwaterResultChunk = function (start, size) {
    let end = Math.min(resultText.length, start + size);
    const last = resultText.charCodeAt(end - 1);
    if (end < resultText.length && last >= 0xD800 && last <= 0xDBFF) end--;
    return resultText.slice(start, end);
};

window.stillwaterHttpResult = function (response) {
    if (window.stillwaterMessage?.request === undefined || !worker) return;
    window.stillwaterMessage = null;
    startTimer();
    worker.postMessage({ httpResult: JSON.stringify(response) });
};

const segment = /^[^./\\\u0000-\u001f\u007f][^/\\\u0000-\u001f\u007f]*$/;
function validPath(path) {
    if (typeof path !== "string" || path.length === 0 || path.length > 512) return false;
    const parts = path.split("/");
    return parts.length <= 16 && parts.every(part => segment.test(part) && new TextEncoder().encode(part).length <= 128);
}

function validResult(data) {
    const changed = data?.changed;
    if (changed === null || typeof changed !== "object" || Array.isArray(changed)) return false;
    if (!Array.isArray(data.deleted) || !Array.isArray(data.folders)) return false;
    const names = Object.keys(changed);
    if (names.length > MAX_FILES) return false;
    let total = 0;
    for (const name of names) {
        const value = changed[name];
        if (!validPath(name) || typeof value !== "string") return false;
        const bytes = value.length / 4 * 3;
        if (bytes > MAX_FILE_BYTES + 3) return false;
        total += bytes;
    }
    return total <= MAX_TOTAL_BYTES + 3 * names.length &&
        data.deleted.every(validPath) && data.folders.every(validPath);
}

window.stillwaterRun = function (networkEnabled) {
    clearTimeout(timer);
    worker?.terminate();
    window.stillwaterMessage = null;
    let run;
    try {
        run = JSON.parse(input.join(""));
    } catch (_) {
        complete({ error: "The app sent an invalid Python input." });
        return;
    } finally {
        input = [];
    }
    worker = new Worker("worker.mjs", { type: "module" });
    worker.onmessage = ({ data }) => {
        if (typeof data?.request === "string") {
            if (window.stillwaterMessage?.request !== undefined) return;
            pauseTimer();
            window.stillwaterMessage = { request: data.request };
            if (!networkEnabled) window.stillwaterHttpResult({ error: "Sandbox network access is off." });
            else if (data.request.length > 64 * 1024) window.stillwaterHttpResult({ error: "The HTTP request exceeded 64 KiB." });
            return;
        }
        const output = typeof data?.output === "string" ? data.output.slice(0, OUTPUT_LIMIT) : "";
        if (typeof data?.error === "string") {
            complete({ output, error: data.error.slice(0, OUTPUT_LIMIT) });
            return;
        }
        if (!validResult(data)) {
            complete({ output, error: "The runner returned files the sandbox can't accept." });
            return;
        }
        complete({ output, changed: data.changed, deleted: data.deleted, folders: data.folders });
    };
    worker.onerror = () => complete({ error: "Couldn't start the Python runtime." });
    remaining = 18000;
    startTimer();
    worker.postMessage({ ...run, networkEnabled });
};
