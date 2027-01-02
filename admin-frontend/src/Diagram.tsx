import { useEffect, useRef, useState, type CSSProperties } from "react";
import { createPortal } from "react-dom";
import { link } from "./markdownRules";

// A mermaid code block, drawn. Mermaid is large, so it is fetched only when a page has a diagram. Its drawing is the
// one piece of produced markup this app inserts: "strict" keeps scripts and callbacks out, and a diagram's own
// settings cannot turn that off.

let drawn = 0;

async function draw(source: string, documents?: ReadonlySet<string>, base?: string): Promise<{ svg: string; width: number }> {
  const mermaid = (await import("mermaid")).default;
  mermaid.initialize({ startOnLoad: false, securityLevel: "strict", theme: "neutral", suppressErrorRendering: true });
  const { svg } = await mermaid.render(`diagram${++drawn}`, source);
  const picture = new DOMParser().parseFromString(svg, "image/svg+xml").documentElement;
  // A link in a diagram is held to the same rules as a link in the text.
  for (const a of picture.querySelectorAll("a")) {
    const to = link(a.getAttribute("href") ?? a.getAttribute("xlink:href") ?? "", documents, base);
    a.removeAttribute("href");
    a.removeAttribute("xlink:href");
    if (to.kind === "document" || to.kind === "external") a.setAttribute("href", to.href);
    if (to.kind === "external") {
      a.setAttribute("target", "_blank");
      a.setAttribute("rel", "noopener noreferrer");
    }
  }
  const width = Number(picture.getAttribute("viewBox")?.split(/[\s,]+/)[2]) || 600;
  return { svg: new XMLSerializer().serializeToString(picture), width };
}

export function Diagram({ source, documents, base }: { source: string; documents?: ReadonlySet<string>; base?: string }) {
  const [result, setResult] = useState<{ source: string; svg?: string; width?: number; error?: string }>();
  const [asText, setAsText] = useState(false);
  const [large, setLarge] = useState(false);
  const enlarge = useRef<HTMLButtonElement>(null);
  // The set is made anew on every draw of the page; only a change in its codes matters.
  const codes = documents && [...documents].join(" ");

  useEffect(() => {
    let current = true;
    draw(source, codes === undefined ? undefined : new Set(codes.split(" ")), base)
      .then((done) => current && setResult({ source, ...done }))
      .catch((error: Error) => current && setResult({ source, error: error.message.split("\n")[0] }));
    return () => { current = false; };
  }, [source, codes, base]);

  const shown = result?.source === source ? result : undefined;
  const size = { "--width": `${shown?.width}px` } as CSSProperties;
  const picture = shown?.svg && (
    <div className="diagram__canvas" style={size} dangerouslySetInnerHTML={{ __html: shown.svg }} />
  );

  return (
    <div className="diagram-block">
      <div className="diagram-block__bar">
        <span>Diagram</span>
        {picture && (
          <>
            <button type="button" onClick={() => setAsText(!asText)}>{asText ? "Show diagram" : "Show source"}</button>
            <button type="button" ref={enlarge} onClick={() => setLarge(true)}>Enlarge</button>
          </>
        )}
      </div>
      {shown?.error && <p className="diagram-block__error">This diagram could not be drawn: {shown.error}</p>}
      {asText || shown?.error ? <pre><code>{source}</code></pre> : picture || <p className="diagram-block__wait">Drawing…</p>}
      {large && createPortal(
        <dialog className="enlarged" aria-label="Diagram" ref={(d) => { if (d && !d.open) d.showModal(); }}
          onClose={() => { setLarge(false); enlarge.current?.focus(); }}>
          <form method="dialog"><button>Close</button></form>
          {picture}
        </dialog>,
        document.body,
      )}
    </div>
  );
}
