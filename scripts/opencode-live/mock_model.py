"""A scripted OpenAI-compatible model for scripts/opencode-live-check.sh: no network, no API key.

Each request without a tool result asks for the tool call in the file named by MOCK_CALL (JSON {"name", "args"});
once a tool result is in the conversation it answers with text. OpenCode's title requests get a short title.
"""
import json
import os
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

CALL_FILE = os.environ["MOCK_CALL"]


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(json.dumps({"data": [{"id": "m", "object": "model"}]}).encode())

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        messages = body.get("messages", [])
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()

        def chunk(delta, finish=None):
            data = {"id": "c1", "object": "chat.completion.chunk", "created": int(time.time()), "model": "m",
                    "choices": [{"index": 0, "delta": delta, "finish_reason": finish}]}
            self.wfile.write(("data: " + json.dumps(data) + "\n\n").encode())
            self.wfile.flush()

        first = json.dumps(messages[:1]).lower()
        if "title" in first and "generate" in first:
            chunk({"role": "assistant", "content": "Live check"})
            chunk({}, "stop")
        elif any(m.get("role") == "tool" for m in messages):
            chunk({"role": "assistant", "content": "All done now."})
            chunk({}, "stop")
        else:
            call = json.load(open(CALL_FILE))
            chunk({"role": "assistant", "content": "Working on it. "})
            chunk({"tool_calls": [{"index": 0, "id": "call_1", "type": "function",
                                   "function": {"name": call["name"], "arguments": ""}}]})
            chunk({"tool_calls": [{"index": 0, "function": {"arguments": json.dumps(call["args"])}}]})
            chunk({}, "tool_calls")
        self.wfile.write(b"data: [DONE]\n\n")
        self.wfile.flush()


ThreadingHTTPServer(("127.0.0.1", int(sys.argv[1])), Handler).serve_forever()
