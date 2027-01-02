import { ChevronRight, CollapseAll, ExpandAll, SidePanelClose, SidePanelOpen } from "@carbon/icons-react";
import { Search } from "@carbon/react";
import { useEffect, useRef, useState, type ReactNode } from "react";
import { useApi } from "./api";
import { branchesOf, kept, wayTo, type TreeNode } from "./treeRules";
import { Message } from "./ui";

// The page tree of a reader, beside its page: Documents and the user guide.

export type Found = { key: string; href: string; label: string; excerpt: string };

type Props = {
  /** The page being read. */
  selected?: string;
  nodes: TreeNode[];
  /** Names what this browser remembers of this tree, as the side menu is remembered. */
  store: string;
  label: string;
  /** The name of the whole tree, for a screen reader. */
  name: string;
  search: string;
  /** The address that finds `term`, and its answer as the lines to show. */
  find: (term: string) => string;
  found: (answer: unknown) => Found[];
  nothing: string;
  refresh: number;
  children: ReactNode;
};

type TreeProps = Omit<Props, "children" | "store"> & {
  open: ReadonlySet<string>;
  keep: (open: Set<string>) => void;
  onChosen?: () => void;
  onHide: () => void;
};

/** The search box and the pages, with the branches a person has opened. */
function Tree({ selected, nodes, label, search, find, found, nothing, refresh, open, keep, onChosen, onHide }: TreeProps) {
  const [query, setQuery] = useState("");
  const [term, setTerm] = useState("");
  useEffect(() => {
    const timer = setTimeout(() => setTerm(query.trim()), 200);
    return () => clearTimeout(timer);
  }, [query]);
  const results = useApi<unknown>(term ? find(term) : null, refresh);
  const branches = branchesOf(nodes);
  const matches = term && results.data ? found(results.data) : null;

  const toggle = (key: string) => {
    const next = new Set(open);
    if (!next.delete(key)) next.add(key);
    keep(next);
  };
  function list(items: TreeNode[]): ReactNode {
    return <ul className="pagetree__list">{items.map(node => {
      const branch = node.children.length > 0;
      const opened = branch && open.has(node.key);
      return <li key={node.key}>
        <div className={selected === node.key ? "pagetree__row pagetree__row--current" : "pagetree__row"}>
          {branch ? <button type="button" className="pagetree__twist" aria-expanded={opened} aria-label={`Branch ${node.title}`} onClick={() => toggle(node.key)}>
            <ChevronRight />
          </button> : <span className="pagetree__gap" />}
          {node.href
            ? <a href={node.href} aria-current={selected === node.key ? "page" : undefined} onClick={onChosen}>{node.title}</a>
            : <button type="button" className="pagetree__group" tabIndex={-1} onClick={() => toggle(node.key)}>{node.title}</button>}
          {node.note && <span className="pagetree__note">{node.note}</span>}
        </div>
        {opened && list(node.children)}
      </li>;
    })}</ul>;
  }

  return <>
    <Search size="md" labelText={search} placeholder={search} value={query}
      onChange={e => setQuery(e.target.value)} onClear={() => setQuery("")} />
    <div className="pagetree__head">
      <span>{term ? "Found" : label}</span>
      {!term && branches.length > 0 && <>
        <button type="button" aria-label="Expand all" title="Expand all" onClick={() => keep(new Set(branches))}><ExpandAll /></button>
        <button type="button" aria-label="Collapse all" title="Collapse all" onClick={() => keep(new Set())}><CollapseAll /></button>
      </>}
      <button type="button" aria-label="Hide pages" title="Hide pages" onClick={onHide}><SidePanelClose /></button>
    </div>
    <div className="pagetree__scroll">
      {!term ? list(nodes) : !matches ? <Message error={results.error} /> :
        !matches.length ? <Message empty={nothing} /> :
        <ul className="pagetree__list">{matches.map(m => <li key={m.key} className="pagetree__match">
          <a href={m.href} onClick={() => { setQuery(""); onChosen?.(); }}>{m.label}</a>
          <p className="muted">{m.excerpt}</p>
        </li>)}</ul>}
    </div>
  </>;
}

/** The tree beside the page it opens: hidden when asked, and over the page where there is no room for both. */
export function PageFrame({ children, store, ...tree }: Props) {
  const openKey = `${store}.open`;
  const hiddenKey = `${store}.treeHidden`;
  const [open, setOpen] = useState(() => new Set(kept(localStorage.getItem(openKey))));
  const [hidden, setHidden] = useState(() => localStorage.getItem(hiddenKey) === "true");
  // The pages over the text, where the reader is too narrow to have them beside it.
  const [over, setOver] = useState(false);
  const overlay = useRef<HTMLDialogElement>(null);
  const code = tree.selected;

  const keep = (next: Set<string>) => {
    setOpen(next);
    localStorage.setItem(openKey, JSON.stringify([...next]));
  };
  const hide = (value: boolean) => {
    setHidden(value);
    localStorage.setItem(hiddenKey, String(value));
  };
  // Opening a page opens the branches above it, so that the tree shows where it is.
  const way = code ? wayTo(tree.nodes, code) : [];
  useEffect(() => {
    const closed = way.filter(key => !open.has(key));
    if (closed.length) keep(new Set([...open, ...closed]));
  }, [code, way.join(" ")]);
  useEffect(() => {
    scrollTo(0, 0);
    setOver(false);
  }, [code]);
  useEffect(() => {
    if (over) overlay.current?.showModal();
  }, [over]);

  return <div className="workspace-frame">
    <div className={hidden ? "workspace workspace--full" : "workspace"}>
      <nav className="pagetree workspace__side" aria-label={tree.name}>
        <Tree {...tree} open={open} keep={keep} onHide={() => hide(true)} />
      </nav>
      <div className="workspace__main">
        <button type="button" className="workspace__show workspace__show--wide" onClick={() => hide(false)}><SidePanelOpen /> Pages</button>
        <button type="button" className="workspace__show workspace__show--narrow" onClick={() => setOver(true)}><SidePanelOpen /> Pages</button>
        {children}
      </div>
    </div>
    {over && <dialog ref={overlay} className="pagetree pagetree--over" aria-label={tree.name} onClose={() => setOver(false)}>
      <Tree {...tree} open={open} keep={keep} onChosen={() => setOver(false)} onHide={() => setOver(false)} />
    </dialog>}
  </div>;
}
