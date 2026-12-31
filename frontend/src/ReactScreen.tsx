import { InlineNotification, Loading } from "@carbon/react";
import { useEffect, useRef, useState } from "react";
import { send, type ScreenBundle } from "./api";
import { screenHash } from "./pages";
import type { Params } from "./screenData";

export type ReactManifest = { kind: "react"; title: string; apis?: string[]; opens?: string[] };

type ScreenApp = {
  params: Params;
  request(method: string, path: string, body?: unknown): Promise<unknown>;
  open(name: string, params?: Params): void;
};

type ScreenModule = {
  mount(
    element: HTMLElement,
    app: ScreenApp,
    ready: () => void,
    failed: (error: unknown) => void,
  ): () => void;
};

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

type Props = {
  name: string;
  page: ReactManifest;
  bundle: ScreenBundle;
  params: Params;
  /** Shown in the header: nothing while it loads or when it fails, and not marked as the page's screen. */
  inHeader?: boolean;
};

export function ReactScreen({ name, page, bundle, params, inHeader = false }: Props) {
  const container = useRef<HTMLDivElement>(null);
  const [status, setStatus] = useState<"loading" | "ready" | "error">("loading");
  const [problem, setProblem] = useState("");

  useEffect(() => {
    const element = container.current;
    if (!element) return;
    let active = true;
    let unmount: (() => void) | undefined;
    setStatus("loading");

    function failed(error: unknown) {
      if (!active) return;
      if (inHeader) console.error(`Header screen ${name}:`, error);
      setProblem((error instanceof Error ? error.message : String(error)).slice(0, 500));
      setStatus("error");
    }

    if (bundle.runtime !== "inline") {
      failed("This React screen must be republished to use the inline runtime.");
      return;
    }

    const app: ScreenApp = {
      params,
      async request(method, path, body) {
        if (!active) throw new Error("This screen is closed");
        if (!permitted(page.apis ?? [], method, path)) {
          throw new Error("This screen has no permission to call that service route");
        }
        return send(method, path, body, "error");
      },
      open(name, params) {
        if (!active || !(page.opens ?? []).includes(name)) return;
        const values = navigationParams(params);
        if (values) window.location.hash = screenHash(name, values);
      },
    };
    async function load(target: HTMLElement) {
      if (!active) return;
      const url = URL.createObjectURL(new Blob([bundle.js], { type: "text/javascript" }));
      try {
        const module: ScreenModule = await import(/* @vite-ignore */ url);
        if (active) {
          unmount = module.mount(target, app, () => {
            if (active) setStatus((current) => current === "error" ? current : "ready");
          }, failed);
        }
      } catch (error) {
        failed(error);
      } finally {
        URL.revokeObjectURL(url);
      }
    }
    queueMicrotask(() => void load(element));
    return () => {
      active = false;
      // Dispose the project's React root after the host finishes its current commit.
      if (unmount) queueMicrotask(unmount);
    };
  }, [bundle, page, params, name, inHeader]);

  // Each screen's stylesheet reaches its own content only, also when the header shows another screen.
  const content = (
    <>
      <div className="react-screen__content" data-screen-css={name} ref={container} />
      {bundle.runtime === "inline" && bundle.css && (
        <style>{`@scope (.react-screen__content[data-screen-css="${name}"]) { ${bundle.css} }`}</style>
      )}
    </>
  );

  // The browser add-on's runner looks for data-react-screen: a header screen must not answer to it.
  if (inHeader) {
    return (
      <section className="header-screen" data-header-screen={name} aria-label={page.title} hidden={status === "error"}>
        {content}
      </section>
    );
  }

  return (
    <section data-react-screen={status} aria-label={page.title}>
      {status === "loading" && <Loading description="Loading" withOverlay={false} />}
      {status === "error" && <InlineNotification kind="error" lowContrast hideCloseButton title={problem} />}
      {content}
    </section>
  );
}
