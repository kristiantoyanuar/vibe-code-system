// The browser add-on's runner (docs/screens-design.md, steps 5b and 6). A small HTTP server on the loopback address that
// takes one job at a time: "show this screen, draft or live, as this role" (a picture), or {kind: "scenario"}: follow the
// steps of a stored scenario in one browser session and say per step passed, failed or blocked. It asks the main app
// for a test session, opens the box's own address in Chromium with that session as its cookie and gives the session back.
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

// A browser signed in as the test user of a role, that reaches only the box's own address and sends nothing but GETs.
// Every request that was stopped is added to `blocked` as a line of text. `running.close` closes the browser.
async function openSession(role, running, blocked) {
  if (!browserPath) throw new Refused(503, "no Chromium found (set CHROMIUM_PATH)");
  const minted = await platformCall("/api/test-sessions", { role });
  let browser;
  const end = async () => {
    await browser?.close().catch(() => {});
    // The session is given back whatever happened; it would end by itself in 10 minutes.
    await platformCall("/api/test-sessions/end", { token: minted.token }).catch(() => {});
  };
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
    await context.routeWebSocket("**/*", (socket) => {
      const url = new URL(socket.url());
      blocked.push(`WebSocket ${url.origin}${url.pathname} (read only)`);
      return socket.close({ code: 1008, reason: "Browser runs are read only" });
    });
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
    return { context, end };
  } catch (error) {
    await end();
    throw error;
  }
}

// Counts the page's requests in flight. Playwright's own "networkidle" is a state of the document that is already
// reached when the renderer shows another screen by a change of the address, so it cannot tell that the next
// screen has not loaded yet.
function watch(page) {
  const state = { inflight: 0, last: Date.now() };
  page.on("request", () => {
    state.inflight++;
    state.last = Date.now();
  });
  for (const done of ["requestfinished", "requestfailed"]) {
    page.on(done, () => {
      state.inflight = Math.max(0, state.inflight - 1);
      state.last = Date.now();
    });
  }
  return state;
}

// No request in flight and none for 400 ms: the renderer has had time to ask for what the next screen needs.
async function quiet(state, timeout = 15_000) {
  const end = Date.now() + timeout;
  while (Date.now() < end) {
    if (state.inflight === 0 && Date.now() - state.last >= 400) return;
    await new Promise((resolve) => setTimeout(resolve, 50));
  }
}

// What the page shows once a screen has been read: its title or a notice, then the data of the page.
// With a screen name, it waits for the renderer to say (data-screen) that this screen has been read and is on show,
// which an earlier screen still in the page cannot satisfy.
async function settle(page, state, name) {
  await page.waitForSelector(name ? `[data-screen="${name}"]` : "h1.page-title, .cds--inline-notification", { timeout: 20_000 });
  const screen = page.locator("[data-react-screen]");
  if (await screen.count()) {
    await page.locator("[data-react-screen='ready'], [data-react-screen='error']")
      .waitFor({ state: "attached", timeout: 20_000 });
    if (await screen.getAttribute("data-react-screen") === "error") {
      const message = await page.locator("[data-screen] .cds--inline-notification").first().innerText();
      throw new Failed(message);
    }
  }
  if (state) await quiet(state);
  else await page.waitForLoadState("networkidle", { timeout: 20_000 }).catch(() => {});
  await page.waitForFunction(() => !document.querySelector(".cds--loading, .cds--skeleton__text"), null, { timeout: 10_000 }).catch(() => {});
}

function address(screen, version, params) {
  const query = new URLSearchParams(version === "draft" ? { draft: "1", ...params } : params).toString();
  return `${site.origin}/#s/${screen}${query ? "?" + query : ""}`;
}

async function run(job, running) {
  const started = Date.now();
  const blocked = [];
  const { context, end } = await openSession(job.role, running, blocked);
  try {
    const page = await context.newPage();
    await page.goto(address(job.screen, job.version, job.params), { waitUntil: "load" });
    await settle(page, undefined, job.screen);
    const react = await page.locator("[data-react-screen]").count() > 0;
    const text = await pageContent(page, react).innerText();
    const notes = [];
    if (/Not available/.test(text)) notes.push("the page was not available to this role (or does not exist)");
    if (/Nothing to show/.test(text)) notes.push("a list is empty: this box has no rows for this role");
    if (blocked.length) notes.push(`${blocked.length} request(s) that would write or leave the box were blocked`);
    const png = await page.screenshot({ fullPage: true });
    return { image: png.toString("base64"), mediaType: "image/png", notes, blocked, milliseconds: Date.now() - started };
  } finally {
    await end();
  }
}

// ---- scenarios: the steps of a stored scenario, one at a time, in one browser session. Read only.

const TEXT = /^[^\u0000-\u001f\u007f]{1,200}$/;

function checkScenario(job) {
  const base = check({ ...job, version: "draft" });
  if (!Array.isArray(job.steps) || job.steps.length < 1 || job.steps.length > 30) throw new Refused(400, "steps is a list of 1 to 30 steps");
  const steps = job.steps.map((step, index) => {
    const at = `step ${index + 1}`;
    if (!step || typeof step !== "object") throw new Refused(400, `${at} is not an object`);
    if (step.open !== undefined) {
      if (!SCREEN.test(step.open)) throw new Refused(400, `${at}: open is not a screen name`);
      const params = step.params ?? {};
      for (const [key, value] of Object.entries(params)) {
        if (!KEY.test(key) || key === "draft" || typeof value !== "string" || value.length > 200) throw new Refused(400, `${at}: parameter '${key}' is not allowed`);
      }
      return { open: step.open, params };
    }
    if (step.click !== undefined) {
      const c = step.click ?? {};
      if (!(Number.isInteger(c.row) && c.row >= 1 && c.row <= 100) && !(typeof c.button === "string" && TEXT.test(c.button))) throw new Refused(400, `${at}: click is {row} or {button}`);
      return { click: c.row !== undefined ? { row: c.row } : { button: c.button }, optional: step.optional === true };
    }
    if (step.expect !== undefined) {
      const e = step.expect ?? {};
      const [key] = Object.keys(e);
      if (Object.keys(e).length !== 1) throw new Refused(400, `${at}: expect has one key`);
      const v = e[key];
      const ok =
        ((key === "visible" || key === "notVisible" || key === "column") && typeof v === "string" && TEXT.test(v)) ||
        (key === "available" && typeof v === "boolean") ||
        (key === "rows" && v && typeof v === "object" && Object.keys(v).every((k) => (k === "min" || k === "max") && Number.isInteger(v[k]) && v[k] >= 0));
      if (!ok) throw new Refused(400, `${at}: expect ${key} is not valid`);
      return { expect: { [key]: v } };
    }
    throw new Refused(400, `${at}: a step is open, click or expect`);
  });
  return { ...base, steps };
}

const quote = (text) => `'${text}'`;

function describe(step) {
  if (step.open) return `open ${step.open}${Object.keys(step.params ?? {}).length ? " " + JSON.stringify(step.params) : ""}`;
  if (step.click) return step.click.row ? `click row ${step.click.row}` : `click button ${quote(step.click.button)}`;
  const [key] = Object.keys(step.expect);
  const v = step.expect[key];
  if (key === "rows") return `expect rows ${[v.min !== undefined ? "min " + v.min : "", v.max !== undefined ? "max " + v.max : ""].filter(Boolean).join(" ")}`;
  if (key === "available") return `expect page ${v ? "available" : "not available"} for the role`;
  return `expect ${key === "notVisible" ? "not visible" : key} ${quote(v)}`;
}

class Failed extends Error {}
class Blocked extends Error {}

function pageContent(page, react) {
  return page.locator(react ? "[data-react-screen]" : "body");
}

// The buttons of a page definition: label to what pressing it does.
function buttons(definition) {
  const found = new Map();
  if (!definition) return found;
  for (const action of definition.actions ?? []) {
    found.set(action.label, { api: action.api, open: action.open, confirm: action.confirm });
  }
  if (definition.kind === "form" && definition.submit) {
    found.set(definition.submit.label ?? "Save", { api: definition.submit.api, open: definition.submit.open, submit: true });
  }
  return found;
}

async function scenario(job, running) {
  const started = Date.now();
  const blocked = [];
  const results = [];
  running.steps = results;
  const { context, end } = await openSession(job.role, running, blocked);
  try {
    const page = await context.newPage();
    const traffic = watch(page);
    page.setDefaultTimeout(8_000);
    // The page definitions the renderer reads, to know what a button does before it is pressed.
    const definitions = new Map();
    page.on("response", async (response) => {
      const match = new URL(response.url()).pathname.match(/^\/api\/screens\/(?:draft|live)\/([a-z][a-z0-9-]+)$/);
      if (!match || !response.ok()) return;
      try {
        definitions.set(match[1], (await response.json()).definition);
      } catch {
        // The page was left before the answer was read; the next step reads it again.
      }
    });
    let current = job.screen;

    async function navigate(name, params) {
      current = name;
      const before = blocked.length;
      // Always a fresh page: a change of the address alone would leave the last screen's title on show.
      await page.goto("about:blank");
      await page.goto(address(name, name === job.screen ? "draft" : "live", params), { waitUntil: "load" });
      await settle(page, traffic, name);
      if (blocked.length > before && await page.locator("[data-react-screen]").count()) {
        throw new Blocked(blocked.slice(before).join("; "));
      }
    }

    // Pressing something that opens another screen: wait for the address to change, then for the new page.
    async function followed(press) {
      const before = page.url();
      await press();
      await page.waitForFunction((was) => location.href !== was, before, { timeout: 10_000 }).catch(() => {});
      const hash = new URL(page.url()).hash.match(/^#s\/([a-z][a-z0-9-]+)/);
      if (hash) current = hash[1];
      traffic.last = Date.now();
      await settle(page, traffic, current);
    }

    const title = async () => (await page.locator("h1.page-title").first().textContent({ timeout: 3_000 }).catch(() => null))?.trim() ?? null;

    async function perform(step) {
      if (step.open) return navigate(step.open, step.params);
      const definition = definitions.get(current);
      const react = await page.locator("[data-react-screen]").count() > 0;
      const content = pageContent(page, react);
      async function reactClick(press) {
        const before = blocked.length;
        await press();
        traffic.last = Date.now();
        await quiet(traffic);
        if (blocked.length > before) throw new Blocked(blocked.slice(before).join("; "));
        const opened = new URL(page.url()).hash.match(/^#s\/([a-z][a-z0-9-]+)/);
        if (opened) current = opened[1];
        await settle(page, traffic, current);
      }
      if (step.click?.row) {
        const rows = content.locator("table tbody tr");
        const count = await rows.count();
        if (step.click.row > count) throw new Failed(`there are ${count} row(s), not ${step.click.row}`);
        if (react) return reactClick(() => rows.nth(step.click.row - 1).click());
        const action = definition?.rowAction;
        if (!action) throw new Failed("this list has no rowAction: a row does nothing when pressed");
        return followed(() => rows.nth(step.click.row - 1).click());
      }
      if (step.click) {
        const label = step.click.button;
        const pressed = content.getByRole("button", { name: label, exact: true }).first();
        if (react) return reactClick(() => pressed.click());
        const known = buttons(definition);
        const button = known.get(label);
        if (!button) throw new Failed(`no button ${quote(label)} on this screen (it has: ${[...known.keys()].map(quote).join(", ") || "none"})`);
        if (button.api) throw new Blocked(`pressing ${quote(label)} calls ${button.api}, and a browser run only reads`);
        const before = blocked.length;
        if (button.confirm) {
          await followed(async () => {
            await pressed.click();
            await page.locator(".cds--modal.is-visible .cds--btn--primary, .cds--modal.is-visible .cds--btn--danger").first().click();
          });
        } else {
          await followed(() => pressed.click());
        }
        if (blocked.length > before) throw new Blocked(blocked.slice(before).join("; "));
        return;
      }
      const [key] = Object.keys(step.expect);
      const wanted = step.expect[key];
      const body = await content.innerText();
      if (key === "visible" && !body.includes(wanted)) throw new Failed(`the text ${quote(wanted)} is not on the page`);
      if (key === "notVisible" && body.includes(wanted)) throw new Failed(`the text ${quote(wanted)} is on the page`);
      if (key === "available") {
        const shown = react ? definition?.title ?? "React screen" : await title();
        const unavailable = !react && (shown === "Not available" || shown === null);
        if (wanted && unavailable) throw new Failed("the page was not available for this role");
        if (!wanted && !unavailable) throw new Failed("the page was available, not refused");
      }
      if (key === "column") {
        const headers = (await content.locator("table thead th").allTextContents()).map((t) => t.trim());
        if (!headers.includes(wanted)) throw new Failed(`no column ${quote(wanted)}; the columns are ${headers.map(quote).join(", ") || "none"}`);
      }
      if (key === "rows") {
        const count = await content.locator("table tbody tr").count();
        if (wanted.min !== undefined && count < wanted.min) throw new Failed(`${count} row(s), at least ${wanted.min} wanted`);
        if (wanted.max !== undefined && count > wanted.max) throw new Failed(`${count} row(s), at most ${wanted.max} wanted`);
      }
    }

    // The screen under test is opened first, with the scenario's own values; every step then reads what is shown.
    const opening = { step: 0, what: `open ${job.screen} (draft)`, outcome: "passed", message: null, durationMs: 0 };
    const t0 = Date.now();
    try {
      await navigate(job.screen, job.params);
    } catch (error) {
      opening.outcome = "failed";
      opening.message = `the screen could not be opened: ${String(error.message ?? error).split("\n")[0]}`;
    }
    opening.durationMs = Date.now() - t0;
    results.push(opening);

    let hardBlocked = false;
    let stopped = opening.outcome === "failed" ? "the screen could not be opened" : null;
    for (const [index, step] of job.steps.entries()) {
      const result = { step: index + 1, what: describe(step), outcome: "running", message: null, durationMs: 0 };
      results.push(result);
      if (stopped) {
        result.outcome = "skipped";
        result.message = `not run: ${stopped}`;
        continue;
      }
      const t = Date.now();
      try {
        await perform(step);
        result.outcome = "passed";
      } catch (error) {
        if (error instanceof Blocked) {
          result.outcome = "blocked";
          result.message = `blocked (read only): ${error.message}${step.optional ? "; optional, so the scenario can still pass" : ""}`;
          if (!step.optional) {
            stopped = `step ${index + 1} would write and was blocked`;
            hardBlocked = true;
          }
        } else {
          result.outcome = "failed";
          result.message = error instanceof Failed ? error.message : String(error.message ?? error).split("\n")[0];
          stopped = `step ${index + 1} failed`;
          // A picture of what the page showed, for the one failing step.
          result.image = (await page.screenshot({ fullPage: true }).catch(() => null))?.toString("base64");
        }
      }
      result.durationMs = Date.now() - t;
    }
    if (opening.outcome === "failed") opening.image = (await page.screenshot({ fullPage: true }).catch(() => null))?.toString("base64");
    return finish(results, started, hardBlocked);
  } finally {
    await end();
  }
}

// failed if any step failed; blocked if a step that is not optional would have written; otherwise passed.
function finish(results, started, hardBlocked, timedOut = false) {
  const failed = results.some((r) => r.outcome === "failed");
  const outcome = timedOut ? "timed out" : failed ? "failed" : hardBlocked ? "blocked" : "passed";
  return { outcome, steps: results, milliseconds: Date.now() - started };
}

async function job(request) {
  let body = "";
  for await (const chunk of request) {
    body += chunk;
    if (body.length > 40_000) throw new Refused(413, "the job is too large");
  }
  let parsed;
  try {
    parsed = JSON.parse(body);
  } catch {
    throw new Refused(400, "the job is not JSON");
  }
  const isScenario = parsed?.kind === "scenario";
  const checked = isScenario ? checkScenario(parsed) : check(parsed);
  if (busy) throw new Refused(429, "the browser is busy with another job; try again in a few seconds");
  busy = true;
  let timer;
  const running = { close: async () => {}, steps: [] };
  try {
    return await Promise.race([
      (isScenario ? scenario(checked, running) : run(checked, running)).catch((error) => {
        // After the limit the browser is closed under the run, so it ends in an error nobody reads.
        if (running.timedOut) return new Promise(() => {});
        throw error;
      }),
      new Promise((resolve, reject) => {
        timer = setTimeout(() => {
          running.timedOut = true;
          // The browser is closed, which also ends the run and gives the session back.
          running.close();
          if (!isScenario) return reject(new Refused(504, `the picture took longer than ${limitMs / 1000} seconds`));
          // A scenario answers with what it did so far: the step that was running failed, the rest did not run.
          const steps = running.steps.map((r) => (r.outcome === "running" ? { ...r, outcome: "failed", message: `timed out after ${limitMs / 1000} seconds` } : r));
          for (const [index, step] of checked.steps.entries()) {
            if (index + 1 > steps.filter((r) => r.step > 0).length) steps.push({ step: index + 1, what: describe(step), outcome: "skipped", message: "not run: the scenario timed out", durationMs: 0 });
          }
          resolve({ outcome: "timed out", message: `the scenario took longer than ${limitMs / 1000} seconds`, steps, milliseconds: limitMs });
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
