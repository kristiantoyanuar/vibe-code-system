import { ContentSwitcher, Search, Select, SelectItem, Switch, Tag } from "@carbon/react";
import { API, type Item, type Release, useApi, type ProgressRow } from "./api";
import { Detail } from "./Detail";
import { ModuleSelect, useModules } from "./modules";
import { BUILT, STAGES } from "./Requirements";
import { byCode, PRIORITIES } from "./tree";
import { Message, TYPES } from "./ui";

const FILTERS = ["module", "type", "priority", "release", "text"];
const BUILT_TYPES = Object.entries(TYPES).filter(([type]) => BUILT.includes(type));

type Props = { selected?: string; params: URLSearchParams; refresh: number };

/** Built requirements on a board by how far they are. The view is kept in the address, after "?". */
export function Tracker({ selected, params, refresh }: Props) {
  const modules = useModules(refresh);
  const releases = useApi<Release[]>(`${API}/releases`, refresh);
  const everything = useApi<Item[]>(`${API}/requirements`, refresh);
  const built = useApi<ProgressRow[]>(`${API}/implementations`, refresh);

  const filter = new URLSearchParams();
  FILTERS.forEach((key) => params.get(key) && filter.set(key, params.get(key)!));
  // The server searches descriptions too, so filtering is done there.
  const matching = useApi<Item[]>(filter.size ? `${API}/requirements?${filter}` : null, refresh);

  const grouped = params.get("lanes") !== "off";
  const set = (changes: Record<string, string>) => {
    const next = new URLSearchParams(params);
    Object.entries(changes).forEach(([key, value]) => (value ? next.set(key, value) : next.delete(key)));
    history.replaceState(null, "", `#tracker/${selected ?? ""}?${next}`);
    dispatchEvent(new HashChangeEvent("hashchange"));
  };
  const href = (code: string) => `#tracker/${code}?${params}`;

  const items = new Map((everything.data ?? []).map((item) => [item.code, item]));
  const releaseList = releases.data ?? [];
  const moduleList = modules.data ?? [];
  const moduleName = (code: string | null) => moduleList.find((m) => m.code === code)?.name ?? "No module";
  const ready = everything.data && built.data && modules.data && releases.data && (!filter.size || matching.data);
  const matched = filter.size ? new Set((matching.data ?? []).map((item) => item.code)) : undefined;

  const priority = (item: Item) => (item.priority ? PRIORITIES.indexOf(item.priority) : 9);
  const cards = (built.data ?? [])
    .flatMap((row) => {
      const item = items.get(row.code);
      const wanted = item && BUILT.includes(item.type) && item.status !== "dropped" && (!matched || matched.has(item.code));
      return wanted ? [{ item, row }] : [];
    })
    .sort((a, b) => priority(a.item) - priority(b.item) || byCode(a.item.code, b.item.code));

  // Lanes follow the module list, so sub-modules stay under their parent.
  const order = (code: string) => (code ? moduleList.findIndex((m) => m.code === code) : 9999);
  const lanes = grouped ? [...new Set(cards.map((c) => c.item.module ?? ""))].sort((a, b) => order(a) - order(b)) : [""];

  const card = ({ item, row }: (typeof cards)[number]) => (
    <div key={item.code} className={`card${item.code === selected ? " selected" : ""}`} onClick={() => (location.hash = href(item.code))}>
      <a href={href(item.code)} onClick={(e) => e.stopPropagation()}>{item.code}</a>
      <div className="title">{item.title}</div>
      <Tag as="span" size="sm" type="cool-gray">{TYPES[item.type]}</Tag>
      {item.priority && <Tag as="span" size="sm" type="purple">{item.priority}</Tag>}
      {item.release && <Tag as="span" size="sm" type="teal">{item.release}</Tag>}
      <div className="meta">{moduleName(item.module)} · {row.links} {row.links === 1 ? "link" : "links"}</div>
    </div>
  );

  const select = (key: string, label: string, all: string, options: [string, string][]) => (
    <Select id={`tracker-${key}`} size="sm" labelText={label} hideLabel value={params.get(key) ?? ""}
      onChange={(e) => set({ [key]: e.target.value })}>
      <SelectItem value="" text={all} />
      {options.map(([optionValue, text]) => <SelectItem key={optionValue} value={optionValue} text={text} />)}
    </Select>
  );
  const error = everything.error ?? built.error ?? modules.error ?? releases.error ?? matching.error;

  return (
    <>
      <div className="filters">
        <ModuleSelect modules={moduleList} value={params.get("module") ?? ""} onChange={(code) => set({ module: code })} />
        {select("type", "Type", "All types", BUILT_TYPES)}
        {select("priority", "Priority", "All priorities", [...PRIORITIES.map((p): [string, string] => [p, p]), ["none", "no priority"]])}
        {select("release", "Release", "All releases", [...releaseList.map((r): [string, string] => [r.code, `${r.code} ${r.name}`]), ["none", "no release"]])}
        <Search size="sm" labelText="Search" placeholder="Search" value={params.get("text") ?? ""}
          onChange={(e) => set({ text: e.target.value })} />
        <span>Group by module:</span>
        <ContentSwitcher size="sm" aria-label="Group by module" selectedIndex={grouped ? 0 : 1}
          onChange={({ name }) => set({ lanes: name === "off" ? "off" : "" })}>
          <Switch name="on" text="On" />
          <Switch name="off" text="Off" />
        </ContentSwitcher>
      </div>
      <p className="muted">Nothing is moved by hand: a requirement is complete only when that is decided and recorded with implementation_complete.</p>

      <div className="split tracker">
        <div className="pane">
          {!ready ? (
            <Message error={error} />
          ) : (
            <div className="board">
              {STAGES.map((stage) => {
                const inStage = cards.filter((c) => c.row.progress === stage);
                return (
                  <section key={stage} className="column">
                    <h3><span>{stage[0].toUpperCase() + stage.slice(1)}</span><span className="muted">{inStage.length}</span></h3>
                    {inStage.length === 0 && <div className="empty">Nothing here.</div>}
                    {lanes.map((lane) => {
                      const inLane = grouped ? inStage.filter((c) => (c.item.module ?? "") === lane) : inStage;
                      return inLane.length ? (
                        <div key={lane}>
                          {grouped && <div className="lane">{moduleName(lane || null)}</div>}
                          {inLane.map(card)}
                        </div>
                      ) : null;
                    })}
                  </section>
                );
              })}
            </div>
          )}
        </div>
        <div className="pane detail">
          {selected ? (
            <Detail key={selected} code={selected} refresh={refresh} href={href} items={items} modules={moduleList} />
          ) : (
            <p className="muted">Select a card.</p>
          )}
        </div>
      </div>
    </>
  );
}
