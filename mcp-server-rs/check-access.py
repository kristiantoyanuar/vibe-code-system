#!/usr/bin/env python3
"""Checks access tokens and the read-only level of the Rust server against a fake main app.

The fake listens on 127.0.0.1:8080, so stop anything using that port. Build first: cargo build --release
The main app's own decision is tested by McpAccessCheck in the backend.
"""
import http.client, json, os, subprocess, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
PORT = 18082
asked, reached, bodies = [], [], []
decisions = {"semcp_read": (200, {"level": "read", "username": "ana"}),
             "semcp_full": (200, {"level": "full", "username": "boss"}),
             "semcp_off": (403, {}), "semcp_broken": (500, {}), "semcp_odd": (200, {"level": "admin"}),
             "semcp_redirect": (302, {})}
checks, failures = 0, []

class Fake(BaseHTTPRequestHandler):
    def reply(self):
        raw = self.rfile.read(int(self.headers.get("content-length") or 0))
        if self.path == "/api/internal/mcp-access":
            question = json.loads(raw)
            asked.append(question)
            status, answer = decisions.get(question.get("token"), (401, {}))
        else:
            reached.append((self.command, self.path))
            if raw:
                bodies.append(json.loads(raw))
            status, answer = 200, []
        data = json.dumps(answer).encode()
        self.send_response(status)
        self.send_header("content-length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)
    do_GET = do_POST = do_PUT = reply
    def log_message(self, *args): pass

def send(token, method="tools/list", params=None):
    connection = http.client.HTTPConnection("127.0.0.1", PORT, timeout=20)
    headers = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream",
               "MCP-Protocol-Version": "2025-11-25"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    connection.request("POST", "/mcp", json.dumps({"jsonrpc": "2.0", "id": 1, "method": method,
                                                   "params": params or {}}), headers)
    response = connection.getresponse()
    text = response.read().decode()
    connection.close()
    if response.status != 200:
        return response.status, response.getheader("www-authenticate"), None
    return 200, None, json.loads(text)

def check(ok, message):
    global checks
    checks += 1
    if not ok:
        failures.append(message)
        print("FAILED", message)

def start(settings):
    env = {k: v for k, v in os.environ.items() if not k.startswith("MCP_")}
    process = subprocess.Popen([f"{HERE}/target/release/mcp-server"], env=dict(env, MCP_PORT=str(PORT), **settings),
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    for _ in range(100):
        try:
            send(None)
            return process
        except OSError:
            time.sleep(0.1)
    process.kill()
    raise SystemExit("the server did not start")

def names(answer):
    return [t["name"] for t in answer["result"]["tools"]]

def call(token, tool, arguments):
    result = send(token, "tools/call", {"name": tool, "arguments": arguments})[2]["result"]
    return result["isError"], result["content"][0]["text"]

def main():
    fake = ThreadingHTTPServer(("127.0.0.1", 8080), Fake)
    threading.Thread(target=fake.serve_forever, daemon=True).start()
    process = start({})
    try:
        everything = names(send("semcp_full")[2])
        readable = names(send("semcp_read")[2])
        check(len(everything) == 55 and len(readable) == 22, f"tool counts {len(everything)} {len(readable)}")

        # A reader calls every other tool: each is refused and none reaches the main app.
        reached.clear()
        for tool in sorted(set(everything) - set(readable)):
            error, text = call("semcp_read", tool, {})
            check(error and "read-only" in text, f"reader and {tool}: {text}")
        check(not reached, f"refused calls reached the main app: {reached}")
        check(call("semcp_read", "module_list", {})[0] is False and reached == [("GET", "/api/modules")], "reader reads")
        check(call("semcp_full", "migration_check", {"sql": "select 1"})[0] is False, "full access checks")

        # Who ran a command is the signed-in user, and the arguments reach the main app under its names.
        reached.clear(), bodies.clear()
        call("semcp_full", "ssh_run", {"command": "ls", "wait_seconds": 5, "startedBy": "someone else"})
        call("semcp_full", "ssh_job_output", {"job_id": "a1", "offset": 0, "wait_seconds": 2})
        check(reached == [("POST", "/api/ssh/run"), ("GET", "/api/ssh/jobs/a1/output?offset=0&waitSeconds=2")],
              f"ssh addresses {reached}")
        check(bodies[0]["startedBy"] == "boss" and bodies[0]["waitSeconds"] == 5, f"ssh body {bodies}")

        for token, status in [(None, 401), ("semcp_unknown", 401), ("semcp_off", 403), ("semcp_broken", 503),
                              ("semcp_odd", 503), ("semcp_redirect", 503), ("not-a-token", 401),
                              ("semcp_" + "x" * 200, 401)]:
            got = send(token)
            check(got[0] == status, f"{str(token)[:20]}: {got[0]}, expected {status}")
        check(send(None)[1] == "Bearer", f"challenge {send(None)[1]}")
        check(send("semcp_unknown")[1] == 'Bearer error="invalid_token"', f"challenge {send('semcp_unknown')[1]}")
        check(not any(len(q.get("token", "")) > 100 for q in asked), "an overlong token was sent on")

        # Asked at every request, so a revoked token stops at once.
        decisions["semcp_full"] = (401, {})
        check(send("semcp_full")[0] == 401, "revoked")
    finally:
        process.kill(); process.wait()

    # An external issuer has its own allow list; access tokens do not work beside it.
    process = start({"MCP_OAUTH_ISSUER": "https://auth.example.com", "MCP_OAUTH_RESOURCE": "https://box.example.com/mcp",
                     "MCP_OAUTH_JWKS_URI": "https://127.0.0.1:1/jwks", "MCP_OAUTH_OPERATORS": "admin"})
    try:
        asked.clear()
        check(send("semcp_read")[0] == 401 and not asked, "access token beside an external issuer")
    finally:
        process.kill(); process.wait()

    # Without the main app nothing passes.
    fake.shutdown(); fake.server_close()
    process = start({})
    try:
        check(send("semcp_read")[0] == 503, "main app down")
    finally:
        process.kill(); process.wait()
    print(f"{checks} checks, {len(failures)} failed")
    raise SystemExit(1 if failures else 0)

main()
