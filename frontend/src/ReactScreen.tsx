import { InlineNotification } from "@carbon/react";
import { useEffect, useRef, useState } from "react";
import { send } from "./api";
import { screenHash } from "./pages";
import type { Params } from "./screenData";

export type ReactManifest = { kind: "react"; title: string; apis?: string[]; opens?: string[] };
export type ScreenBundle = { js: string; css: string };

// Only this bootstrap is in the iframe document. The bundle is passed over a private channel
// and loaded as a module, so source files and styles are never interpolated into HTML.
const documentSource = `<!doctype html>
<meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'nonce-screen' blob:; style-src 'unsafe-inline'; img-src data: blob:; font-src data: blob:; media-src data: blob:; base-uri 'none'; form-action 'none'">
<style>html,body,#root{min-height:100%;margin:0;}</style>
<div id="root"></div>
<script nonce="screen">
addEventListener("message", async function start(event) {
  if (event.source !== parent || event.data !== "screen-init" || !event.ports[0]) return;
  removeEventListener("message", start);
  const port = event.ports[0];
  let next = 0;
  const pending = new Map();
  const fail = (error) => port.postMessage({ type: "error", message: String(error?.message ?? error) });
  addEventListener("error", (error) => fail(error.error ?? error.message));
  addEventListener("unhandledrejection", (error) => fail(error.reason));
  port.onmessage = async ({ data }) => {
    if (data.type === "bundle") {
      const { js, css, params } = data;
      window.screenApp = {
        params,
        request(method, path, body) {
          return new Promise((resolve, reject) => {
            const id = ++next;
            pending.set(id, { resolve, reject });
            try {
              port.postMessage({ type: "request", id, method, path, body });
            } catch (error) {
              pending.delete(id);
              reject(error);
            }
          });
        },
        open(name, params) { port.postMessage({ type: "open", name, params }); },
      };
      window.screenReady = () => port.postMessage({ type: "ready" });
      window.screenFailed = fail;
      const style = document.createElement("style");
      style.textContent = css;
      document.head.appendChild(style);
      const module = URL.createObjectURL(new Blob([js], { type: "text/javascript" }));
      try { await import(module); } catch (error) { fail(error); }
      finally { URL.revokeObjectURL(module); }
    } else if (data.type === "response") {
      const request = pending.get(data.id);
      if (!request) return;
      pending.delete(data.id);
      if (data.error) request.reject(new Error(data.error));
      else request.resolve(data.value);
    }
  };
});
</script>`;

function permitted(apis: string[], method: unknown, path: unknown): path is string {
  if (typeof method !== "string" || typeof path !== "string" || path.length > 4096 ||
      !path.startsWith("/api/s/") || /[#\\\u0000-\u0020]/.test(path)) return false;
  let segments: string[];
  try {
    segments = path.split("?", 1)[0].split("/").slice(1).map(decodeURIComponent);
  } catch {
    return false;
  }
  if (segments.some((part) => !part || part === "." || part === ".." || /[/\\%;\u0000-\u001f]/.test(part))) return false;
  return apis.some((api) => {
    const [verb, template] = api.split(" ");
    const expected = template.split("/").slice(1);
    return verb === method && expected.length === segments.length &&
      expected.every((part, index) => part === segments[index] || /^\{[a-z][A-Za-z0-9]*\}$/.test(part));
  });
}

function navigationParams(value: unknown): Record<string, string> | undefined {
  if (value === undefined) return {};
  if (typeof value !== "object" || value === null || Array.isArray(value)) return undefined;
  const entries = Object.entries(value);
  if (entries.length > 20 || entries.some(([key, item]) =>
    key === "draft" || !/^[a-z][A-Za-z0-9]{0,29}$/.test(key) || typeof item !== "string" || item.length > 500)) return undefined;
  return Object.fromEntries(entries);
}

export function ReactScreen({ page, bundle, params }: { page: ReactManifest; bundle: ScreenBundle; params: Params }) {
  const frame = useRef<HTMLIFrameElement>(null);
  const port = useRef<MessagePort>(null);
  const [status, setStatus] = useState<"loading" | "ready" | "error">("loading");
  const [problem, setProblem] = useState("");
  useEffect(() => () => port.current?.close(), []);

  function load() {
    // The frame gets its capabilities only on its initial load.
    if (port.current || !frame.current?.contentWindow) return;
    const channel = new MessageChannel();
    port.current = channel.port1;
    const respond = (id: number, value: unknown, error?: string) =>
      channel.port1.postMessage({ type: "response", id, value, error });
    channel.port1.onmessage = ({ data }) => {
      if (!data || typeof data !== "object") return;
      if (data.type === "ready") setStatus("ready");
      if (data.type === "error") {
        setProblem(String(data.message).slice(0, 500));
        setStatus("error");
      }
      if (data.type === "open" && (page.opens ?? []).includes(data.name)) {
        const values = navigationParams(data.params);
        if (values) window.location.hash = screenHash(data.name, values);
      }
      if (data.type !== "request" || !Number.isSafeInteger(data.id)) return;
      if (!permitted(page.apis ?? [], data.method, data.path)) {
        respond(data.id, undefined, "This screen has no permission to call that service route");
        return;
      }
      send(data.method, data.path, data.body, "error").then(
        (value) => respond(data.id, value),
        (error: Error) => respond(data.id, undefined, error.message),
      );
    };
    frame.current.contentWindow.postMessage("screen-init", "*", [channel.port2]);
    channel.port1.postMessage({ type: "bundle", ...bundle, params });
  }

  return (
    <>
      {status === "error" && <InlineNotification kind="error" lowContrast hideCloseButton title={problem} />}
      <iframe
        ref={frame}
        title={page.title}
        sandbox="allow-scripts"
        referrerPolicy="no-referrer"
        srcDoc={documentSource}
        onLoad={load}
        data-react-screen={status}
        style={{ width: "100%", height: "calc(100vh - 8rem)", minHeight: "28rem", border: 0, display: "block" }}
      />
    </>
  );
}
