import { Checkbox, ContentSwitcher, Search, Select, SelectItem, Switch, Table, TableBody, TableCell, TableHead, TableHeader, TableRow, Tag } from "@carbon/react";
import { useEffect, useState } from "react";
import { API, type Item, type Link, type Release, useApi, type ProgressRow } from "./api";
import type { Coverage } from "./coverage";
import { Detail } from "./Detail";
import { LENSES, lensCodes, lifecycle } from "./lifecycle";
import { Progress } from "./Implementations";
import { ModuleSelect, useModules } from "./modules";
import { closeDetail, Drawer } from "./Drawer";
import { Chip, Menu, Toolbar } from "./Toolbar";
import { type Arrange, buildTree, byCode, countUnder, indexLinks, type Node, pathTo, planWarnings, PLANNED, PRIORITIES, prune } from "./tree";
import { Message, Status, TYPES } from "./ui";

export const STAGES = ["not started", "in progress", "complete", "outdated"];

const LEVELS = ["Modules", "Business", "Functions", "Everything"];
const FILTERS = ["module", "type", "status", "needsReview", "priority", "release", "text"];
/** The server narrows by FILTERS; lens (see lifecycle.ts) needs the tests too, so it is applied here. */

type Props = { selected?: string; params: URLSearchParams; refresh: number; lead?: React.ReactNode };

/** The types whose progress is worth showing. */
export const BUILT =["functional_requirement", "business_rule", "non_functional"];

/** "7/12 complete" with a small bar; the other stages are in the tooltip. */
function RollUp({ total, count }: { total: number; count: Record<string, number> }) {
  if (!total) return null;
  const done = count.complete ?? 0;
  const tip = STAGES.map((stage) => `${count[stage] ?? 0} ${stage}`).join(", ");
  return (
    <span className="rollup" title={tip}>
      <span className="bar"><span style={{ inlineSize: `${(done / total) * 100}%` }} /></span>
      {done}/{total} complete
    </span>
  );
}

/** The view (arrangement, sorting, level and filters) is kept in the address, after "?". */
export function Requirements({ selected, params, refresh, lead }: Props) {
  const modules = useModules(refresh);
  const releases = useApi<Release[]>(`${API}/releases`, refresh);
  const everything = useApi<Item[]>(`${API}/requirements`, refresh);
  const links = useApi<Link[]>(`${API}/requirements/links`, refresh);

  const filter = new URLSearchParams();
  FILTERS.forEach((key) => params.get(key) && filter.set(key, params.get(key)!));
  // The server searches descriptions too, so filtering is done there.
  const matching = useApi<Item[]>(filter.size ? `${API}/requirements?${filter}` : null, refresh);

  const arrange = (params.get("arrange") ?? "br") as Arrange;
  const level = Number(params.get("level") ?? 2);
  const sortBy = params.get("sort") ?? "code";
  const descending = params.get("dir") === "desc";

  // Nodes that were opened or closed by hand, against what the level says.
  const [toggled, setToggled] = useState(new Set<string>());
  const built = useApi<ProgressRow[]>(`${API}/implementations`, refresh);
  const lens = params.get("lens") && LENSES[params.get("lens")!] ? params.get("lens")! : "";
  const coverage = useApi<Coverage>(lens ? `${API}/test-coverage` : null, refresh);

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

  const byLens = lens && everything.data && built.data && coverage.data ? lensCodes(lifecycle(everything.data, built.data, coverage.data), lens) : undefined;
  // Dropped items are left out unless they are asked for.
  const shown = new Map([...items].filter(([, item]) => (params.get("status") === "dropped") === (item.status === "dropped")));
  const ready = everything.data && links.data && modules.data && releases.data && (!filter.size || matching.data) && (!lens || byLens);
  const full = ready ? buildTree(shown, index, modules.data!, releaseList, arrange, compare) : [];
  const matched = new Set((matching.data ?? []).map((item) => item.code).filter((code) => !byLens || byLens.has(code)));
  const narrowed = filter.size > 0 || !!lens;
  const tree = narrowed ? prune(full, filter.size ? matched : byLens ?? new Set()) : full;

  const defaultOpen = (node: Node) => node.level < level || (node.level === 0 && node.children.some((c) => c.level === 0));
  // A filtered tree shows everything that was kept.
  const isOpen = (node: Node) => narrowed || defaultOpen(node) !== toggled.has(node.id);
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
    document.querySelector("table.tree tr.cds--data-table--selected")?.scrollIntoView({ block: "nearest" });
  }, [selected, ready, toggled]);

  /** How far the built-type items under a node are, each counted once. */
  const rollUp = (node: Node) => {
    const count: Record<string, number> = {};
    const seen = new Set<string>();
    const walk = (n: Node) => {
      const stage = n.code && BUILT.includes(items.get(n.code)?.type ?? "") ? progress.get(n.code) : undefined;
      if (stage && !seen.has(n.code!)) {
        seen.add(n.code!);
        count[stage] = (count[stage] ?? 0) + 1;
      }
      n.children.forEach(walk);
    };
    node.children.forEach(walk);
    return { total: seen.size, count };
  };

  const columns = [
    ["code", "Requirement"], ["priority", "Priority"], ["release", "Release"], ["status", "Status"], ["built", "Built"],
    ["needs", "Needs"], ["questions", "Open Q"], ["tests", "Criteria"], ["roles", "Roles"],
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
          <TableRow key={node.id} className="folder clickable" onClick={() => toggle(node)}>
            <TableCell colSpan={columns.length} style={indent}>
              {twist}{node.name} <span className="muted">({countUnder(node, shown)})</span>
              <RollUp {...rollUp(node)} />
            </TableCell>
          </TableRow>,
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
      const classes = ["clickable", item.type, node.context ? "context" : ""];

      return [
        <TableRow key={node.id} className={classes.join(" ")} isSelected={item.code === selected} onClick={() => (location.hash = href(item.code))}>
          <TableCell style={indent}>
            {twist}
            {!requirement && <Tag as="span" size="sm" type="cool-gray">{TYPES[item.type]}</Tag>}
            <a href={href(item.code)}>{item.code}</a> {item.title}
          </TableCell>
          <TableCell>{item.priority}</TableCell>
          <TableCell>{item.release}</TableCell>
          <TableCell>
            <Status value={item.status} />
            {item.needs_review && <span title={item.review_reason}> ⚠</span>}
          </TableCell>
          <TableCell>{BUILT.includes(item.type) && progress.has(item.code) && <Progress value={progress.get(item.code)!} />}</TableCell>
          <TableCell>
            {needs.slice(0, 3).join(", ")}{needs.length > 3 && ` +${needs.length - 3}`}
            {warnings.length > 0 && <span className="flag" title={warnings.join("; ")}> ⚠</span>}
          </TableCell>
          <TableCell>{planned && openQuestions(item.code) ? openQuestions(item.code) : ""}</TableCell>
          <TableCell>{item.type === "functional_requirement" ? index.sources(item.code, "verifies").length : ""}</TableCell>
          <TableCell>{item.type === "functional_requirement" ? index.sources(item.code, "can").length : ""}</TableCell>
        </TableRow>,
        ...below,
      ];
    });

  const select = (key: string, label: string, all: string, options: [string, string][], inPanel = false) => (
    <Select id={`filter-${key}`} size="sm" labelText={label} hideLabel={!inPanel} value={params.get(key) ?? ""}
      onChange={(e) => set({ [key]: e.target.value })}>
      <SelectItem value="" text={all} />
      {options.map(([optionValue, text]) => <SelectItem key={optionValue} value={optionValue} text={text} />)}
    </Select>
  );
  const error = everything.error ?? links.error ?? modules.error ?? releases.error ?? matching.error ?? coverage.error;
  const typeName = params.get("type") ? TYPES[params.get("type")!] ?? params.get("type")! : "";
  const hidden = ["type", "status", "needsReview"].filter((key) => params.get(key));

  return (
    <>
      <Toolbar>
        {lead}
        <Search size="sm" labelText="Search" placeholder="Search" value={params.get("text") ?? ""}
          onChange={(e) => set({ text: e.target.value })} />
        <ModuleSelect modules={modules.data ?? []} value={params.get("module") ?? ""} onChange={(code) => set({ module: code })} />
        {select("release", "Release", "Releases", [...releaseList.map((r): [string, string] => [r.code, `${r.code} ${r.name}`]), ["none", "no release"]])}
        {select("priority", "Priority", "Priorities", [...PRIORITIES.map((p): [string, string] => [p, p]), ["none", "no priority"]])}
        <Menu label="More filters" kind="filters" count={hidden.length}>
          {select("type", "Type", "All types", Object.entries(TYPES), true)}
          {select("status", "Status", "All statuses", [["draft", "draft"], ["agreed", "agreed"], ["dropped", "dropped"]], true)}
          <Checkbox id="needs-review" labelText="Needs review" checked={params.get("needsReview") === "true"}
            onChange={(_, { checked }) => set({ needsReview: checked ? "true" : "" })} />
        </Menu>
        <Menu label="View" kind="view">
          <Select id="arrange" size="sm" labelText="Inside each module, arrange by" value={arrange}
            onChange={(e) => { setToggled(new Set()); set({ arrange: e.target.value === "br" ? "" : e.target.value }); }}>
            <SelectItem value="br" text="Business requirement" />
            <SelectItem value="priority" text="Priority" />
            <SelectItem value="release" text="Release" />
            <SelectItem value="status" text="Status" />
          </Select>
          <span className="panel-label">Open to</span>
          <ContentSwitcher size="sm" aria-label="Open to" selectedIndex={level}
            onChange={({ name }) => { setToggled(new Set()); set({ level: String(name) }); }}>
            {LEVELS.map((label, n) => <Switch key={label} name={n} text={label} disabled={narrowed} />)}
          </ContentSwitcher>
        </Menu>
        {lens && <Chip text={LENSES[lens].label} onClear={() => set({ lens: "" })} />}
        {typeName && <Chip text={typeName} onClear={() => set({ type: "" })} />}
        {params.get("status") && <Chip text={`Status: ${params.get("status")}`} onClear={() => set({ status: "" })} />}
        {params.get("needsReview") === "true" && <Chip text="Needs review" onClear={() => set({ needsReview: "" })} />}
        {narrowed && (filter.size ? matching.data : byLens) && <span className="muted">{filter.size ? matched.size : byLens!.size} match</span>}
      </Toolbar>

      <div className="split single">
        <div className="pane">
          {!ready || tree.length === 0 ? (
            <Message error={error} empty={ready ? "Nothing matches." : undefined} />
          ) : (
            <Table size="sm" className="tree" isSortable>
              <TableHead>
                <TableRow>
                  {columns.map(([key, label]) => (
                    <TableHeader key={key} isSortable isSortHeader={key === sortBy}
                      sortDirection={key !== sortBy ? "NONE" : descending ? "DESC" : "ASC"}
                      onClick={() => set({ sort: key, dir: key === sortBy && !descending ? "desc" : "" })}>
                      {label}
                    </TableHeader>
                  ))}
                </TableRow>
              </TableHead>
              <TableBody>{rows(tree, 0)}</TableBody>
            </Table>
          )}
        </div>
        <Drawer open={!!selected} onClose={() => closeDetail()} label="Requirement"
          className={selected && items.get(selected)?.type === "functional_requirement" ? "drawer--requirement" : undefined}>
          {selected && <Detail key={selected} code={selected} refresh={refresh} href={href} items={items} modules={modules.data ?? []} />}
        </Drawer>
      </div>
    </>
  );
}
