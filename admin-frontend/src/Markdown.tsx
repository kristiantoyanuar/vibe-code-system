import { createContext, useContext, useId, useMemo, useRef, useState, type ReactNode } from "react";
import { createPortal } from "react-dom";
import ReactMarkdown, { defaultUrlTransform, type Components } from "react-markdown";
import remarkGfm from "remark-gfm";
import { Diagram } from "./Diagram";
import { findSection } from "./OnThisPage";
import { diagramSource, headings, link, pictureAddress, pictureProblem } from "./markdownRules";

// Written text, shown as Markdown. Raw HTML in it is not read as HTML, because the text is written by whoever writes
// the document or the service.

const InLink = createContext(false);

/** A picture, opened larger by clicking it. One that is a link only follows the link. */
function Picture({ src, alt, title }: { src: string; alt: string; title?: string }) {
  const [failed, setFailed] = useState(false);
  const [large, setLarge] = useState(false);
  const inLink = useContext(InLink);
  const button = useRef<HTMLButtonElement>(null);
  const problem = pictureProblem(src) || (failed ? "The picture could not be loaded" : "");
  if (problem) return <span className="prose__missing">{problem}{alt && `: ${alt}`}</span>;
  const from = pictureAddress(src);
  // The other site is not told the address of this app.
  const image = <img src={from} alt={alt} title={title} referrerPolicy="no-referrer" loading="lazy" onError={() => setFailed(true)} />;
  if (inLink) return image;
  return (
    <>
      <button ref={button} type="button" className="prose__picture" aria-label={`Enlarge picture: ${alt}`} onClick={() => setLarge(true)}>
        {image}
      </button>
      {large && createPortal(
        <dialog className="enlarged" aria-label={alt || "Picture"} ref={(d) => { if (d && !d.open) d.showModal(); }}
          onClose={() => { setLarge(false); button.current?.focus(); }}>
          <form method="dialog"><button>Close</button></form>
          <img src={from} alt={alt} referrerPolicy="no-referrer" />
        </dialog>,
        document.body,
      )}
    </>
  );
}

/** Follows a link to a heading of the same text; `go` is the page's own way of doing it. */
type Sections = { address: (slug: string) => string; go: (slug: string) => void };

const components = (documents?: ReadonlySet<string>, sections?: Sections, base?: string): Components => ({
  a({ node: _, href = "", children, ...rest }) {
    const to = link(href, documents, base);
    if (to.kind === "text") return <>{children}</>;
    if (to.kind === "missing") return <span>{children} (unavailable)</span>;
    const inside = <InLink.Provider value>{children}</InLink.Provider>;
    if (to.kind === "section") {
      return (
        <a href={sections?.address(to.slug) ?? href} onClick={(e) => {
          e.preventDefault();
          if (sections) sections.go(to.slug);
          else findSection(e.currentTarget.closest(".prose"), to.slug)?.scrollIntoView();
        }}>
          {inside}
        </a>
      );
    }
    if (to.kind === "document") return <a href={to.href}>{inside}</a>;
    if (to.kind === "footnote") {
      // Scrolls by itself: following the address would leave the page.
      return (
        <a {...rest} href={href} onClick={(e) => { e.preventDefault(); document.getElementById(to.id)?.scrollIntoView({ block: "center" }); }}>
          {inside}
        </a>
      );
    }
    return <a href={to.href} target="_blank" rel="noopener noreferrer">{inside}</a>;
  },
  img: ({ src, alt = "", title }) => <Picture key={String(src)} src={String(src ?? "")} alt={alt} title={title} />,
  pre({ node, ...rest }) {
    const source = node ? diagramSource(node) : null;
    return source === null ? <pre {...rest} /> : <Diagram source={source} documents={documents} base={base} />;
  },
  // A wide table scrolls inside its own frame, also with the keyboard.
  table: ({ node: _, ...rest }) => (
    <div className="prose__table" role="region" aria-label="Table" tabIndex={0}><table {...rest} /></div>
  ),
});

// doc: and image: are this app's own; every other address is held to react-markdown's safe list.
const address = (url: string) => (/^(doc|image):/.test(url) ? url : defaultUrlTransform(url));

type Props = { text: string; documents?: ReadonlySet<string>; title?: string; sections?: Sections; base?: string };

export function Markdown({ text, documents, title, sections, base }: Props): ReactNode {
  // Several texts can be on one page, so each has footnote ids of its own.
  const clobber = `note${useId().replace(/[^a-z0-9]/gi, "")}-`;
  const codes = documents && [...documents].join(" ");
  const parts = useMemo(() => components(codes === undefined ? undefined : new Set(codes.split(" ")), sections, base), [codes, sections, base]);
  return (
    <div className="prose">
      <ReactMarkdown remarkPlugins={[remarkGfm, [headings, title]]} remarkRehypeOptions={{ clobberPrefix: clobber }}
        urlTransform={address} components={parts}>
        {text}
      </ReactMarkdown>
    </div>
  );
}
