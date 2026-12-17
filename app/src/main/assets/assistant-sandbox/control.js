"use strict";

let worker;
let timer;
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
    window.stillwaterMessage = { result };
}

window.stillwaterHttpResult = function (response) {
    if (window.stillwaterMessage?.request === undefined || !worker) return;
    window.stillwaterMessage = null;
    startTimer();
    worker.postMessage({ httpResult: JSON.stringify(response) });
};

window.stillwaterRun = function (input, networkEnabled) {
    clearTimeout(timer);
    worker?.terminate();
    window.stillwaterMessage = null;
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
        const output = typeof data?.output === "string" ? data.output.slice(0, 16384) : "";
        if (typeof data?.error === "string") {
            complete({ output, error: data.error.slice(0, 16384) });
            return;
        }
        const files = data?.files;
        if (files === null || typeof files !== "object" || Array.isArray(files)) {
            complete({ error: "The runner returned an invalid workspace." });
            return;
        }
        const names = Object.keys(files);
        if (names.length > 16 || !names.every(name => /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/.test(name) &&
            typeof files[name] === "string" && files[name].length <= 16384)) {
            complete({ error: "The runner returned an invalid workspace." });
            return;
        }
        complete({ output, files });
    };
    worker.onerror = () => complete({ error: "Couldn't start the Python runtime." });
    remaining = 18000;
    startTimer();
    worker.postMessage({ ...input, networkEnabled });
};
