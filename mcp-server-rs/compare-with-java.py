#!/usr/bin/env python3
"""Calls every tool on the Java and the Rust server and compares what each sends the main app and answers.

A fake main app listens on 127.0.0.1:8080, so stop anything using that port. Build both servers first:
  mvn -q -f ../mcp-server/pom.xml package -DskipTests && cargo build --release
"""
import decimal, json, os, subprocess, threading, time, urllib.request, urllib.error
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
seen, mode = [], {"status": 200, "answer": None}
PNG = "iVBORw0KGgo="

class Fake(BaseHTTPRequestHandler):
    def reply(self):
        length = int(self.headers.get("content-length") or 0)
        if self.headers.get("transfer-encoding") == "chunked":
            raw = b""
            while (size := int(self.rfile.readline(), 16)):
                raw += self.rfile.read(size); self.rfile.readline()
            self.rfile.readline()
        else:
            raw = self.rfile.read(length)
        # Decimals are compared as written.
        body = json.loads(raw, parse_float=decimal.Decimal) if raw else None
        if self.path == "/api/internal/mcp-access":
            # The Rust server asking who this is; Java has no such question.
            data = json.dumps({"level": "full", "username": "c"}).encode()
            self.send_response(200)
            self.send_header("content-length", str(len(data)))
            self.end_headers()
            return self.wfile.write(data)
        # Only the Rust server says who started a test run.
        if isinstance(body, dict) and self.path.endswith("/test"):
            body.pop("startedBy", None)
        seen.append((self.command, self.path, body))
        answer = mode["answer"]
        if answer is None:
            if self.path == "/api/definitions":
                answer = [{"type": "bpmn", "name": "a", "z": 1}, {"type": "other", "name": "b"}]
            elif self.path.endswith("/preview"):
                answer = {"screen": "s", "version": "draft", "role": "ADMIN", "note": "n", "image": PNG}
            elif "/screens/" in self.path and self.path.endswith("/test"):
                answer = {"run": 1, "results": [{"name": "sc", "steps": [
                    {"step": 1, "what": "open", "image": PNG}, {"step": 2, "what": "x", "image": None}]}]}
            else:
                answer = {"ok": True, "path": self.path}
        data = json.dumps(answer).encode()
        self.send_response(mode["status"])
        self.send_header("content-type", "application/json")
        self.send_header("content-length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)
    do_GET = do_POST = do_PUT = do_DELETE = reply
    def log_message(self, *args): pass

def post(port, body):
    request = urllib.request.Request(f"http://127.0.0.1:{port}/mcp", json.dumps(body).replace('"EXACT"', "12345678901234567.890123").encode(),
        {"Content-Type": "application/json", "Accept": "application/json, text/event-stream",
         "MCP-Protocol-Version": "2025-11-25", **({"Authorization": "Bearer semcp_compare"} if port == 18082 else {}),
         **sessions.get(port, {})})
    try:
        response = urllib.request.urlopen(request, timeout=30)
    except urllib.error.HTTPError as e:
        return {"http": e.code}
    if response.headers.get("Mcp-Session-Id"):
        sessions[port] = {"Mcp-Session-Id": response.headers["Mcp-Session-Id"]}
    text = response.read().decode()
    if text and not text.startswith("{"):
        text = [l[5:] for l in text.splitlines() if l.startswith("data:")][-1]
    return json.loads(text) if text.strip() else None

sessions = {}

def start(command, port, extra):
    env = {k: v for k, v in os.environ.items() if not k.startswith("MCP_")}
    process = subprocess.Popen(command, env=dict(env, **extra), stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    for _ in range(600):
        try:
            post(port, {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {
                "protocolVersion": "2025-11-25", "capabilities": {}, "clientInfo": {"name": "c", "version": "1"}}})
            post(port, {"jsonrpc": "2.0", "method": "notifications/initialized"})
            return process
        except OSError:
            time.sleep(0.1)
    process.kill()
    raise SystemExit(f"{command[0]} did not start")

def sample(schema, name, full):
    kind = schema.get("type")
    if kind == "string": return f"{name} a&b+c/d é"
    if kind == "integer": return 7
    if kind == "boolean": return True
    if kind == "array": return [sample(schema.get("items", {"type": "string"}), name, full)]
    if "properties" in schema:
        return {k: sample(v, k, full) for k, v in schema["properties"].items() if full or k in schema.get("required", [])}
    return {"id": "n1", "nested": {"amount": 12345678901234567.89, "none": None, "list": [1, 0.10]}}

def normal(result):
    """A tool result, with JSON inside text parsed so that spacing does not count."""
    if "result" not in result:
        error = result.get("error", {})
        return ("protocol error", error.get("code"))
    content = []
    for item in result["result"]["content"]:
        if item["type"] == "text":
            text = item["text"]
            head, mark, tail = text.partition("\nPicture:")
            try: content.append(("json", json.loads(head, parse_float=decimal.Decimal), mark + tail))
            except ValueError: content.append(("text", text))
        else:
            content.append((item["type"], item.get("data"), item.get("mimeType")))
    return (result["result"].get("isError", False), content)

def main():
    fake = ThreadingHTTPServer(("127.0.0.1", 8080), Fake)
    threading.Thread(target=fake.serve_forever, daemon=True).start()
    java = start(["java", "-jar", f"{HERE}/../mcp-server/target/mcp-server.jar", "--server.port=18081"], 18081, {})
    rust = start([f"{HERE}/target/release/mcp-server"], 18082, {"MCP_PORT": "18082"})
    try:
        tools = post(18081, {"jsonrpc": "2.0", "id": 2, "method": "tools/list"})["result"]["tools"]
        ours = post(18082, {"jsonrpc": "2.0", "id": 2, "method": "tools/list"})["result"]["tools"]
        # The ssh, test_, doc_, appearance_ and mail_ tools exist only here.
        ours = [t for t in ours if not t["name"].startswith(("ssh_", "test_", "doc_", "document_", "appearance_", "mail_"))]
        # These gained inputs or say more only here (docs/tool-changes-design.md). Their old calls are still compared below.
        changed = {"screen_save", "screen_file_save", "screen_get", "menu_save", "change_list", "user_save"}
        by_name = lambda list_: {t["name"]: t for t in list_ if t["name"] not in changed}
        differences, count = [], 0
        if by_name(tools) != by_name(ours):
            differences.append(("tools/list", [n for n in by_name(tools) if by_name(tools)[n] != by_name(ours).get(n)]))

        cases = []
        for tool in tools:
            name, schema = tool["name"], tool["inputSchema"]
            if name == "server_health": continue
            for full in (False, True):
                cases.append((f"{name} {'full' if full else 'required'}", name, sample(schema, "v", full), 200, None))
        cases += [
            ("exact decimals", "screen_save", {"name": "s", "definition": {"amount": "EXACT"}, "reason": "r"}, 200, None),
            ("exact decimals in a list", "service_test", {"name": "s", "scenarios": [{"a": "EXACT"}]}, 200, None),
            ("preview number params", "screen_preview", {"screen": "s", "role": "ADMIN", "params": {"id": 5, "b": True}}, 200, None),
            ("numbers as text", "process_get", {"name": "p", "version": "3"}, 200, None),
            ("boolean as text", "service_deploy", {"name": "s", "dry_run": "true"}, 200, None),
            ("dry run", "service_deploy", {"name": "s", "dry_run": True}, 200, None),
            ("real deploy", "service_deploy", {"name": "s", "dry_run": False, "note": "n"}, 200, None),
            ("remove one link", "implementation_link", {"requirements": ["FR-1"], "kind": "service", "version": 1,
                "reason": "r", "remove": True}, 200, None),
            ("remove two links", "implementation_link", {"requirements": ["FR-1", "FR-2"], "kind": "service",
                "version": 1, "reason": "r", "remove": True}, 200, None),
            ("unknown properties", "requirement_save", {"reason": "r", "extra": 1,
                "items": [{"title": "t", "bogus": 1, "experience": {"ux": {"userGoal": "g", "x": 2}}}]}, 200, None),
            ("empty file", "service_file_save", {"name": "s", "path": "p", "content": "", "reason": "r"}, 200, None),
            ("main app refuses", "module_list", {}, 409, {"message": "No such thing"}),
            ("main app fails", "module_list", {}, 500, {"oops": 1}),
            ("no browser", "screen_preview", {"screen": "s", "role": "ADMIN"}, 409,
                {"message": "no browser is installed here"}),
            ("preview refused", "screen_preview", {"screen": "s", "role": "ADMIN"}, 403, {"message": "no"}),
            ("missing argument", "requirement_get", {}, 200, None),
            ("wrong type", "process_get", {"name": "p", "version": "x"}, 200, None),
        ]
        for label, name, arguments, status, answer in cases:
            mode.update(status=status, answer=answer)
            got = []
            for port in (18081, 18082):
                seen.clear()
                result = post(port, {"jsonrpc": "2.0", "id": 3, "method": "tools/call",
                                     "params": {"name": name, "arguments": arguments}})
                got.append((list(seen), normal(result)))
            count += 1
            if got[0] != got[1]:
                differences.append((label, got))

        print(f"{count} calls compared, {len(differences)} differences")
        for label, got in differences:
            print("\n==", label)
            if label == "tools/list":
                print(got)
                continue
            for who, (requests, result) in zip(("java", "rust"), got):
                print(f"  {who} sent   {json.dumps(requests, ensure_ascii=False, default=str)[:600]}")
                print(f"  {who} answer {json.dumps(result, ensure_ascii=False, default=str)[:300]}")
    finally:
        java.kill(); rust.kill(); fake.shutdown()

main()
