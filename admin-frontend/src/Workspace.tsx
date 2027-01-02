import { ChevronRight, CollapseAll, ExpandAll, SidePanelClose, SidePanelOpen } from "@carbon/icons-react";
import { Search, Select, SelectItem, Tag } from "@carbon/react";
import { useEffect, useMemo, useRef, useState } from "react";
import { API, useApi } from "./api";
import { DiffLines } from "./FileDiff";
import { Markdown } from "./Markdown";
import { findSection, SectionList, SectionPanel, useSections } from "./OnThisPage";
import { above, kept } from "./treeRules";
import { Message, when } from "./ui";

type Page = {
  code: string; title: string; version: number; parent: string | null;
  position: number; archived: boolean; created_at: string; reason: string;
};
type Revision = Page & { body: string };
type Match = Pick<Page, "code" | "version"> & { path: string; excerpt: string };
const base = `${API}/documents`;
const href = (code: string) => `#documents/${code}`;
// Kept in this browser, as the side menu is.
const OPEN = "admin.documents.open";
const HIDDEN = "admin.documents.treeHidden";

function snapshot(page: Revision) {
  return [page.title, `Parent: ${page.parent ?? "Root"}`, `Position: ${page.position}`,
    page.archived ? "Archived" : "Active", "", page.body].join("\n");
}

function Reader({ code, at, pages, refresh }: { code: string; at: string | null; pages: Map<string, Page>; refresh: number }) {
  const path = `${base}/page/${encodeURIComponent(code)}`;
  const [version, select] = useState(0);
  const latest = useApi<Revision>(path, refresh);
  const history = useApi<Page[]>(path + "/versions", refresh);
  const previous = useApi<Revision>(version ? path + "?version=" + version : null, refresh);
  const page = latest.data;
  const shown = version ? previous.data : page;
  const root = useRef<HTMLElement>(null);
  const { sections, current } = useSections(root, shown?.body);
  const links = useMemo(() => {
    const address = (slug: string) => `${href(code)}?at=${encodeURIComponent(slug)}`;
    return {
      address,
      go: (slug: string) => {
        const heading = findSection(root.current, slug);
        if (!heading) return;
        // The address can be copied, without making a step for the Back button.
        window.history.replaceState(null, "", address(slug));
        heading.scrollIntoView();
        heading.focus({ preventScroll: true });
      },
    };
  }, [code]);
  // An address naming a section goes there. Pictures and diagrams above it may still be growing, so it is held
  // there for a moment, until the person does something.
  const loaded = !!page;
  useEffect(() => {
    const article = root.current;
    if (!at || !article) return;
    const go = () => findSection(article, at)?.scrollIntoView();
    const sizes = new ResizeObserver(go);
    sizes.observe(article);
    const done = () => sizes.disconnect();
    const events = ["wheel", "touchstart", "keydown", "pointerdown"];
    events.forEach(e => addEventListener(e, done, { once: true, passive: true }));
    const timer = setTimeout(done, 3000);
    return () => {
      done();
      clearTimeout(timer);
      events.forEach(e => removeEventListener(e, done));
    };
  }, [at, loaded]);
  if (!page) return <Message error={latest.error} />;
  const ancestors = above(pages, code);
  const list = sections.length > 1 && <SectionList sections={sections} current={current} address={links.address} choose={links.go} />;
  return <div className="reader"><article ref={root}>
    <header>
      <nav aria-label="Breadcrumb">
        <a href="#documents">Documents</a>
        {ancestors.map(p => <span key={p.code}> / <a href={href(p.code)}>{p.title}</a></span>)}
      </nav>
      <h2>{page.title} {page.archived && <Tag>Archived</Tag>}</h2>
      <div className="workspace__meta">
        <span>v{page.version} · Updated {when(page.created_at)}</span>
        <details>
          <summary>Revision history</summary>
          <Select id="document-version" labelText="Compare with current" size="sm" value={version} onChange={e => select(Number(e.target.value))}>
            <SelectItem value={0} text={`Current · v${page.version}`} />
            {history.data?.filter(p => p.version < page.version).map(p =>
              <SelectItem key={p.version} value={p.version} text={`v${p.version} · ${when(p.created_at)} · ${p.reason}`} />)}
          </Select>
          {shown && <p>v{shown.version} · {shown.reason}</p>}
          {history.error && <Message error={history.error} />}
        </details>
      </div>
    </header>
    {list && <details className="reader__folded"><summary>On this page</summary>{list}</details>}
    {!shown ? <Message error={previous.error} /> : <>
      {version > 0 && <>
        <h3>Changes from v{version} to v{page.version}</h3>
        <DiffLines before={snapshot(shown)} after={snapshot(page)} />
        <h3>{shown.title} · v{version}</h3>
      </>}
      <Markdown title={shown.title} text={shown.body} documents={new Set(pages.keys())} sections={links} />
    </>}
  </article>
  {list && <SectionPanel sections={sections} current={current} address={links.address} choose={links.go} />}
  </div>;
}

type TreeProps = {
  selected?: string;
  children: ReadonlyMap<string | null, Page[]>;
  open: ReadonlySet<string>;
  keep: (open: Set<string>) => void;
  refresh: number;
  onChosen?: () => void;
  onHide: () => void;
};

/** The search box and the pages, with the branches a person has opened. */
function Tree({ selected, children, open, keep, refresh, onChosen, onHide }: TreeProps) {
  const [query, setQuery] = useState("");
  const [term, setTerm] = useState("");
  useEffect(() => {
    const timer = setTimeout(() => setTerm(query.trim()), 200);
    return () => clearTimeout(timer);
  }, [query]);
  const results = useApi<Match[]>(term ? `${base}/search?text=${encodeURIComponent(term)}` : null, refresh);
  const branches = [...children.keys()].filter((code): code is string => !!code);

  const toggle = (code: string) => {
    const next = new Set(open);
    if (!next.delete(code)) next.add(code);
    keep(next);
  };
  function list(parent: string | null): React.ReactNode {
    return <ul className="pagetree__list">{children.get(parent)?.map(p => {
      const branch = children.has(p.code);
      const opened = branch && open.has(p.code);
      return <li key={p.code}>
        <div className={selected === p.code ? "pagetree__row pagetree__row--current" : "pagetree__row"}>
          {branch ? <button type="button" className="pagetree__twist" aria-expanded={opened} aria-label={`Branch ${p.title}`} onClick={() => toggle(p.code)}>
            <ChevronRight />
          </button> : <span className="pagetree__gap" />}
          <a href={href(p.code)} aria-current={selected === p.code ? "page" : undefined} onClick={onChosen}>{p.title}</a>
        </div>
        {opened && list(p.code)}
      </li>;
    })}</ul>;
  }

  return <>
    <Search size="md" labelText="Search documents" placeholder="Search documents" value={query}
      onChange={e => setQuery(e.target.value)} onClear={() => setQuery("")} />
    <div className="pagetree__head">
      <span>{term ? "Found" : "Pages"}</span>
      {!term && branches.length > 0 && <>
        <button type="button" aria-label="Expand all" title="Expand all" onClick={() => keep(new Set(branches))}><ExpandAll /></button>
        <button type="button" aria-label="Collapse all" title="Collapse all" onClick={() => keep(new Set())}><CollapseAll /></button>
      </>}
      <button type="button" aria-label="Hide pages" title="Hide pages" onClick={onHide}><SidePanelClose /></button>
    </div>
    <div className="pagetree__scroll">
      {!term ? list(null) : !results.data ? <Message error={results.error} /> :
        !results.data.length ? <Message empty="No matching documents." /> :
        <ul className="pagetree__list">{results.data.map(m => <li key={m.code} className="pagetree__match">
          <a href={href(m.code)} onClick={() => { setQuery(""); onChosen?.(); }}>{m.path} · v{m.version}</a>
          <p className="muted">{m.excerpt}</p>
        </li>)}</ul>}
    </div>
  </>;
}

export function Workspace({ selected, at, refresh }: { selected?: string; at: string | null; refresh: number }) {
  const { data, error } = useApi<Page[]>(base, refresh);
  const [open, setOpen] = useState(() => new Set(kept(localStorage.getItem(OPEN))));
  const [hidden, setHidden] = useState(() => localStorage.getItem(HIDDEN) === "true");
  // The pages over the text, where the reader is too narrow to have them beside it.
  const [over, setOver] = useState(false);
  const overlay = useRef<HTMLDialogElement>(null);

  const pages = new Map((data ?? []).map(p => [p.code, p]));
  const children = new Map<string | null, Page[]>();
  for (const p of data ?? []) {
    if (!children.has(p.parent)) children.set(p.parent, []);
    children.get(p.parent)!.push(p);
  }
  const code = selected || children.get(null)?.[0]?.code;

  const keep = (next: Set<string>) => {
    setOpen(next);
    localStorage.setItem(OPEN, JSON.stringify([...next]));
  };
  const hide = (value: boolean) => {
    setHidden(value);
    localStorage.setItem(HIDDEN, String(value));
  };
  // Opening a page opens the branches above it, so that the tree shows where it is.
  const path = code ? above(pages, code).map(p => p.code).join(" ") : "";
  useEffect(() => {
    const closed = path.split(" ").filter(c => c && !open.has(c));
    if (closed.length) keep(new Set([...open, ...closed]));
  }, [code, path]);
  useEffect(() => {
    scrollTo(0, 0);
    setOver(false);
  }, [code]);
  useEffect(() => {
    if (over) overlay.current?.showModal();
  }, [over]);

  if (!data) return <Message error={error} />;
  const tree = { selected: code, children, open, keep, refresh };

  return <div className="workspace-frame">
    <div className={hidden ? "workspace workspace--full" : "workspace"}>
      <nav className="pagetree workspace__side" aria-label="Document tree">
        <Tree {...tree} onHide={() => hide(true)} />
      </nav>
      <div className="workspace__main">
        <button type="button" className="workspace__show workspace__show--wide" onClick={() => hide(false)}><SidePanelOpen /> Pages</button>
        <button type="button" className="workspace__show workspace__show--narrow" onClick={() => setOver(true)}><SidePanelOpen /> Pages</button>
        {code ? <Reader key={code} code={code} at={at} pages={pages} refresh={refresh} /> :
          <Message empty="No documents yet. Create a page with document_save through MCP." />}
      </div>
    </div>
    {over && <dialog ref={overlay} className="pagetree pagetree--over" aria-label="Document tree" onClose={() => setOver(false)}>
      <Tree {...tree} onChosen={() => setOver(false)} onHide={() => setOver(false)} />
    </dialog>}
  </div>;
}
