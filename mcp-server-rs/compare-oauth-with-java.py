#!/usr/bin/env python3
"""Sends the same good and bad OAuth tokens to the Java and the Rust server and compares the refusals.

Meant to differ: without an issuer Java serves anyone and Rust serves only access tokens (check-access.py).

A fake main app on 127.0.0.1:8080 serves the signing keys and the operator check. Needs openssl.
Keys made here are thrown away. Build both servers first (see compare-with-java.py).
"""
import base64, http.client, json, os, subprocess, tempfile, threading, time, urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
ISSUER = "https://box.example.com"
RESOURCE = ISSUER + "/mcp"
work = tempfile.mkdtemp()

def b64(data): return base64.urlsafe_b64encode(data).rstrip(b"=").decode()

def make_key(name):
    path = f"{work}/{name}.pem"
    subprocess.run(["openssl", "genpkey", "-algorithm", "RSA", "-pkeyopt", "rsa_keygen_bits:2048", "-out", path],
                   check=True, capture_output=True)
    modulus = subprocess.run(["openssl", "rsa", "-in", path, "-noout", "-modulus"], check=True,
                             capture_output=True, text=True).stdout.strip().split("=")[1]
    return path, {"kty": "RSA", "use": "sig", "alg": "RS256", "kid": name, "e": "AQAB", "n": b64(bytes.fromhex(modulus))}

good_key, good_jwk = make_key("k1")
other_key, _ = make_key("other")

def token(claims=None, header=None, key=good_key, drop=()):
    head = {"alg": "RS256", "kid": "k1", "typ": "JWT", **(header or {})}
    body = {"iss": ISSUER, "aud": RESOURCE, "sub": "admin", "scope": "mcp:operate",
            "exp": int(time.time()) + 600, **(claims or {})}
    for name in drop:
        body.pop(name, None)
    message = f"{b64(json.dumps(head).encode())}.{b64(json.dumps(body).encode())}"
    signature = subprocess.run(["openssl", "dgst", "-sha256", "-sign", key], input=message.encode(),
                               check=True, capture_output=True).stdout
    return f"{message}.{b64(signature)}"

OPERATORS = {"admin": 200, "a&b=c d": 200, "broken": 500}

class Fake(BaseHTTPRequestHandler):
    def do_POST(self):
        # What the Rust server asks; Java asks the GET below.
        question = json.loads(self.rfile.read(int(self.headers["content-length"])))
        status = OPERATORS.get(question.get("subject"), 403)
        data = json.dumps({"level": "full", "username": "u"}).encode() if status == 200 else b""
        self.send_response(status)
        self.send_header("content-length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)
    def do_GET(self):
        url = urllib.parse.urlsplit(self.path)
        if url.path == "/mcp-oauth/jwks":
            status, data = 200, json.dumps({"keys": [good_jwk]}).encode()
        else:
            subject = urllib.parse.parse_qs(url.query).get("subject", [""])[0]
            status, data = {"admin": 204, "a&b=c d": 204, "broken": 500}.get(subject, 403), b""
        self.send_response(status)
        self.send_header("content-length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)
    def log_message(self, *args): pass

INITIALIZE = json.dumps({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {
    "protocolVersion": "2025-11-25", "capabilities": {}, "clientInfo": {"name": "c", "version": "1"}}})

def request(port, method="POST", path="/mcp", authorization=(), extra=()):
    connection = http.client.HTTPConnection("127.0.0.1", port, timeout=20)
    connection.putrequest(method, path)
    body = INITIALIZE.encode() if method == "POST" else b""
    for name, value in [("Content-Type", "application/json"), ("Accept", "application/json, text/event-stream"),
                        ("Content-Length", str(len(body))), *[("Authorization", a) for a in authorization], *extra]:
        connection.putheader(name, value)
    connection.endheaders(body)
    response = connection.getresponse()
    data = response.read().decode()
    connection.close()
    metadata = json.loads(data) if response.status == 200 and path.startswith("/.well-known") else None
    return response.status, response.getheader("www-authenticate"), metadata

def environment(settings):
    env = {k: v for k, v in os.environ.items() if not k.startswith("MCP_")}
    return dict(env, **settings)

SERVERS = {"java": (["java", "-jar", f"{HERE}/../mcp-server/target/mcp-server.jar", "--server.port=18081"], 18081, {}),
           "rust": ([f"{HERE}/target/release/mcp-server"], 18082, {"MCP_PORT": "18082"})}

def start(name, settings):
    command, port, extra = SERVERS[name]
    process = subprocess.Popen(command, env=environment({**settings, **extra}),
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    for _ in range(300):
        if process.poll() is not None:
            return None
        try:
            request(port, "GET", "/nothing")
            return process
        except OSError:
            time.sleep(0.1)
    process.kill()
    return None

def run(settings, cases):
    """Every case's answer from both servers."""
    answers = {}
    for name, (_, port, _) in SERVERS.items():
        process = start(name, settings)
        assert process, f"{name} did not start"
        try:
            answers[name] = [request(port, **case) for _, case in cases]
        finally:
            process.kill(); process.wait()
    return answers

def bearer(value): return {"authorization": [f"Bearer {value}"]}

def main():
    fake = ThreadingHTTPServer(("127.0.0.1", 8080), Fake)
    threading.Thread(target=fake.serve_forever, daemon=True).start()
    now = int(time.time())
    valid = token()
    parts = valid.split(".")
    unsigned = f"{b64(json.dumps({'alg': 'none'}).encode())}.{parts[1]}."
    forged = f"{parts[0]}.{b64(json.dumps({'iss': ISSUER, 'aud': RESOURCE, 'sub': 'admin', 'scope': 'mcp:operate', 'exp': now + 900}).encode())}.{parts[2]}"
    cases = [
        ("good token", bearer(valid)),
        ("lower case bearer", {"authorization": [f"bearer {valid}"]}),
        ("audience in a list", bearer(token({"aud": ["x", RESOURCE]}))),
        ("type at+jwt", bearer(token(header={"typ": "at+jwt"}))),
        ("several scopes", bearer(token({"scope": "a mcp:operate b"}))),
        ("subject needing encoding", bearer(token({"sub": "a&b=c d"}))),
        ("no header", {}),
        ("basic", {"authorization": ["Basic YTpi"]}),
        ("two headers", {"authorization": [f"Bearer {valid}", f"Bearer {valid}"]}),
        ("empty bearer", {"authorization": ["Bearer "]}),
        ("not a token", bearer("abc")),
        ("expired", bearer(token({"exp": now - 5}))),
        ("no expiry", bearer(token(drop=["exp"]))),
        ("not yet valid", bearer(token({"nbf": now + 600}))),
        ("wrong issuer", bearer(token({"iss": "https://evil.example.com"}))),
        ("no issuer", bearer(token(drop=["iss"]))),
        ("wrong audience", bearer(token({"aud": ISSUER}))),
        ("no audience", bearer(token(drop=["aud"]))),
        ("no subject", bearer(token(drop=["sub"]))),
        ("blank subject", bearer(token({"sub": "  "}))),
        ("AI agent", bearer(token({"sub_profile": "ai_agent"}))),
        ("wrong type", bearer(token(header={"typ": "dpop+jwt"}))),
        ("critical extension", bearer(token(header={"crit": ["x"], "x": 1}))),
        ("signed by another key", bearer(token(key=other_key))),
        ("unknown key id", bearer(token(header={"kid": "nope"}, key=other_key))),
        ("unsigned", bearer(unsigned)),
        ("changed claims", bearer(forged)),
        ("says HS256", bearer(token(header={"alg": "HS256"}))),
        ("says RS512", bearer(token(header={"alg": "RS512"}))),
        ("not an operator", bearer(token({"sub": "someone"}))),
        ("operator check fails", bearer(token({"sub": "broken"}))),
        ("no scope", bearer(token(drop=["scope"]))),
        ("other scope", bearer(token({"scope": "mcp:operate2"}))),
        ("scope as a list", bearer(token({"scope": ["mcp:operate"]}))),
        ("not operator and no scope", bearer(token({"sub": "someone"}, drop=["scope"]))),
        ("unknown path, no token", {"method": "GET", "path": "/x"}),
        ("GET mcp, no token", {"method": "GET"}),
        ("metadata", {"method": "GET", "path": "/.well-known/oauth-protected-resource"}),
        ("metadata for mcp", {"method": "GET", "path": "/.well-known/oauth-protected-resource/mcp"}),
        ("path that only looks public", {"method": "GET", "path": "/.well-known/oauth-protected-resource/mcp/x"}),
    ]
    differences = []
    def compare(group, settings, cases, meant={}):
        answers = run(settings, cases)
        for (label, _), java, rust in zip(cases, answers["java"], answers["rust"]):
            expected = meant.get(label)
            note = "" if java == rust else (f"   as meant: rust {rust[0]}" if rust[0] == expected
                                            else f"   DIFFERS: rust {rust[0]}")
            print(f"  {group:9} {label:30} {java[0]}{note}")
            if (rust[0] != expected) if expected else (java != rust):
                differences.append((label, java, rust))
        return len(cases)

    count = compare("box", {"MCP_BOX_OAUTH_ISSUER": ISSUER}, cases)
    count += compare("off", {}, [
        ("no OAuth configured", {}),
        ("proxy expects OAuth", {"extra": [("X-Mcp-OAuth", "on")]}),
        ("metadata when off", {"method": "GET", "path": "/.well-known/oauth-protected-resource"}),
    ], meant={"no OAuth configured": 401, "proxy expects OAuth": 401})

    external = {"MCP_OAUTH_ISSUER": "https://auth.example.com", "MCP_OAUTH_RESOURCE": RESOURCE,
                "MCP_OAUTH_JWKS_URI": "https://127.0.0.1:1/jwks", "MCP_OAUTH_OPERATORS": "admin"}
    count += compare("external", external, [
        ("keys unreachable", bearer(token({"iss": "https://auth.example.com"}))),
        ("metadata", {"method": "GET", "path": "/.well-known/oauth-protected-resource"}),
    ])
    for label, settings in [
        ("both issuers", {**external, "MCP_BOX_OAUTH_ISSUER": ISSUER}),
        ("http issuer", {"MCP_BOX_OAUTH_ISSUER": "http://box.example.com"}),
        ("issuer with query", {"MCP_BOX_OAUTH_ISSUER": "https://box.example.com?a=1"}),
        ("resource not /mcp", {**external, "MCP_OAUTH_RESOURCE": ISSUER + "/other"}),
        ("no operators", {**external, "MCP_OAUTH_OPERATORS": " , "}),
        ("http keys", {**external, "MCP_OAUTH_JWKS_URI": "http://auth.example.com/jwks"}),
        ("only operators", {"MCP_OAUTH_OPERATORS": "admin"}),
    ]:
        started = {}
        for name in SERVERS:
            process = start(name, settings)
            started[name] = process is not None
            if process:
                process.kill(); process.wait()
        count += 1
        print(f"  startup   {label:30} " + ("starts" if started["java"] else "refuses to start")
              + ("" if started["java"] == started["rust"] else "   DIFFERS"))
        if started["java"] != started["rust"]:
            differences.append((label, started))
    fake.shutdown()
    print(f"{count} cases, {len(differences)} differences")
    for difference in differences:
        print(difference)

main()
