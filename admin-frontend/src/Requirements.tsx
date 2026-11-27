import { useEffect, useState } from "react";
import { type Item, type Link, type Release, useApi, type ProgressRow } from "./api";
import { Detail } from "./Detail";
import { Progress } from "./Implementations";
import { ModuleSelect, useModules } from "./modules";
import { type Arrange, buildTree, byCode, countUnder, indexLinks, type Node, pathTo, planWarnings, PLANNED, PRIORITIES, prune } from "./tree";
import { Message, Status, TYPES } from "./ui";

const LEVELS = ["Modules", "Business", "Functions", "Everything"];
const FILTERS = ["module", "type", "status", "needsReview", "priority", "release", "text"];

type Props = { selected?: string; params: URLSearchParams; refresh: number };

/** The types whose progress is worth showing. */
const BUILT = ["functional_requirement", "business_rule", "non_functional"];

/** The view (arrangement, sorting, level and filters) is kept in the address, after "?". */
export function Requirements({ selected, params, refresh }: Props) {
  const modules = useModules(refresh);
  const releases = useApi<Release[]>("/api/releases", refresh);
  const everything = useApi<Item[]>("/api/requirements", refresh);
  const links = useApi<Link[]>("/api/requirements/links", refresh);

  const filter = new URLSearchParams();
  FILTERS.forEach((key) => params.get(key) && filter.set(key, params.get(key)!));
  // The server searches descriptions too, so filtering is done there.
  const matching = useApi<Item[]>(filter.size ? `/api/requirements?${filter}` : null, refresh);

  const arrange = (params.get("arrange") ?? "br") as Arrange;
  const level = Number(params.get("level") ?? 2);
  const sortBy = params.get("sort") ?? "code";
  const descending = params.get("dir") === "desc";

  // Nodes that were opened or closed by hand, against what the level says.
  const [toggled, setToggled] = useState(new Set<string>());
  const built = useApi<ProgressRow[]>("/api/implementations", refresh);

  const set = (changes: Record<string, string>) => {
    const next = new URLSearchParams(params);
    Object.entries(changes).forEach(([key, value]) => (value ? next.set(key, value) : next.delete(key)));
    history.replaceState(null, "", `#requirements/${selected ?? ""}?${next}`);
    dispatchEvent(new HashChangeEvent("hashchange"));
  };
  const href = (code: string) => `#requirements/${code}?${params}`;

  const items = new Map((everything.data ?? []).map((item) => [item.code, item]));
  const index = indexLinks(links.data ?? []);
  const releaseList = releases.data ?? [];
  const progress = new Map((built.data ?? []).map((row) => [row.code, row.progress]));

  const value: Record<string, (item: Item) => string | number> = {
    code: (item) => item.code,
    priority: (item) => (item.priority ? PRIORITIES.indexOf(item.priority) : 9),
    release: (item) => (item.release ? releaseList.findIndex((r) => r.code === item.release) : 999),
    status: (item) => item.status,
    built: (item) => progress.get(item.code) ?? "",
    needs: (item) => index.targets(item.code, "depends_on").length,
    questions: (item) => openQuestions(item.code),
    tests: (item) => index.sources(item.code, "verifies").length,
    roles: (item) => index.sources(item.code, "can").length,
  };
  const openQuestions = (code: string) => index.sources(code, "blocks").filter((q) => items.get(q)?.status !== "agreed").length;
  const compare = (a: Item, b: Item) => {
    const key = value[sortBy] ?? value.code;
    const left = key(a);
    const right = key(b);
    const order = typeof left === "number" ? left - (right as number) : byCode(left, right as string);
    return (descending ? -order : order) || byCode(a.code, b.code);
  };

  // Dropped items are left out unless they are asked for.
  const shown = new Map([...items].filter(([, item]) => (params.get("status") === "dropped") === (item.status === "dropped")));
  const ready = everything.data && links.data && modules.data && releases.data && (!filter.size || matching.data);
  const full = ready ? buildTree(shown, index, modules.data!, releaseList, arrange, compare) : [];
  const matched = new Set((matching.data ?? []).map((item) => item.code));
  const tree = filter.size ? prune(full, matched) : full;

  const defaultOpen = (node: Node) => node.level < level || (node.level === 0 && node.children.some((c) => c.level === 0));
  // A filtered tree shows everything that was kept.
  const isOpen = (node: Node) => filter.size > 0 || defaultOpen(node) !== toggled.has(node.id);
  const toggle = (node: Node) => {
    const next = new Set(toggled);
    if (!next.delete(node.id)) next.add(node.id);
    setToggled(next);
  };

  // Open the way to the selected item, so following a link in the detail shows where it is.
  useEffect(() => {
    if (!ready || !selected) return;
    const closed = (pathTo(full, selected) ?? []).filter((node) => !isOpen(node));
    if (closed.length) {
      setToggled((current) => {
        const next = new Set(current);
        // Set, not flip, so running twice does no harm.
        closed.forEach((node) => (defaultOpen(node) ? next.delete(node.id) : next.add(node.id)));
        return next;
      });
    }
  }, [selected, ready]);

  useEffect(() => {
    document.querySelector("table.tree tr.selected")?.scrollIntoView({ block: "nearest" });
  }, [selected, ready, toggled]);

  const columns = [
    ["code", "Requirement"], ["priority", "Priority"], ["release", "Release"], ["status", "Status"], ["built", "Built"],
    ["needs", "Needs"], ["questions", "Open Q"], ["tests", "Tests"], ["roles", "Roles"],
  ];

  const rows = (nodes: Node[], depth: number): React.ReactNode[] =>
    nodes.flatMap((node) => {
      const open = isOpen(node);
      const indent = { paddingLeft: `${0.4 + depth * 1.1}rem` };
      const twist = node.children.length ? (
        <button className="twist" aria-label={open ? "Close" : "Open"} aria-expanded={open}
                onClick={(e) => { e.stopPropagation(); toggle(node); }}>
          {open ? "▾" : "▸"}
        </button>
      ) : (
        <span className="twist" />
      );
      const below = open ? rows(node.children, depth + 1) : [];

      if (!node.code) {
        return [
          <tr key={node.id} className="folder" onClick={() => toggle(node)}>
            <td colSpan={columns.length} style={indent}>
              {twist}{node.name} <span className="muted">({countUnder(node, shown)})</span>
            </td>
          </tr>,
          ...below,
        ];
      }

      const item = items.get(node.code)!;
      const planned = PLANNED.includes(item.type);
      const requirement = planned && item.type !== "non_functional";
      const needs = index.targets(item.code, "depends_on").sort(byCode);
      const warnings = planWarnings(item, items, index, releaseList);
      const parents = index.targets(item.code, "refines").map((code) => items.get(code));
      const elsewhere = parents.find((p) => p && p.module !== item.module);
      if (elsewhere) warnings.push(`In another module than ${elsewhere.code}`);
      const classes = [item.type, node.context ? "context" : "", item.code === selected ? "selected" : ""];

      return [
        <tr key={node.id} className={classes.join(" ")} onClick={() => (location.hash = href(item.code))}>
          <td style={indent}>
            {twist}
            {!requirement && <span className="tag">{TYPES[item.type]}</span>}
            <a href={href(item.code)}>{item.code}</a> {item.title}
          </td>
          <td>{item.priority}</td>
          <td>{item.release}</td>
          <td>
            <Status value={item.status} />
            {item.needs_review && <span title={item.review_reason}> ⚠</span>}
          </td>
          <td>{BUILT.includes(item.type) && progress.has(item.code) && <Progress value={progress.get(item.code)!} />}</td>
          <td>
            {needs.slice(0, 3).join(", ")}{needs.length > 3 && ` +${needs.length - 3}`}
            {warnings.length > 0 && <span className="flag" title={warnings.join("; ")}> ⚠</span>}
          </td>
          <td>{planned && openQuestions(item.code) ? openQuestions(item.code) : ""}</td>
          <td>{item.type === "functional_requirement" ? index.sources(item.code, "verifies").length : ""}</td>
          <td>{item.type === "functional_requirement" ? index.sources(item.code, "can").length : ""}</td>
        </tr>,
        ...below,
      ];
    });

  const select = (key: string, label: string, all: string, options: [string, string][]) => (
    <select value={params.get(key) ?? ""} onChange={(e) => set({ [key]: e.target.value })} aria-label={label}>
      <option value="">{all}</option>
      {options.map(([optionValue, text]) => <option key={optionValue} value={optionValue}>{text}</option>)}
    </select>
  );
  const error = everything.error ?? links.error ?? modules.error ?? releases.error ?? matching.error;

  return (
    <>
      <div className="filters">
        <ModuleSelect modules={modules.data ?? []} value={params.get("module") ?? ""} onChange={(code) => set({ module: code })} />
        {select("type", "Type", "All types", Object.entries(TYPES))}
        {select("status", "Status", "All statuses", [["draft", "draft"], ["agreed", "agreed"], ["dropped", "dropped"]])}
        {select("priority", "Priority", "All priorities", [...PRIORITIES.map((p): [string, string] => [p, p]), ["none", "no priority"]])}
        {select("release", "Release", "All releases", [...releaseList.map((r): [string, string] => [r.code, `${r.code} ${r.name}`]), ["none", "no release"]])}
        <label>
          <input type="checkbox" checked={params.get("needsReview") === "true"}
                 onChange={(e) => set({ needsReview: e.target.checked ? "true" : "" })} /> Needs review
        </label>
        <input type="search" placeholder="Search" value={params.get("text") ?? ""} onChange={(e) => set({ text: e.target.value })} />
        {filter.size > 0 && matching.data && <span className="muted">{matching.data.length} match</span>}
      </div>
      <div className="filters">
        <label>
          Inside each module, arrange by{" "}
          <select value={arrange} onChange={(e) => { setToggled(new Set()); set({ arrange: e.target.value === "br" ? "" : e.target.value }); }}>
            <option value="br">Business requirement</option>
            <option value="priority">Priority</option>
            <option value="release">Release</option>
            <option value="status">Status</option>
          </select>
        </label>
        <span>Open to:</span>
        {LEVELS.map((label, n) => (
          <button key={label} className={n === level ? "selected" : ""} disabled={filter.size > 0}
                  onClick={() => { setToggled(new Set()); set({ level: String(n) }); }}>
            {label}
          </button>
        ))}
      </div>

      <div className="split">
        <div className="pane">
          {!ready || tree.length === 0 ? (
            <Message error={error} empty={ready ? "Nothing matches." : undefined} />
          ) : (
            <table className="tree">
              <thead>
                <tr>
                  {columns.map(([key, label]) => (
                    <th key={key} aria-sort={key === sortBy ? (descending ? "descending" : "ascending") : undefined}>
                      <button onClick={() => set({ sort: key, dir: key === sortBy && !descending ? "desc" : "" })}>
                        {label}{key === sortBy ? (descending ? " ↓" : " ↑") : ""}
                      </button>
                    </th>
                  ))}
                </tr>
              </thead>
              <tbody>{rows(tree, 0)}</tbody>
            </table>
          )}
        </div>
        <div className="pane detail">
          {selected ? (
            <Detail key={selected} code={selected} refresh={refresh} href={href} items={items} modules={modules.data ?? []} />
          ) : (
            <p className="muted">Select a requirement.</p>
          )}
        </div>
      </div>
    </>
  );
}
