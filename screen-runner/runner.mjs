// The browser add-on's runner (docs/screens-design.md, step 5b). A small HTTP server on the loopback address that takes
// one job at a time: "show this screen, draft or live, as this role". It asks the main app for a test session, opens
// the box's own address in Chromium with that session as its cookie, takes a picture and gives the session back.
//
// What it will not do: reach any address but the box's (nginx), send anything but a GET (the box's data stays as it
// is), run longer than 60 seconds, keep a session, touch the database or read a file of the box. It is one more
// process of the add-on, started by start.sh (Docker) or the init script (native install), only where installed.
import http from "node:http";
import fs from "node:fs";
import { chromium } from "playwright-core";

const port = Number(process.env.RUNNER_PORT ?? 8090);
// nginx, as a browser of the user's would reach it. Inside the Docker box that is port 80, on a machine 8400.
const site = new URL(process.env.RUNNER_SITE ?? "http://127.0.0.1:8400");
// The main app's platform API (loopback only, never through nginx): test sessions.
const platform = process.env.RUNNER_PLATFORM ?? "http://127.0.0.1:8080";
const limitMs = Number(process.env.RUNNER_LIMIT_MS ?? 60_000);
const SCREEN = /^[a-z][a-z0-9-]{1,49}$/;
const ROLE = /^[A-Za-z0-9][A-Za-z0-9._-]{0,49}$/;
const KEY = /^[A-Za-z][A-Za-z0-9_]{0,39}$/;

// The distribution's Chromium (Debian, Alpine, the Docker add-on), or the one Playwright downloaded (Ubuntu, where the
// chromium package is only a snap stub).
const browserPath =
  process.env.CHROMIUM_PATH ??
  ["/usr/bin/chromium", "/usr/bin/chromium-browser", "/usr/bin/google-chrome"].find((path) => fs.existsSync(path)) ??
  [chromium.executablePath()].find((path) => path && fs.existsSync(path));

let busy = false;

class Refused extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

async function platformCall(path, body) {
  const answer = await fetch(platform + path, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body),
    signal: AbortSignal.timeout(10_000),
  });
  const text = await answer.text();
  if (!answer.ok) {
    let message = `the main app answered ${answer.status}`;
    try {
      message = JSON.parse(text).message || message;
    } catch {
      // keep the plain message
    }
    throw new Refused(answer.status === 400 ? 400 : 502, message);
  }
  return JSON.parse(text);
}

function check(job) {
  if (!job || typeof job !== "object") throw new Refused(400, "a job is a JSON object");
  if (!SCREEN.test(job.screen ?? "")) throw new Refused(400, "screen is not a screen name");
  if (job.version !== "draft" && job.version !== "live") throw new Refused(400, "version is draft or live");
  if (!ROLE.test(job.role ?? "")) throw new Refused(400, "role is not a role code");
  const params = job.params ?? {};
  for (const [key, value] of Object.entries(params)) {
    if (!KEY.test(key) || key === "draft" || typeof value !== "string" || value.length > 200)
      throw new Refused(400, `parameter '${key}' is not allowed`);
  }
  return { screen: job.screen, version: job.version, role: job.role, params };
}

async function run(job, running) {
  if (!browserPath) throw new Refused(503, "no Chromium found (set CHROMIUM_PATH)");
  const started = Date.now();
  const minted = await platformCall("/api/test-sessions", { role: job.role });
  let browser;
  const blocked = [];
  running.close = () => browser?.close().catch(() => {});
  try {
    browser = await chromium.launch({
      executablePath: browserPath,
      headless: true,
      // The container has no user namespaces to spare; the box is one machine with one trusted page set.
      args: ["--no-sandbox", "--disable-gpu", "--disable-dev-shm-usage", "--disable-extensions", "--no-first-run",
        // Names are not looked up at all, except the box's own: a second lock behind the request filter below.
        "--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1, EXCLUDE localhost"],
    });
    const context = await browser.newContext({ viewport: { width: 1280, height: 900 }, serviceWorkers: "block" });
    await context.addCookies([{ name: "session", value: minted.token, domain: site.hostname, path: "/api", httpOnly: true, sameSite: "Strict" }]);
    await context.route("**/*", (route) => {
      const request = route.request();
      const url = new URL(request.url());
      if (url.origin !== site.origin) {
        // data: and blob: are not addresses; nothing else leaves the box.
        if (url.protocol === "data:" || url.protocol === "blob:") return route.continue();
        blocked.push(`${request.method()} ${url.origin}${url.pathname} (outside the box)`);
        return route.abort("blockedbyclient");
      }
      if (request.method() !== "GET" && request.method() !== "HEAD") {
        blocked.push(`${request.method()} ${url.pathname} (read only)`);
        return route.abort("blockedbyclient");
      }
      return route.continue();
    });
    const page = await context.newPage();
    const query = new URLSearchParams(job.version === "draft" ? { draft: "1", ...job.params } : job.params).toString();
    await page.goto(`${site.origin}/#s/${job.screen}${query ? "?" + query : ""}`, { waitUntil: "load" });
    // The page shows its title, or a notice, once the screen has been read; then the data of the page is read.
    await page.waitForSelector("h1.page-title, .cds--inline-notification", { timeout: 20_000 });
    await page.waitForLoadState("networkidle", { timeout: 20_000 }).catch(() => {});
    await page.waitForFunction(() => !document.querySelector(".cds--loading"), null, { timeout: 10_000 }).catch(() => {});
    const text = await page.evaluate(() => document.body.innerText);
    const notes = [];
    if (/Not available/.test(text)) notes.push("the page was not available to this role (or does not exist)");
    if (/Nothing to show/.test(text)) notes.push("a list is empty: this box has no rows for this role");
    if (blocked.length) notes.push(`${blocked.length} request(s) that would write or leave the box were blocked`);
    const png = await page.screenshot({ fullPage: true });
    return { image: png.toString("base64"), mediaType: "image/png", notes, blocked, milliseconds: Date.now() - started };
  } finally {
    await browser?.close().catch(() => {});
    // The session is given back whatever happened; it would end by itself in 10 minutes.
    await platformCall("/api/test-sessions/end", { token: minted.token }).catch(() => {});
  }
}

async function job(request) {
  let body = "";
  for await (const chunk of request) {
    body += chunk;
    if (body.length > 10_000) throw new Refused(413, "the job is too large");
  }
  let parsed;
  try {
    parsed = JSON.parse(body);
  } catch {
    throw new Refused(400, "the job is not JSON");
  }
  const checked = check(parsed);
  if (busy) throw new Refused(429, "the browser is busy with another job; try again in a few seconds");
  busy = true;
  let timer;
  const running = { close: async () => {} };
  try {
    return await Promise.race([
      run(checked, running),
      new Promise((_, reject) => {
        timer = setTimeout(() => {
          // The browser is closed, which also ends the run and gives the session back.
          running.close();
          reject(new Refused(504, `the picture took longer than ${limitMs / 1000} seconds`));
        }, limitMs);
      }),
    ]);
  } finally {
    clearTimeout(timer);
    busy = false;
  }
}

const server = http.createServer(async (request, response) => {
  const send = (status, body) => {
    response.writeHead(status, { "Content-Type": "application/json" });
    response.end(JSON.stringify(body));
  };
  try {
    if (request.method === "GET" && request.url === "/health") {
      return browserPath ? send(200, { runner: "UP", busy }) : send(503, { runner: "DOWN", message: "no Chromium found" });
    }
    if (request.method === "POST" && request.url === "/job") return send(200, await job(request));
    send(404, { message: "no such path" });
  } catch (error) {
    if (error instanceof Refused) return send(error.status, { message: error.message });
    // A message may name the page or a path; it never holds the token (the token is only in the cookie).
    send(500, { message: `the picture failed: ${String(error.message ?? error).split("\n")[0]}` });
  }
});

// Loopback only: the main app calls it from the same machine. Nothing else may.
server.listen(port, "127.0.0.1", () => console.log(`screen-runner on 127.0.0.1:${port}, box ${site.origin}, chromium ${browserPath ?? "missing"}`));
for (const signal of ["SIGTERM", "SIGINT"]) process.on(signal, () => server.close(() => process.exit(0)));
